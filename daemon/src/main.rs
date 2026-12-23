use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{BufRead, BufReader, BufWriter, Read, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const DEFAULT_HTTP_PORT: u16 = 8787;
const DEFAULT_DISCOVERY_PORT: u16 = 8788;
const DEFAULT_BT_CHANNEL: u8 = 1;
const DEFAULT_COOLDOWN_MS: u64 = 2500;
const DISCOVER_MAGIC: &str = "SMART_SCANNER_DISCOVER";

#[derive(Debug, Clone)]
struct Config {
    host: String,
    port: u16,
    discovery_port: u16,
    bt_channel: u8,
    enable_bt: bool,
    no_browser: bool,
    no_notify: bool,
    cooldown: Duration,
    token: Option<String>,
    hostname: String,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            host: "0.0.0.0".to_string(),
            port: DEFAULT_HTTP_PORT,
            discovery_port: DEFAULT_DISCOVERY_PORT,
            bt_channel: DEFAULT_BT_CHANNEL,
            enable_bt: true,
            no_browser: false,
            no_notify: false,
            cooldown: Duration::from_millis(DEFAULT_COOLDOWN_MS),
            token: None,
            hostname: detect_hostname(),
        }
    }
}

#[derive(Debug, Deserialize)]
struct ScanRequest {
    payload: String,
    #[serde(default = "default_format")]
    format: String,
    #[serde(default = "default_source")]
    source: String,
}

fn default_format() -> String {
    "UNKNOWN".to_string()
}

fn default_source() -> String {
    "unknown".to_string()
}

#[derive(Debug, Serialize)]
struct ScanResponse {
    ok: bool,
    action: String,
    format: String,
    payload: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    message: Option<String>,
}

#[derive(Debug, Serialize)]
struct PingResponse<'a> {
    ok: bool,
    service: &'a str,
    hostname: &'a str,
    port: u16,
    bt_channel: u8,
}

struct Deduper {
    last_seen: HashMap<String, Instant>,
    cooldown: Duration,
}

impl Deduper {
    fn new(cooldown: Duration) -> Self {
        Self {
            last_seen: HashMap::new(),
            cooldown,
        }
    }

    fn is_duplicate(&mut self, key: &str) -> bool {
        let now = Instant::now();
        self.last_seen
            .retain(|_, seen| now.duration_since(*seen) < self.cooldown * 4);
        if let Some(prev) = self.last_seen.get(key) {
            if now.duration_since(*prev) < self.cooldown {
                return true;
            }
        }
        self.last_seen.insert(key.to_string(), now);
        false
    }
}

struct ClipboardState {
    text: String,
    seq: u64,
    origin: String,
}

#[derive(Clone, Serialize)]
struct InboxItem {
    id: u64,
    filename: String,
    size: u64,
    #[serde(skip_serializing)]
    path: PathBuf,
}

struct AppState {
    config: Config,
    deduper: Mutex<Deduper>,
    upload_keys: Mutex<HashMap<String, Instant>>,
    clipboard: Mutex<ClipboardState>,
    inbox: Mutex<Vec<InboxItem>>,
    next_inbox_id: Mutex<u64>,
    bio_sessions: Mutex<HashMap<String, TcpStream>>,
}

fn detect_hostname() -> String {
    if let Ok(name) = std::fs::read_to_string("/etc/hostname") {
        let trimmed = name.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }
    std::env::var("HOSTNAME").unwrap_or_else(|_| "smart-scanner-pc".to_string())
}

fn timestamp() -> String {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let h = (secs / 3600) % 24;
    let m = (secs / 60) % 60;
    let s = secs % 60;
    format!("{:02}:{:02}:{:02}Z", h, m, s)
}

fn extract_url(payload: &str) -> Option<String> {
    let trimmed = payload.trim();
    if trimmed.is_empty() {
        return None;
    }

    // 1. Direct single-line URL (case-insensitive scheme)
    let lower = trimmed.to_ascii_lowercase();
    if (lower.starts_with("http://") || lower.starts_with("https://"))
        && !trimmed.chars().any(|c| c.is_control() || c.is_whitespace())
        && trimmed.len() > 10
    {
        return Some(trimmed.to_string());
    }

    // 2. First line is a clean URL (e.g., QR with trailing MEBKM/comment lines)
    if let Some(first_line) = trimmed.lines().next().map(str::trim) {
        let fl_lower = first_line.to_ascii_lowercase();
        if (fl_lower.starts_with("http://") || fl_lower.starts_with("https://"))
            && !first_line.chars().any(|c| c.is_control() || c.is_whitespace())
            && first_line.len() > 10
        {
            return Some(first_line.to_string());
        }
    }

    // 3. MEBKM / URLTO / embedded http(s):// URL (handle escaped "http\://" too)
    let unescaped = trimmed.replace("\\:", ":");
    let unesc_lower = unescaped.to_ascii_lowercase();
    for scheme in ["https://", "http://"] {
        if let Some(idx) = unesc_lower.find(scheme) {
            let rest = &unescaped[idx..];
            let end = rest
                .find(|c: char| c.is_control() || c.is_whitespace() || c == ';')
                .unwrap_or(rest.len());
            let candidate = &rest[..end];
            if candidate.len() > scheme.len() + 3 {
                return Some(candidate.to_string());
            }
        }
    }

    // 4. Bare www.example.com
    if lower.starts_with("www.")
        && !trimmed.chars().any(|c| c.is_control() || c.is_whitespace())
        && trimmed.contains('.')
        && trimmed.len() > 7
    {
        return Some(format!("https://{}", trimmed));
    }

    None
}

fn read_from_clipboard() -> Option<String> {
    if std::env::var_os("WAYLAND_DISPLAY").is_some() {
        if let Ok(out) = Command::new("wl-paste")
            .args(["--no-newline"])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
        {
            if out.status.success() {
                let s = String::from_utf8_lossy(&out.stdout).to_string();
                if !s.is_empty() && s.len() <= 256 * 1024 {
                    return Some(s);
                }
            }
        }
    }

    let mut cmd = Command::new("xclip");
    cmd.args(["-o", "-selection", "clipboard"])
        .stdin(Stdio::null())
        .stderr(Stdio::null());
    if std::env::var_os("DISPLAY").is_none() {
        cmd.env("DISPLAY", ":0.0");
    }
    if let Ok(out) = cmd.output() {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout).to_string();
            if !s.is_empty() && s.len() <= 256 * 1024 {
                return Some(s);
            }
        }
    }
    None
}

fn run_clipboard_watcher(state: Arc<AppState>) {
    // Seed initial clipboard without bumping seq so startup doesn't overwrite phone.
    if let Some(initial) = read_from_clipboard() {
        let mut clip = state.clipboard.lock().unwrap();
        clip.text = initial;
        clip.origin = "pc".to_string();
    }

    loop {
        thread::sleep(Duration::from_millis(400));
        if let Some(current) = read_from_clipboard() {
            let mut clip = state.clipboard.lock().unwrap();
            if current != clip.text {
                clip.text = current;
                clip.seq = clip.seq.saturating_add(1);
                clip.origin = "pc".to_string();
            }
        }
    }
}

fn ensure_tmux_session() -> Result<String, String> {
    if let Ok(out) = Command::new("tmux")
        .args(["list-sessions", "-F", "#{session_name}"])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            if let Some(first) = s.lines().map(str::trim).find(|l| !l.is_empty()) {
                return Ok(first.to_string());
            }
        }
    }

    let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".to_string());
    let status = Command::new("tmux")
        .args(["new-session", "-d", "-s", "smart-agent", "-c", &home])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("tmux new-session failed: {}", e))?;
    if !status.success() {
        return Err(format!("tmux exited with {}", status));
    }
    Ok("smart-agent".to_string())
}

fn capture_terminal(source: &str) -> Result<(String, String), String> {
    if source == "daemon" {
        let out = Command::new("journalctl")
            .args(["--user", "-u", "smart-scanner.service", "-n", "80", "--no-pager"])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
            .map_err(|e| format!("journalctl failed: {}", e))?;
        let text = String::from_utf8_lossy(&out.stdout).to_string();
        return Ok(("smart-scanner.service".to_string(), text));
    }

    let session = ensure_tmux_session()?;
    let out = Command::new("tmux")
        .args(["capture-pane", "-t", &session, "-p", "-S", "-120"])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
        .map_err(|e| format!("tmux capture-pane failed: {}", e))?;
    let raw = String::from_utf8_lossy(&out.stdout).to_string();
    let trimmed = raw.trim_end_matches('\n').to_string();
    Ok((format!("tmux:{}", session), trimmed))
}

fn send_terminal_input(key: Option<&str>, text: Option<&str>) -> Result<(), String> {
    let session = ensure_tmux_session()?;
    if let Some(t) = text {
        if !t.is_empty() {
            let status = Command::new("tmux")
                .args(["send-keys", "-t", &session, "-l", "--", t])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map_err(|e| format!("tmux send-keys text failed: {}", e))?;
            if !status.success() {
                return Err(format!("tmux send-keys exited with {}", status));
            }
        }
    }
    if let Some(k) = key {
        let mapped = match k {
            "C-c" | "ctrl+c" | "ctrl_c" => Some("C-c"),
            "Enter" | "Return" => Some("Enter"),
            "BSpace" | "BackSpace" => Some("BSpace"),
            "Tab" => Some("Tab"),
            "y" => Some("y"),
            "n" => Some("n"),
            "C-l" | "clear" => Some("C-l"),
            _ => None,
        };
        if let Some(mk) = mapped {
            let status = Command::new("tmux")
                .args(["send-keys", "-t", &session, mk])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map_err(|e| format!("tmux send-keys key failed: {}", e))?;
            if !status.success() {
                return Err(format!("tmux send-keys exited with {}", status));
            }
        }
    }
    Ok(())
}

fn get_display_geometry(display: &str) -> (i32, i32) {
    if let Ok(out) = Command::new("xdotool")
        .env("DISPLAY", display)
        .arg("getdisplaygeometry")
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            let mut it = s.split_whitespace();
            if let (Some(w), Some(h)) = (
                it.next().and_then(|v| v.parse::<i32>().ok()),
                it.next().and_then(|v| v.parse::<i32>().ok()),
            ) {
                if w > 0 && h > 0 {
                    return (w, h);
                }
            }
        }
    }
    (1280, 800)
}

fn capture_screen_jpeg(target_w: u32) -> Result<(Vec<u8>, i32, i32), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let (w, h) = get_display_geometry(&display);
    let size_arg = format!("{}x{}", w, h);
    let scale_arg = format!("scale={}:-1", target_w.clamp(320, 1280));
    let out = Command::new("ffmpeg")
        .env("DISPLAY", &display)
        .args([
            "-y",
            "-loglevel",
            "error",
            "-f",
            "x11grab",
            "-draw_mouse",
            "1",
            "-video_size",
            &size_arg,
            "-i",
            &display,
            "-frames:v",
            "1",
            "-vf",
            &scale_arg,
            "-q:v",
            "8",
            "-f",
            "mjpeg",
            "pipe:1",
        ])
        .stdin(Stdio::null())
        .stderr(Stdio::piped())
        .output()
        .map_err(|e| format!("ffmpeg failed: {}", e))?;
    if !out.status.success() || out.stdout.is_empty() {
        let err = String::from_utf8_lossy(&out.stderr);
        return Err(format!("ffmpeg screen grab failed: {}", err.trim()));
    }
    Ok((out.stdout, w, h))
}

fn control_mouse(action: &str, nx: f64, ny: f64) -> Result<(), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let (w, h) = get_display_geometry(&display);
    let x = ((nx.clamp(0.0, 1.0)) * (w as f64)).round() as i32;
    let y = ((ny.clamp(0.0, 1.0)) * (h as f64)).round() as i32;
    let xs = x.to_string();
    let ys = y.to_string();

    let mut args: Vec<&str> = vec!["mousemove", "--sync", &xs, &ys];
    match action {
        "click" => {
            args.push("click");
            args.push("1");
        }
        "rclick" => {
            args.push("click");
            args.push("3");
        }
        "dclick" => {
            args.push("click");
            args.push("--repeat");
            args.push("2");
            args.push("1");
        }
        "scroll_up" => {
            args.push("click");
            args.push("--repeat");
            args.push("3");
            args.push("4");
        }
        "scroll_down" => {
            args.push("click");
            args.push("--repeat");
            args.push("3");
            args.push("5");
        }
        "move" => {}
        other => return Err(format!("unknown mouse action: {}", other)),
    }

    let status = Command::new("xdotool")
        .env("DISPLAY", &display)
        .args(&args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("xdotool mouse failed: {}", e))?;
    if !status.success() {
        return Err(format!("xdotool mouse exited with {}", status));
    }
    Ok(())
}

fn wake_and_unlock(password: Option<&str>, unlock_session: bool) -> Result<(), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let _ = Command::new("xset")
        .env("DISPLAY", &display)
        .args(["dpms", "force", "on"])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
    let _ = Command::new("xdotool")
        .env("DISPLAY", &display)
        .args(["key", "Shift_L"])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();

    if unlock_session {
        let _ = Command::new("loginctl")
            .arg("unlock-session")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status();
    }

    if let Some(pw) = password {
        if !pw.is_empty() {
            thread::sleep(Duration::from_millis(250));
            type_on_pc(Some(pw), None)?;
            thread::sleep(Duration::from_millis(80));
            type_on_pc(None, Some("Return"))?;
        }
    }
    Ok(())
}

fn write_jpeg_response(stream: &mut TcpStream, body: &[u8], w: i32, h: i32) {
    let header = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\nX-Screen-Width: {}\r\nX-Screen-Height: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n",
        body.len(),
        w,
        h
    );
    let _ = stream.write_all(header.as_bytes());
    let _ = stream.write_all(body);
    let _ = stream.flush();
}

fn type_on_pc(text: Option<&str>, key: Option<&str>) -> Result<(), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    if let Some(k) = key {
        let allowed = match k {
            "Return" | "BackSpace" | "Tab" | "Escape" | "space" => k,
            _ => return Err(format!("unsupported key: {}", k)),
        };
        let status = Command::new("xdotool")
            .env("DISPLAY", &display)
            .args(["key", "--clearmodifiers", allowed])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .map_err(|e| format!("xdotool key failed: {}", e))?;
        if !status.success() {
            return Err(format!("xdotool key exited with {}", status));
        }
        return Ok(());
    }

    if let Some(t) = text {
        if t.is_empty() {
            return Ok(());
        }
        let status = Command::new("xdotool")
            .env("DISPLAY", &display)
            .args(["type", "--clearmodifiers", "--delay", "0", "--", t])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .map_err(|e| format!("xdotool type failed: {}", e))?;
        if !status.success() {
            return Err(format!("xdotool type exited with {}", status));
        }
    }
    Ok(())
}

fn spawn_browser_cmd(bin: &str, url: &str) -> Result<(), String> {
    let mut cmd = Command::new(bin);
    cmd.arg(url)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    if std::env::var_os("DISPLAY").is_none() {
        cmd.env("DISPLAY", ":0.0");
    }
    if std::env::var_os("DBUS_SESSION_BUS_ADDRESS").is_none() {
        cmd.env("DBUS_SESSION_BUS_ADDRESS", "unix:path=/run/user/1000/bus");
    }
    let mut child = cmd.spawn().map_err(|e| format!("{}: {}", bin, e))?;
    // For xdg-open / gio, check quick exit status; for real browsers, let them run detached.
    if bin.ends_with("xdg-open") || bin.ends_with("gio") {
        let status = child.wait().map_err(|e| format!("{} wait: {}", bin, e))?;
        if !status.success() {
            return Err(format!("{} exited with {}", bin, status));
        }
    }
    Ok(())
}

fn open_in_browser(url: &str) -> Result<(), String> {
    let candidates = [
        "xdg-open",
        "/snap/bin/chromium",
        "/usr/bin/google-chrome",
        "/usr/bin/chromium-browser",
        "/usr/bin/firefox",
    ];
    let mut last_err = String::new();
    for bin in candidates {
        match spawn_browser_cmd(bin, url) {
            Ok(()) => return Ok(()),
            Err(e) => last_err = e,
        }
    }
    Err(format!("all browser launchers failed (last: {})", last_err))
}

fn copy_to_clipboard(text: &str) -> Result<&'static str, String> {
    if std::env::var_os("WAYLAND_DISPLAY").is_some() {
        if let Ok(mut child) = Command::new("wl-copy")
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(text.as_bytes());
            }
            if child.wait().map(|s| s.success()).unwrap_or(false) {
                return Ok("wl-copy");
            }
        }
    }

    if let Ok(mut child) = Command::new("xclip")
        .args(["-selection", "clipboard"])
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    {
        if let Some(mut stdin) = child.stdin.take() {
            let _ = stdin.write_all(text.as_bytes());
        }
        if child.wait().map(|s| s.success()).unwrap_or(false) {
            return Ok("xclip");
        }
    }

    Err("neither wl-copy nor xclip succeeded".to_string())
}

fn send_notification(title: &str, body: &str) {
    let truncated = if body.len() > 160 {
        format!("{}…", &body[..160])
    } else {
        body.to_string()
    };
    let _ = Command::new("notify-send")
        .args(["--app-name=Smart Scanner", title, &truncated])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();
}

fn process_scan(state: &AppState, req: ScanRequest) -> ScanResponse {
    let payload = req.payload.trim().to_string();
    let format = req.format.trim().to_string();
    let source = req.source.trim().to_string();

    if payload.is_empty() {
        return ScanResponse {
            ok: false,
            action: "ignored_empty".to_string(),
            format,
            payload,
            message: Some("empty payload".to_string()),
        };
    }

    let is_dup = {
        let mut deduper = state.deduper.lock().unwrap();
        deduper.is_duplicate(&payload)
    };
    if is_dup {
        println!(
            "[{}] DUP  ({}) [{}] {}",
            timestamp(),
            source,
            format,
            payload
        );
        return ScanResponse {
            ok: true,
            action: "deduplicated".to_string(),
            format,
            payload,
            message: None,
        };
    }

    if let Some(url) = extract_url(&payload) {
        if state.config.no_browser {
            println!(
                "[{}] URL  ({}) [{}] {} (dry-run: --no-browser)",
                timestamp(),
                source,
                format,
                url
            );
            return ScanResponse {
                ok: true,
                action: "dry_run".to_string(),
                format,
                payload: url,
                message: Some("browser launch disabled by --no-browser".to_string()),
            };
        }

        match open_in_browser(&url) {
            Ok(()) => {
                println!(
                    "[{}] OPEN ({}) [{}] {}",
                    timestamp(),
                    source,
                    format,
                    url
                );
                if !state.config.no_notify {
                    send_notification("Opened link in browser", &url);
                }
                ScanResponse {
                    ok: true,
                    action: "opened_browser".to_string(),
                    format,
                    payload: url,
                    message: None,
                }
            }
            Err(err) => {
                eprintln!("[{}] ERR  failed to open browser: {}", timestamp(), err);
                ScanResponse {
                    ok: false,
                    action: "error".to_string(),
                    format,
                    payload,
                    message: Some(err),
                }
            }
        }
    } else {
        let clip_note = match copy_to_clipboard(&payload) {
            Ok(tool) => Some(format!("copied via {}", tool)),
            Err(err) => {
                eprintln!("[{}] WARN clipboard unavailable: {}", timestamp(), err);
                Some(err)
            }
        };
        println!(
            "[{}] CODE ({}) [{}] {}",
            timestamp(),
            source,
            format,
            payload
        );
        if !state.config.no_notify {
            send_notification(&format!("Scanned {}", format), &payload);
        }
        ScanResponse {
            ok: true,
            action: "copied_clipboard".to_string(),
            format,
            payload,
            message: clip_note,
        }
    }
}

fn write_http_response(stream: &mut TcpStream, status: &str, body: &str) {
    let response = format!(
        "HTTP/1.1 {}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n{}",
        status,
        body.len(),
        body
    );
    let _ = stream.write_all(response.as_bytes());
    let _ = stream.flush();
}

fn sanitize_filename(raw: &str) -> String {
    let base = Path::new(raw.trim())
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("file.bin");
    let cleaned: String = base
        .chars()
        .map(|c| {
            if c.is_control() || c == '/' || c == '\\' || c == '\0' {
                '_'
            } else {
                c
            }
        })
        .collect();
    if cleaned.is_empty() || cleaned == "." || cleaned == ".." {
        let ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        format!("upload_{}.bin", ts)
    } else {
        cleaned
    }
}

fn unique_upload_path(dir: &Path, filename: &str) -> PathBuf {
    let candidate = dir.join(filename);
    if !candidate.exists() {
        return candidate;
    }
    let stem = Path::new(filename)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("file");
    let ext = Path::new(filename)
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or("");
    for idx in 1..10000 {
        let name = if ext.is_empty() {
            format!("{} ({})", stem, idx)
        } else {
            format!("{} ({}).{}", stem, idx, ext)
        };
        let p = dir.join(name);
        if !p.exists() {
            return p;
        }
    }
    dir.join(format!(
        "{}_{}",
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0),
        filename
    ))
}

fn format_bytes(bytes: u64) -> String {
    if bytes < 1024 {
        format!("{} B", bytes)
    } else if bytes < 1024 * 1024 {
        format!("{:.1} KB", bytes as f64 / 1024.0)
    } else if bytes < 1024 * 1024 * 1024 {
        format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0))
    } else {
        format!("{:.2} GB", bytes as f64 / (1024.0 * 1024.0 * 1024.0))
    }
}

fn handle_upload(
    reader: &mut BufReader<TcpStream>,
    stream: &mut TcpStream,
    state: &AppState,
    raw_filename: &str,
    idempotency_key: &str,
    content_length: u64,
) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(60)));
    if !idempotency_key.is_empty() {
        let mut keys = state.upload_keys.lock().unwrap();
        let now = Instant::now();
        keys.retain(|_, seen| now.duration_since(*seen) < Duration::from_secs(300));
        if keys.contains_key(idempotency_key) {
            // Drain incoming body cleanly and return deduplicated 200 OK
            let mut sink = std::io::sink();
            let _ = std::io::copy(&mut reader.take(content_length), &mut sink);
            println!(
                "[{}] DUP  (wifi) upload skipped by idempotency key {}",
                timestamp(),
                idempotency_key
            );
            write_http_response(
                stream,
                "200 OK",
                r#"{"ok":true,"action":"deduplicated_upload"}"#,
            );
            return;
        }
        keys.insert(idempotency_key.to_string(), now);
    }
    let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".to_string());
    let save_dir = PathBuf::from(home).join("Downloads").join("SmartScanner");
    if let Err(e) = fs::create_dir_all(&save_dir) {
        let msg = format!(r#"{{"ok":false,"error":"mkdir failed: {}"}}"#, e);
        write_http_response(stream, "500 Internal Server Error", &msg);
        return;
    }

    let safe_name = sanitize_filename(raw_filename);
    let dest_path = unique_upload_path(&save_dir, &safe_name);
    let file = match File::create(&dest_path) {
        Ok(f) => f,
        Err(e) => {
            let msg = format!(r#"{{"ok":false,"error":"create failed: {}"}}"#, e);
            write_http_response(stream, "500 Internal Server Error", &msg);
            return;
        }
    };

    let mut writer = BufWriter::with_capacity(512 * 1024, file);
    let mut limited = reader.take(content_length);
    let mut buf = vec![0u8; 512 * 1024];
    let mut total: u64 = 0;

    loop {
        match limited.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                if let Err(e) = writer.write_all(&buf[..n]) {
                    let msg = format!(r#"{{"ok":false,"error":"write failed: {}"}}"#, e);
                    write_http_response(stream, "500 Internal Server Error", &msg);
                    return;
                }
                total += n as u64;
            }
            Err(e) => {
                let _ = fs::remove_file(&dest_path);
                if !idempotency_key.is_empty() {
                    state.upload_keys.lock().unwrap().remove(idempotency_key);
                }
                let msg = format!(r#"{{"ok":false,"error":"stream failed: {}"}}"#, e);
                write_http_response(stream, "400 Bad Request", &msg);
                return;
            }
        }
    }

    let _ = writer.flush();
    let final_name = dest_path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(&safe_name);
    println!(
        "[{}] FILE (wifi) {} ({}) -> {}",
        timestamp(),
        final_name,
        format_bytes(total),
        dest_path.display()
    );
    if !state.config.no_notify {
        send_notification(
            "File received from phone",
            &format!("{} ({}) saved to Downloads/SmartScanner", final_name, format_bytes(total)),
        );
    }
    let resp = serde_json::json!({
        "ok": true,
        "action": "saved_file",
        "filename": final_name,
        "bytes": total,
        "path": dest_path.to_string_lossy(),
    })
    .to_string();
    write_http_response(stream, "200 OK", &resp);
}

fn handle_http_client(mut stream: TcpStream, state: Arc<AppState>) {
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(10)));

    let mut reader = BufReader::with_capacity(
        512 * 1024,
        stream.try_clone().unwrap_or_else(|_| {
            panic!("failed to clone tcp stream");
        }),
    );

    let mut request_line = String::new();
    if reader.read_line(&mut request_line).unwrap_or(0) == 0 {
        return;
    }

    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let path = parts.next().unwrap_or("/");

    let mut content_length: u64 = 0;
    let mut provided_token: Option<String> = None;
    let mut upload_filename: String = String::new();
    let mut idempotency_key: String = String::new();

    loop {
        let mut line = String::new();
        match reader.read_line(&mut line) {
            Ok(0) | Err(_) => break,
            Ok(_) => {
                let trimmed = line.trim_end_matches(&['\r', '\n'][..]);
                if trimmed.is_empty() {
                    break;
                }
                if let Some((k, v)) = trimmed.split_once(':') {
                    let key = k.trim().to_ascii_lowercase();
                    let val = v.trim();
                    if key == "content-length" {
                        content_length = val.parse().unwrap_or(0);
                    } else if key == "x-scanner-token" {
                        provided_token = Some(val.to_string());
                    } else if key == "x-file-name" {
                        upload_filename = val.to_string();
                    } else if key == "x-idempotency-key" {
                        idempotency_key = val.to_string();
                    }
                }
            }
        }
    }

    if let Some(expected) = &state.config.token {
        if path != "/ping" && provided_token.as_deref() != Some(expected.as_str()) {
            write_http_response(
                &mut stream,
                "401 Unauthorized",
                r#"{"ok":false,"error":"invalid token"}"#,
            );
            return;
        }
    }

    if method == "GET" && path.starts_with("/ping") {
        let resp = PingResponse {
            ok: true,
            service: "smart-scanner",
            hostname: &state.config.hostname,
            port: state.config.port,
            bt_channel: state.config.bt_channel,
        };
        let body = serde_json::to_string(&resp).unwrap_or_else(|_| r#"{"ok":true}"#.to_string());
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "GET" && path.starts_with("/bio/challenge") {
        let addr: std::net::SocketAddr = "127.0.0.1:29422".parse().unwrap();
        let Ok(mut bio_stream) = TcpStream::connect_timeout(&addr, Duration::from_secs(2)) else {
            write_http_response(
                &mut stream,
                "503 Service Unavailable",
                r#"{"ok":false,"error":"pcgdm-biounlock not running on 29422"}"#,
            );
            return;
        };
        let _ = bio_stream.set_read_timeout(Some(Duration::from_secs(5)));
        let _ = bio_stream.set_write_timeout(Some(Duration::from_secs(5)));
        let mut bio_reader = BufReader::new(bio_stream.try_clone().unwrap());
        let mut line = String::new();
        if bio_reader.read_line(&mut line).unwrap_or(0) == 0 || !line.starts_with("CHALLENGE:") {
            write_http_response(
                &mut stream,
                "502 Bad Gateway",
                r#"{"ok":false,"error":"no challenge from biounlock"}"#,
            );
            return;
        }
        let nonce = line["CHALLENGE:".len()..].trim().to_string();
        {
            let mut map = state.bio_sessions.lock().unwrap();
            if map.len() > 16 {
                map.clear();
            }
            map.insert(nonce.clone(), bio_stream);
        }
        let body = serde_json::json!({"ok": true, "nonce": nonce}).to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "POST" && path.starts_with("/bio/auth") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let nonce = val.get("nonce").and_then(|v| v.as_str()).unwrap_or("");
        let auth = val.get("auth").and_then(|v| v.as_str()).unwrap_or("");
        let bio_opt = state.bio_sessions.lock().unwrap().remove(nonce);
        let Some(mut bio_stream) = bio_opt else {
            write_http_response(
                &mut stream,
                "400 Bad Request",
                r#"{"ok":false,"error":"expired or unknown nonce"}"#,
            );
            return;
        };
        let msg = format!("AUTH:{}\n", auth);
        if bio_stream.write_all(msg.as_bytes()).is_err() || bio_stream.flush().is_err() {
            write_http_response(
                &mut stream,
                "502 Bad Gateway",
                r#"{"ok":false,"error":"failed writing to biounlock"}"#,
            );
            return;
        }
        let mut bio_reader = BufReader::new(bio_stream);
        let mut reply = String::new();
        let _ = bio_reader.read_line(&mut reply);
        let trimmed = reply.trim();
        let ok = trimmed == "OK";
        let resp = serde_json::json!({"ok": ok, "reply": trimmed}).to_string();
        write_http_response(&mut stream, if ok { "200 OK" } else { "401 Unauthorized" }, &resp);
        return;
    }

    if method == "GET" && path.starts_with("/inbox/file") {
        let id: u64 = path
            .split_once("id=")
            .and_then(|(_, rest)| rest.split('&').next())
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let item_opt = {
            let inbox = state.inbox.lock().unwrap();
            inbox.iter().find(|it| it.id == id).cloned()
        };
        let Some(item) = item_opt else {
            write_http_response(&mut stream, "404 Not Found", r#"{"ok":false,"error":"not found"}"#);
            return;
        };
        let Ok(mut file) = File::open(&item.path) else {
            write_http_response(&mut stream, "404 Not Found", r#"{"ok":false,"error":"file unreadable"}"#);
            return;
        };
        let size = file.metadata().map(|m| m.len()).unwrap_or(item.size);
        let _ = stream.set_write_timeout(Some(Duration::from_secs(120)));
        let header = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nX-File-Name: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n",
            size,
            item.filename.replace(['\r', '\n'], "_")
        );
        if stream.write_all(header.as_bytes()).is_err() {
            return;
        }
        let mut buf = vec![0u8; 512 * 1024];
        loop {
            match file.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if stream.write_all(&buf[..n]).is_err() {
                        break;
                    }
                }
                Err(_) => break,
            }
        }
        let _ = stream.flush();
        return;
    }

    if method == "GET" && path.starts_with("/inbox") {
        let inbox = state.inbox.lock().unwrap();
        let body = serde_json::json!({
            "ok": true,
            "items": *inbox,
        })
        .to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "POST" && path.starts_with("/inbox/ack") {
        let id: u64 = path
            .split_once("id=")
            .and_then(|(_, rest)| rest.split('&').next())
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let mut inbox = state.inbox.lock().unwrap();
        let before = inbox.len();
        inbox.retain(|it| it.id != id);
        let removed = before != inbox.len();
        write_http_response(
            &mut stream,
            "200 OK",
            &serde_json::json!({"ok": true, "removed": removed}).to_string(),
        );
        return;
    }

    if method == "POST" && path.starts_with("/pc-send") {
        let capped = (content_length as usize).min(16 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let raw_path = val.get("path").and_then(|v| v.as_str()).unwrap_or("").trim();
        let file_path = PathBuf::from(raw_path);
        let Ok(meta) = fs::metadata(&file_path) else {
            write_http_response(&mut stream, "404 Not Found", r#"{"ok":false,"error":"file not found"}"#);
            return;
        };
        if !meta.is_file() {
            write_http_response(&mut stream, "400 Bad Request", r#"{"ok":false,"error":"not a regular file"}"#);
            return;
        }
        let filename = file_path
            .file_name()
            .and_then(|s| s.to_str())
            .map(sanitize_filename)
            .unwrap_or_else(|| "file.bin".to_string());
        let id = {
            let mut next = state.next_inbox_id.lock().unwrap();
            let cur = *next;
            *next = cur.saturating_add(1);
            cur
        };
        let item = InboxItem {
            id,
            filename: filename.clone(),
            size: meta.len(),
            path: file_path,
        };
        state.inbox.lock().unwrap().push(item);
        println!(
            "[{}] PUSH (pc -> phone) #{} {} ({})",
            timestamp(),
            id,
            filename,
            format_bytes(meta.len())
        );
        let body = serde_json::json!({
            "ok": true,
            "id": id,
            "filename": filename,
            "size": meta.len(),
        })
        .to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "GET" && path.starts_with("/screen") {
        let target_w: u32 = path
            .split_once("w=")
            .and_then(|(_, rest)| rest.split('&').next())
            .and_then(|v| v.parse().ok())
            .unwrap_or(840);
        match capture_screen_jpeg(target_w) {
            Ok((jpeg, w, h)) => write_jpeg_response(&mut stream, &jpeg, w, h),
            Err(e) => {
                let body = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &body);
            }
        }
        return;
    }

    if method == "POST" && path.starts_with("/mouse") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let action = val.get("action").and_then(|v| v.as_str()).unwrap_or("click");
        let nx = val.get("nx").and_then(|v| v.as_f64()).unwrap_or(0.5);
        let ny = val.get("ny").and_then(|v| v.as_f64()).unwrap_or(0.5);
        match control_mouse(action, nx, ny) {
            Ok(()) => write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#),
            Err(e) => {
                let body = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &body);
            }
        }
        return;
    }

    if method == "POST" && path.starts_with("/wake") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let pw = val.get("password").and_then(|v| v.as_str());
        let unlock = val.get("unlock").and_then(|v| v.as_bool()).unwrap_or(false);
        match wake_and_unlock(pw, unlock) {
            Ok(()) => write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#),
            Err(e) => {
                let body = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &body);
            }
        }
        return;
    }

    if method == "GET" && path.starts_with("/terminal") {
        let source = path
            .split_once("source=")
            .and_then(|(_, rest)| rest.split('&').next())
            .unwrap_or("tmux");
        match capture_terminal(source) {
            Ok((session, output)) => {
                let body = serde_json::json!({
                    "ok": true,
                    "session": session,
                    "output": output,
                })
                .to_string();
                write_http_response(&mut stream, "200 OK", &body);
            }
            Err(e) => {
                let body = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &body);
            }
        }
        return;
    }

    if method == "POST" && path.starts_with("/terminal/key") {
        let capped = (content_length as usize).min(16 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            if let Err(e) = reader.read_exact(&mut buf) {
                let msg = format!(r#"{{"ok":false,"error":"incomplete body: {}"}}"#, e);
                write_http_response(&mut stream, "400 Bad Request", &msg);
                return;
            }
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let key = val.get("key").and_then(|v| v.as_str());
        let text = val.get("text").and_then(|v| v.as_str());
        match send_terminal_input(key, text) {
            Ok(()) => write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#),
            Err(e) => {
                let body = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &body);
            }
        }
        return;
    }

    if method == "POST" && path.starts_with("/type") {
        let capped = (content_length as usize).min(16 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            if let Err(e) = reader.read_exact(&mut buf) {
                let msg = format!(r#"{{"ok":false,"error":"incomplete body: {}"}}"#, e);
                write_http_response(&mut stream, "400 Bad Request", &msg);
                return;
            }
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let text = val.get("text").and_then(|v| v.as_str());
        let key = val.get("key").and_then(|v| v.as_str());
        match type_on_pc(text, key) {
            Ok(()) => write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#),
            Err(e) => {
                let msg = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &msg);
            }
        }
        return;
    }

    if method == "GET" && path.starts_with("/clipboard") {
        let since: u64 = path
            .split_once("since=")
            .and_then(|(_, rest)| rest.split('&').next())
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let clip = state.clipboard.lock().unwrap();
        let changed = clip.seq > since && !clip.text.is_empty();
        let body = if changed {
            serde_json::json!({
                "ok": true,
                "seq": clip.seq,
                "changed": true,
                "origin": clip.origin,
                "text": clip.text,
            })
            .to_string()
        } else {
            serde_json::json!({
                "ok": true,
                "seq": clip.seq,
                "changed": false,
            })
            .to_string()
        };
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "POST" && path.starts_with("/clipboard") {
        let capped = (content_length as usize).min(256 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            if let Err(e) = reader.read_exact(&mut buf) {
                let msg = format!(r#"{{"ok":false,"error":"incomplete body: {}"}}"#, e);
                write_http_response(&mut stream, "400 Bad Request", &msg);
                return;
            }
        }
        let body_str = String::from_utf8_lossy(&buf);
        let text = serde_json::from_str::<serde_json::Value>(&body_str)
            .ok()
            .and_then(|v| v.get("text").and_then(|t| t.as_str()).map(str::to_string))
            .unwrap_or_else(|| body_str.to_string());
        if text.is_empty() {
            write_http_response(
                &mut stream,
                "400 Bad Request",
                r#"{"ok":false,"error":"empty clipboard"}"#,
            );
            return;
        }
        let seq = {
            let mut clip = state.clipboard.lock().unwrap();
            if clip.text != text {
                clip.text = text.clone();
                clip.seq = clip.seq.saturating_add(1);
                clip.origin = "phone".to_string();
            }
            clip.seq
        };
        let _ = copy_to_clipboard(&text);
        println!(
            "[{}] CLIP (phone -> pc) {} chars",
            timestamp(),
            text.chars().count()
        );
        let resp = serde_json::json!({
            "ok": true,
            "seq": seq,
        })
        .to_string();
        write_http_response(&mut stream, "200 OK", &resp);
        return;
    }

    if method == "POST" && path.starts_with("/upload") {
        handle_upload(
            &mut reader,
            &mut stream,
            &state,
            &upload_filename,
            &idempotency_key,
            content_length,
        );
        return;
    }

    if method == "POST" && path.starts_with("/scan") {
        let capped = (content_length as usize).min(64 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            if let Err(e) = reader.read_exact(&mut buf) {
                eprintln!("[{}] ERR  failed reading POST body: {}", timestamp(), e);
                write_http_response(
                    &mut stream,
                    "400 Bad Request",
                    r#"{"ok":false,"error":"incomplete body"}"#,
                );
                return;
            }
        }
        let body_str = String::from_utf8_lossy(&buf);
        let req = serde_json::from_str::<ScanRequest>(&body_str).unwrap_or(ScanRequest {
            payload: body_str.trim().to_string(),
            format: "RAW".to_string(),
            source: "wifi".to_string(),
        });
        let resp = process_scan(&state, req);
        let resp_json =
            serde_json::to_string(&resp).unwrap_or_else(|_| r#"{"ok":true}"#.to_string());
        write_http_response(&mut stream, "200 OK", &resp_json);
        return;
    }

    write_http_response(
        &mut stream,
        "404 Not Found",
        r#"{"ok":false,"error":"not found"}"#,
    );
}

fn run_udp_discovery(state: Arc<AppState>) {
    let bind_addr = format!("{}:{}", state.config.host, state.config.discovery_port);
    let socket = match UdpSocket::bind(&bind_addr) {
        Ok(s) => s,
        Err(e) => {
            eprintln!(
                "[{}] WARN UDP discovery unavailable on {}: {}",
                timestamp(),
                bind_addr,
                e
            );
            return;
        }
    };
    let _ = socket.set_broadcast(true);
    println!("[{}] UDP discovery listening on {}", timestamp(), bind_addr);

    let mut buf = [0u8; 512];
    loop {
        match socket.recv_from(&mut buf) {
            Ok((n, src)) => {
                let msg = String::from_utf8_lossy(&buf[..n]);
                if msg.trim().starts_with(DISCOVER_MAGIC) {
                    let reply = serde_json::json!({
                        "service": "smart-scanner",
                        "hostname": state.config.hostname,
                        "port": state.config.port,
                        "bt_channel": state.config.bt_channel,
                    });
                    let _ = socket.send_to(reply.to_string().as_bytes(), src);
                }
            }
            Err(e) => {
                eprintln!("[{}] WARN UDP recv error: {}", timestamp(), e);
                thread::sleep(Duration::from_millis(200));
            }
        }
    }
}

fn b64_encode(input: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((input.len() + 2) / 3 * 4);
    for chunk in input.chunks(3) {
        let b0 = chunk[0] as usize;
        let b1 = if chunk.len() > 1 { chunk[1] as usize } else { 0 };
        let b2 = if chunk.len() > 2 { chunk[2] as usize } else { 0 };
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[(n >> 18) & 63] as char);
        out.push(TABLE[(n >> 12) & 63] as char);
        out.push(if chunk.len() > 1 { TABLE[(n >> 6) & 63] as char } else { '=' });
        out.push(if chunk.len() > 2 { TABLE[n & 63] as char } else { '=' });
    }
    out
}

fn b64_decode(input: &str) -> Result<Vec<u8>, String> {
    fn val(b: u8) -> Option<u32> {
        match b {
            b'A'..=b'Z' => Some((b - b'A') as u32),
            b'a'..=b'z' => Some((b - b'a' + 26) as u32),
            b'0'..=b'9' => Some((b - b'0' + 52) as u32),
            b'+' => Some(62),
            b'/' => Some(63),
            _ => None,
        }
    }
    let clean: Vec<u8> = input
        .bytes()
        .filter(|b| !b.is_ascii_whitespace())
        .collect();
    if clean.len() % 4 != 0 {
        return Err("invalid base64 length".to_string());
    }
    let mut out = Vec::with_capacity(clean.len() / 4 * 3);
    for quad in clean.chunks(4) {
        let a = val(quad[0]).ok_or("invalid b64")?;
        let b = val(quad[1]).ok_or("invalid b64")?;
        let c = if quad[2] == b'=' { 0 } else { val(quad[2]).ok_or("invalid b64")? };
        let d = if quad[3] == b'=' { 0 } else { val(quad[3]).ok_or("invalid b64")? };
        let n = (a << 18) | (b << 12) | (c << 6) | d;
        out.push(((n >> 16) & 0xFF) as u8);
        if quad[2] != b'=' {
            out.push(((n >> 8) & 0xFF) as u8);
        }
        if quad[3] != b'=' {
            out.push((n & 0xFF) as u8);
        }
    }
    Ok(out)
}

#[cfg(target_os = "linux")]
mod bluetooth {
    use super::*;
    use std::mem;
    use std::os::unix::io::{FromRawFd, RawFd};

    const AF_BLUETOOTH: libc::c_int = 31;
    const BTPROTO_RFCOMM: libc::c_int = 3;

    #[repr(C)]
    #[derive(Clone, Copy)]
    struct BdAddr {
        b: [u8; 6],
    }

    #[repr(C)]
    #[derive(Clone, Copy)]
    struct SockAddrRc {
        rc_family: libc::sa_family_t,
        rc_bdaddr: BdAddr,
        rc_channel: u8,
    }

    fn try_register_sdp(channel: u8) {
        let ch = channel.to_string();
        match Command::new("sdptool")
            .args(["add", "--channel", &ch, "SP"])
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
        {
            Ok(s) if s.success() => {
                println!(
                    "[{}] Bluetooth SPP registered via sdptool on channel {}",
                    timestamp(),
                    channel
                );
            }
            _ => {
                println!(
                    "[{}] NOTE sdptool SP registration skipped (phone will fall back to direct RFCOMM ch {})",
                    timestamp(),
                    channel
                );
            }
        }
    }

    pub fn run_rfcomm_server(state: Arc<AppState>) {
        let channel = state.config.bt_channel;
        let fd: RawFd = unsafe { libc::socket(AF_BLUETOOTH, libc::SOCK_STREAM, BTPROTO_RFCOMM) };
        if fd < 0 {
            eprintln!(
                "[{}] WARN Bluetooth RFCOMM socket unavailable: {}",
                timestamp(),
                std::io::Error::last_os_error()
            );
            return;
        }

        let addr = SockAddrRc {
            rc_family: AF_BLUETOOTH as libc::sa_family_t,
            rc_bdaddr: BdAddr { b: [0; 6] },
            rc_channel: channel,
        };

        let bind_res = unsafe {
            libc::bind(
                fd,
                &addr as *const SockAddrRc as *const libc::sockaddr,
                mem::size_of::<SockAddrRc>() as libc::socklen_t,
            )
        };
        if bind_res < 0 {
            eprintln!(
                "[{}] WARN Bluetooth RFCOMM bind failed on channel {}: {}",
                timestamp(),
                channel,
                std::io::Error::last_os_error()
            );
            unsafe { libc::close(fd) };
            return;
        }

        let listen_res = unsafe { libc::listen(fd, 4) };
        if listen_res < 0 {
            eprintln!(
                "[{}] WARN Bluetooth RFCOMM listen failed: {}",
                timestamp(),
                std::io::Error::last_os_error()
            );
            unsafe { libc::close(fd) };
            return;
        }

        try_register_sdp(channel);
        println!(
            "[{}] Bluetooth RFCOMM listening on channel {}",
            timestamp(),
            channel
        );

        loop {
            let mut client_addr: SockAddrRc = unsafe { mem::zeroed() };
            let mut client_len = mem::size_of::<SockAddrRc>() as libc::socklen_t;
            let client_fd = unsafe {
                libc::accept(
                    fd,
                    &mut client_addr as *mut SockAddrRc as *mut libc::sockaddr,
                    &mut client_len,
                )
            };
            if client_fd < 0 {
                let err = std::io::Error::last_os_error();
                eprintln!("[{}] WARN Bluetooth accept error: {}", timestamp(), err);
                thread::sleep(Duration::from_millis(250));
                continue;
            }

            let state_clone = Arc::clone(&state);
            thread::spawn(move || {
                let mut file = unsafe { std::fs::File::from_raw_fd(client_fd) };
                let read_file = match file.try_clone() {
                    Ok(f) => f,
                    Err(_) => return,
                };
                println!("[{}] BT   client connected", timestamp());
                struct BtUpload {
                    file: BufWriter<File>,
                    path: PathBuf,
                    filename: String,
                    bytes: u64,
                }
                let mut bt_uploads: HashMap<String, BtUpload> = HashMap::new();
                let mut reader = BufReader::new(read_file);
                let mut line = String::new();
                loop {
                    line.clear();
                    match reader.read_line(&mut line) {
                        Ok(0) | Err(_) => break,
                        Ok(_) => {
                            let trimmed = line.trim();
                            if trimmed.is_empty() {
                                continue;
                            }
                            if trimmed == "PING" {
                                let pong = serde_json::json!({
                                    "ok": true,
                                    "service": "smart-scanner",
                                    "hostname": state_clone.config.hostname,
                                });
                                let _ = writeln!(file, "{}", pong);
                                let _ = file.flush();
                                continue;
                            }
                            if let Ok(val) = serde_json::from_str::<serde_json::Value>(trimmed) {
                                if let Some(cmd) = val.get("cmd").and_then(|v| v.as_str()) {
                                    let out_json = match cmd {
                                        "type" => {
                                            let text = val.get("text").and_then(|v| v.as_str());
                                            let key = val.get("key").and_then(|v| v.as_str());
                                            match type_on_pc(text, key) {
                                                Ok(()) => serde_json::json!({"ok": true}),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "clip_get" => {
                                            let since = val.get("since").and_then(|v| v.as_u64()).unwrap_or(0);
                                            let clip = state_clone.clipboard.lock().unwrap();
                                            let changed = clip.seq > since && !clip.text.is_empty();
                                            if changed {
                                                serde_json::json!({
                                                    "ok": true,
                                                    "seq": clip.seq,
                                                    "changed": true,
                                                    "origin": clip.origin,
                                                    "text": clip.text,
                                                })
                                            } else {
                                                serde_json::json!({
                                                    "ok": true,
                                                    "seq": clip.seq,
                                                    "changed": false,
                                                })
                                            }
                                        }
                                        "clip_set" => {
                                            let text = val.get("text").and_then(|v| v.as_str()).unwrap_or("");
                                            if text.is_empty() {
                                                serde_json::json!({"ok": false, "error": "empty"})
                                            } else {
                                                let seq = {
                                                    let mut clip = state_clone.clipboard.lock().unwrap();
                                                    if clip.text != text {
                                                        clip.text = text.to_string();
                                                        clip.seq = clip.seq.saturating_add(1);
                                                        clip.origin = "phone".to_string();
                                                    }
                                                    clip.seq
                                                };
                                                let _ = copy_to_clipboard(text);
                                                println!("[{}] CLIP (bt phone -> pc) {} chars", timestamp(), text.chars().count());
                                                serde_json::json!({"ok": true, "seq": seq})
                                            }
                                        }
                                        "term_get" => {
                                            let source = val.get("source").and_then(|v| v.as_str()).unwrap_or("tmux");
                                            match capture_terminal(source) {
                                                Ok((session, output)) => serde_json::json!({
                                                    "ok": true,
                                                    "session": session,
                                                    "output": output,
                                                }),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "term_key" => {
                                            let key = val.get("key").and_then(|v| v.as_str());
                                            let text = val.get("text").and_then(|v| v.as_str());
                                            match send_terminal_input(key, text) {
                                                Ok(()) => serde_json::json!({"ok": true}),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "screen_get" => {
                                            let w = val.get("w").and_then(|v| v.as_u64()).unwrap_or(480) as u32;
                                            match capture_screen_jpeg(w.clamp(320, 640)) {
                                                Ok((jpeg, sw, sh)) => serde_json::json!({
                                                    "ok": true,
                                                    "w": sw,
                                                    "h": sh,
                                                    "jpeg_b64": b64_encode(&jpeg),
                                                }),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "mouse" => {
                                            let action = val.get("action").and_then(|v| v.as_str()).unwrap_or("click");
                                            let nx = val.get("nx").and_then(|v| v.as_f64()).unwrap_or(0.5);
                                            let ny = val.get("ny").and_then(|v| v.as_f64()).unwrap_or(0.5);
                                            match control_mouse(action, nx, ny) {
                                                Ok(()) => serde_json::json!({"ok": true}),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "wake" => {
                                            let pw = val.get("password").and_then(|v| v.as_str());
                                            let unlock = val.get("unlock").and_then(|v| v.as_bool()).unwrap_or(false);
                                            match wake_and_unlock(pw, unlock) {
                                                Ok(()) => serde_json::json!({"ok": true}),
                                                Err(e) => serde_json::json!({"ok": false, "error": e}),
                                            }
                                        }
                                        "file_start" => {
                                            let key = val.get("idempotency_key").and_then(|v| v.as_str()).unwrap_or("").to_string();
                                            let raw_name = val.get("filename").and_then(|v| v.as_str()).unwrap_or("file.bin");
                                            let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".to_string());
                                            let save_dir = PathBuf::from(home).join("Downloads").join("SmartScanner");
                                            if let Err(e) = fs::create_dir_all(&save_dir) {
                                                serde_json::json!({"ok": false, "error": format!("mkdir: {}", e)})
                                            } else {
                                                let safe_name = sanitize_filename(raw_name);
                                                let dest_path = unique_upload_path(&save_dir, &safe_name);
                                                match File::create(&dest_path) {
                                                    Ok(f) => {
                                                        let final_name = dest_path.file_name().and_then(|s| s.to_str()).unwrap_or(&safe_name).to_string();
                                                        bt_uploads.insert(key, BtUpload {
                                                            file: BufWriter::with_capacity(256 * 1024, f),
                                                            path: dest_path,
                                                            filename: final_name,
                                                            bytes: 0,
                                                        });
                                                        serde_json::json!({"ok": true})
                                                    }
                                                    Err(e) => serde_json::json!({"ok": false, "error": format!("create: {}", e)}),
                                                }
                                            }
                                        }
                                        "file_chunk" => {
                                            let key = val.get("idempotency_key").and_then(|v| v.as_str()).unwrap_or("");
                                            let b64 = val.get("data_b64").and_then(|v| v.as_str()).unwrap_or("");
                                            if let Some(up) = bt_uploads.get_mut(key) {
                                                match b64_decode(b64) {
                                                    Ok(bytes) => {
                                                        if let Err(e) = up.file.write_all(&bytes) {
                                                            serde_json::json!({"ok": false, "error": format!("write: {}", e)})
                                                        } else {
                                                            up.bytes += bytes.len() as u64;
                                                            serde_json::json!({"ok": true})
                                                        }
                                                    }
                                                    Err(e) => serde_json::json!({"ok": false, "error": e}),
                                                }
                                            } else {
                                                serde_json::json!({"ok": false, "error": "unknown upload key"})
                                            }
                                        }
                                        "file_end" => {
                                            let key = val.get("idempotency_key").and_then(|v| v.as_str()).unwrap_or("");
                                            if let Some(mut up) = bt_uploads.remove(key) {
                                                let _ = up.file.flush();
                                                println!(
                                                    "[{}] FILE (bt) {} ({}) -> {}",
                                                    timestamp(),
                                                    up.filename,
                                                    format_bytes(up.bytes),
                                                    up.path.display()
                                                );
                                                if !state_clone.config.no_notify {
                                                    send_notification(
                                                        "File received via Bluetooth",
                                                        &format!("{} ({}) saved to Downloads/SmartScanner", up.filename, format_bytes(up.bytes)),
                                                    );
                                                }
                                                serde_json::json!({"ok": true, "filename": up.filename, "bytes": up.bytes})
                                            } else {
                                                serde_json::json!({"ok": false, "error": "unknown upload key"})
                                            }
                                        }
                                        other => serde_json::json!({"ok": false, "error": format!("unknown cmd: {}", other)}),
                                    };
                                    let _ = writeln!(file, "{}", out_json);
                                    let _ = file.flush();
                                    continue;
                                }
                            }
                            let mut req =
                                serde_json::from_str::<ScanRequest>(trimmed).unwrap_or(ScanRequest {
                                    payload: trimmed.to_string(),
                                    format: "RAW".to_string(),
                                    source: "bluetooth".to_string(),
                                });
                            if req.source == "unknown" {
                                req.source = "bluetooth".to_string();
                            }
                            let resp = process_scan(&state_clone, req);
                            let line_out = serde_json::to_string(&resp)
                                .unwrap_or_else(|_| r#"{"ok":true}"#.to_string());
                            let _ = writeln!(file, "{}", line_out);
                            let _ = file.flush();
                        }
                    }
                }
                println!("[{}] BT   client disconnected", timestamp());
            });
        }
    }
}

#[cfg(not(target_os = "linux"))]
mod bluetooth {
    use super::*;
    pub fn run_rfcomm_server(_state: Arc<AppState>) {
        println!("Bluetooth RFCOMM server is only supported on Linux.");
    }
}

fn parse_args() -> Result<Config, String> {
    let mut cfg = Config::default();
    let args: Vec<String> = std::env::args().collect();
    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "--host" => {
                i += 1;
                cfg.host = args.get(i).ok_or("--host needs a value")?.clone();
            }
            "--port" => {
                i += 1;
                cfg.port = args
                    .get(i)
                    .ok_or("--port needs a value")?
                    .parse()
                    .map_err(|_| "invalid --port")?;
            }
            "--discovery-port" => {
                i += 1;
                cfg.discovery_port = args
                    .get(i)
                    .ok_or("--discovery-port needs a value")?
                    .parse()
                    .map_err(|_| "invalid --discovery-port")?;
            }
            "--bt-channel" => {
                i += 1;
                cfg.bt_channel = args
                    .get(i)
                    .ok_or("--bt-channel needs a value")?
                    .parse()
                    .map_err(|_| "invalid --bt-channel")?;
            }
            "--cooldown-ms" => {
                i += 1;
                let ms: u64 = args
                    .get(i)
                    .ok_or("--cooldown-ms needs a value")?
                    .parse()
                    .map_err(|_| "invalid --cooldown-ms")?;
                cfg.cooldown = Duration::from_millis(ms);
            }
            "--token" => {
                i += 1;
                cfg.token = Some(args.get(i).ok_or("--token needs a value")?.clone());
            }
            "--no-bt" => cfg.enable_bt = false,
            "--no-browser" => cfg.no_browser = true,
            "--no-notify" => cfg.no_notify = true,
            "-h" | "--help" => {
                println!(
                    "smart-scanner-daemon\n\n\
                     OPTIONS:\n\
                       --host <ADDR>           Bind address (default: 0.0.0.0)\n\
                       --port <PORT>           HTTP/Wi-Fi port (default: 8787)\n\
                       --discovery-port <PORT> UDP discovery port (default: 8788)\n\
                       --bt-channel <CH>       Bluetooth RFCOMM channel (default: 1)\n\
                       --cooldown-ms <MS>      Duplicate scan cooldown (default: 2500)\n\
                       --token <SECRET>        Require X-Scanner-Token on POST /scan\n\
                       --no-bt                 Disable Bluetooth RFCOMM listener\n\
                       --no-browser            Do not launch browser (dry-run log only)\n\
                       --no-notify             Disable desktop notifications"
                );
                std::process::exit(0);
            }
            other => return Err(format!("unknown argument: {}", other)),
        }
        i += 1;
    }
    Ok(cfg)
}

fn main() {
    let config = match parse_args() {
        Ok(c) => c,
        Err(e) => {
            eprintln!("error: {}", e);
            std::process::exit(2);
        }
    };

    let state = Arc::new(AppState {
        deduper: Mutex::new(Deduper::new(config.cooldown)),
        upload_keys: Mutex::new(HashMap::new()),
        clipboard: Mutex::new(ClipboardState {
            text: String::new(),
            seq: 0,
            origin: "pc".to_string(),
        }),
        inbox: Mutex::new(Vec::new()),
        next_inbox_id: Mutex::new(1),
        bio_sessions: Mutex::new(HashMap::new()),
        config,
    });

    println!(
        "=== Smart Scanner Daemon ({}) ===",
        state.config.hostname
    );
    let http_addr = format!("{}:{}", state.config.host, state.config.port);
    let listener = TcpListener::bind(&http_addr).unwrap_or_else(|e| {
        eprintln!("failed to bind {}: {}", http_addr, e);
        std::process::exit(1);
    });
    println!("[{}] Wi-Fi HTTP listening on http://{}", timestamp(), http_addr);

    let udp_state = Arc::clone(&state);
    thread::spawn(move || run_udp_discovery(udp_state));

    let clip_state = Arc::clone(&state);
    thread::spawn(move || run_clipboard_watcher(clip_state));

    if state.config.enable_bt {
        let bt_state = Arc::clone(&state);
        thread::spawn(move || bluetooth::run_rfcomm_server(bt_state));
    }

    for incoming in listener.incoming() {
        match incoming {
            Ok(stream) => {
                let s = Arc::clone(&state);
                thread::spawn(move || handle_http_client(stream, s));
            }
            Err(e) => eprintln!("[{}] WARN HTTP accept error: {}", timestamp(), e),
        }
    }
}
