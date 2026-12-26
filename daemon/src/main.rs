use serde::{Deserialize, Serialize};
use std::collections::hash_map::DefaultHasher;
use std::collections::HashMap;
use std::fs::{self, File};
use std::hash::{Hash, Hasher};
use std::io::{BufRead, BufReader, BufWriter, Read, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const DEFAULT_HTTP_PORT: u16 = 8787;
const DEFAULT_DISCOVERY_PORT: u16 = 8788;
const DEFAULT_BT_CHANNEL: u8 = 1;
const DEFAULT_COOLDOWN_MS: u64 = 2500;
const DISCOVER_MAGIC: &str = "DE_LIBRARIAN_DISCOVER";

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
    version: &'a str,
    hostname: &'a str,
    port: u16,
    bt_channel: u8,
    paired: bool,
    display_server: &'a str,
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

struct WatchState {
    screen: bool,
    screen_w: u32,
    terminal: bool,
    term_source: String,
}

struct EventBus {
    seq: Mutex<u64>,
    cv: Condvar,
}

impl EventBus {
    fn new() -> Self {
        Self {
            seq: Mutex::new(0),
            cv: Condvar::new(),
        }
    }

    fn current_seq(&self) -> u64 {
        *self.seq.lock().unwrap()
    }

    fn notify(&self) {
        let mut seq = self.seq.lock().unwrap();
        *seq = seq.saturating_add(1);
        self.cv.notify_all();
    }

    fn wait_timeout(&self, seen_seq: u64, timeout: Duration) -> u64 {
        let guard = self.seq.lock().unwrap();
        if *guard != seen_seq {
            return *guard;
        }
        let (guard, _) = self.cv.wait_timeout(guard, timeout).unwrap();
        *guard
    }
}

struct AppState {
    config: Config,
    deduper: Mutex<Deduper>,
    upload_keys: Mutex<HashMap<String, Instant>>,
    clipboard: Mutex<ClipboardState>,
    inbox: Mutex<Vec<InboxItem>>,
    next_inbox_id: Mutex<u64>,
    bio_sessions: Mutex<HashMap<String, TcpStream>>,
    events: EventBus,
    watch: Mutex<WatchState>,
    display_geom: Mutex<(i32, i32, Instant)>,
    media_paused_by_call: Mutex<bool>,
    runtime_token: Mutex<Option<String>>,
}

fn detect_hostname() -> String {
    if let Ok(name) = std::fs::read_to_string("/etc/hostname") {
        let trimmed = name.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }
    std::env::var("HOSTNAME").unwrap_or_else(|_| "de-librarian-pc".to_string())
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
            let mut changed = false;
            {
                let mut clip = state.clipboard.lock().unwrap();
                if current != clip.text {
                    clip.text = current;
                    clip.seq = clip.seq.saturating_add(1);
                    clip.origin = "pc".to_string();
                    changed = true;
                }
            }
            if changed {
                state.events.notify();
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
        .args(["new-session", "-d", "-s", "de-librarian", "-c", &home])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("tmux new-session failed: {}", e))?;
    if !status.success() {
        return Err(format!("tmux exited with {}", status));
    }
    Ok("de-librarian".to_string())
}

fn capture_terminal(source: &str) -> Result<(String, String), String> {
    if source == "daemon" {
        let out = Command::new("journalctl")
            .args(["--user", "-u", "de-librarian.service", "-n", "80", "--no-pager"])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
            .map_err(|e| format!("journalctl failed: {}", e))?;
        let text = String::from_utf8_lossy(&out.stdout).to_string();
        return Ok(("de-librarian.service".to_string(), text));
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

fn is_wayland() -> bool {
    std::env::var_os("WAYLAND_DISPLAY").is_some()
        || std::env::var("XDG_SESSION_TYPE")
            .map(|v| v.eq_ignore_ascii_case("wayland"))
            .unwrap_or(false)
}

fn config_dir() -> PathBuf {
    let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".to_string());
    PathBuf::from(home).join(".config").join("de-librarian")
}

fn token_file_path() -> PathBuf {
    config_dir().join("token")
}

fn load_saved_token() -> Option<String> {
    let raw = std::fs::read_to_string(token_file_path()).ok()?;
    let trimmed = raw.trim().to_string();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed)
    }
}

fn save_token(token: &str) -> Result<(), String> {
    let dir = config_dir();
    std::fs::create_dir_all(&dir).map_err(|e| format!("mkdir config: {}", e))?;
    let path = token_file_path();
    std::fs::write(&path, format!("{}\n", token.trim()))
        .map_err(|e| format!("write token: {}", e))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600));
    }
    Ok(())
}

fn generate_random_token() -> String {
    let mut bytes = [0u8; 16];
    if let Ok(mut f) = File::open("/dev/urandom") {
        let _ = f.read_exact(&mut bytes);
    } else {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        for (i, b) in bytes.iter_mut().enumerate() {
            *b = ((nanos >> ((i % 16) * 4)) & 0xff) as u8 ^ (i as u8 * 37);
        }
    }
    let mut s = String::with_capacity(32);
    for b in &bytes {
        s.push_str(&format!("{:02x}", b));
    }
    s
}

fn detect_lan_ip() -> String {
    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
        if sock.connect("8.8.8.8:80").is_ok() {
            if let Ok(addr) = sock.local_addr() {
                return addr.ip().to_string();
            }
        }
    }
    "127.0.0.1".to_string()
}

fn build_pair_uri(hostname: &str, port: u16, token: &str) -> String {
    let ip = detect_lan_ip();
    format!(
        "delibrarian://pair?host={}&port={}&token={}&name={}",
        ip,
        port,
        token,
        hostname.replace(' ', "_")
    )
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct MacroEntry {
    id: String,
    label: String,
    cmd: String,
}

fn macros_file_path() -> PathBuf {
    config_dir().join("macros.json")
}

fn load_macros() -> Vec<MacroEntry> {
    let path = macros_file_path();
    if let Ok(raw) = std::fs::read_to_string(&path) {
        if let Ok(list) = serde_json::from_str::<Vec<MacroEntry>>(&raw) {
            return list;
        }
    }
    let defaults = vec![
        MacroEntry {
            id: "lock".to_string(),
            label: "Lock PC".to_string(),
            cmd: "loginctl lock-session || xdg-screensaver lock".to_string(),
        },
        MacroEntry {
            id: "sleep".to_string(),
            label: "Sleep PC".to_string(),
            cmd: "systemctl suspend".to_string(),
        },
        MacroEntry {
            id: "terminal".to_string(),
            label: "Terminal".to_string(),
            cmd: "x-terminal-emulator || gnome-terminal || xfce4-terminal || konsole || alacritty".to_string(),
        },
        MacroEntry {
            id: "files".to_string(),
            label: "Files".to_string(),
            cmd: "xdg-open \"$HOME\"".to_string(),
        },
    ];
    let _ = std::fs::create_dir_all(config_dir());
    if let Ok(json) = serde_json::to_string_pretty(&defaults) {
        let _ = std::fs::write(&path, json);
    }
    defaults
}

fn capture_screen_jpeg(target_w: u32) -> Result<(Vec<u8>, i32, i32), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let (w, h) = get_display_geometry(&display);

    if is_wayland() {
        if let Ok(out) = Command::new("grim")
            .args(["-t", "jpeg", "-q", "75", "-"])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
        {
            if out.status.success() && !out.stdout.is_empty() {
                return Ok((out.stdout, w, h));
            }
        }
    }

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

fn get_cached_display_geometry(state: &AppState, display: &str) -> (i32, i32) {
    {
        let geom = state.display_geom.lock().unwrap();
        if geom.0 > 0 && geom.1 > 0 && geom.2.elapsed() < Duration::from_secs(10) {
            return (geom.0, geom.1);
        }
    }
    let (w, h) = get_display_geometry(display);
    let mut geom = state.display_geom.lock().unwrap();
    *geom = (w, h, Instant::now());
    (w, h)
}

fn handle_screen_h264_stream(mut stream: TcpStream, state: Arc<AppState>, path: &str) {
    let target_w: u32 = query_param(path, "w")
        .and_then(|v| v.parse().ok())
        .unwrap_or(1280)
        .clamp(480, 1920);
    let fps: u32 = query_param(path, "fps")
        .and_then(|v| v.parse().ok())
        .unwrap_or(30)
        .clamp(10, 60);

    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let (w, h) = get_cached_display_geometry(&state, &display);
    let out_w = (target_w as i32).min(w.max(640)) & !1;
    let out_h = (((h as i64 * out_w as i64) / w.max(1) as i64) as i32) & !1;
    let size_arg = format!("{}x{}", w, h);
    let scale_arg = format!("scale={}:{},format=yuv420p", out_w, out_h.max(240));
    let fps_arg = fps.to_string();

    let mut child = match Command::new("ffmpeg")
        .env("DISPLAY", &display)
        .args([
            "-loglevel",
            "error",
            "-f",
            "x11grab",
            "-framerate",
            &fps_arg,
            "-draw_mouse",
            "1",
            "-video_size",
            &size_arg,
            "-i",
            &display,
            "-vf",
            &scale_arg,
            "-c:v",
            "libx264",
            "-preset",
            "ultrafast",
            "-tune",
            "zerolatency",
            "-profile:v",
            "baseline",
            "-level",
            "3.1",
            "-g",
            &fps_arg,
            "-bf",
            "0",
            "-b:v",
            "2200k",
            "-maxrate",
            "3200k",
            "-bufsize",
            "1000k",
            "-f",
            "h264",
            "pipe:1",
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
    {
        Ok(c) => c,
        Err(e) => {
            let body = serde_json::json!({"ok": false, "error": format!("ffmpeg h264 spawn failed: {}", e)}).to_string();
            write_http_response(&mut stream, "500 Internal Server Error", &body);
            return;
        }
    };

    let Some(mut stdout) = child.stdout.take() else {
        let _ = child.kill();
        let _ = child.wait();
        write_http_response(&mut stream, "500 Internal Server Error", r#"{"ok":false,"error":"no ffmpeg stdout"}"#);
        return;
    };

    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    let headers = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: application/x-h264-nalu\r\nX-Video-Width: {}\r\nX-Video-Height: {}\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n",
        out_w,
        out_h.max(240)
    );
    if stream.write_all(headers.as_bytes()).is_err() || stream.flush().is_err() {
        let _ = child.kill();
        let _ = child.wait();
        return;
    }

    let mut buf = Vec::with_capacity(256 * 1024);
    let mut chunk = [0u8; 64 * 1024];

    fn find_start_code(data: &[u8], from: usize) -> Option<usize> {
        if data.len() < from + 4 {
            return None;
        }
        let mut i = from;
        while i + 3 < data.len() {
            if data[i] == 0x00 && data[i + 1] == 0x00 {
                if data[i + 2] == 0x01 {
                    return Some(i);
                }
                if i + 4 <= data.len() && data[i + 2] == 0x00 && data[i + 3] == 0x01 {
                    return Some(i);
                }
            }
            i += 1;
        }
        None
    }

    loop {
        match stdout.read(&mut chunk) {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                buf.extend_from_slice(&chunk[..n]);
                loop {
                    let Some(start) = find_start_code(&buf, 0) else {
                        if buf.len() > 4 {
                            let keep = buf.len() - 4;
                            buf.drain(0..keep);
                        }
                        break;
                    };
                    if start > 0 {
                        buf.drain(0..start);
                    }
                    let next_search = if buf.len() >= 4 && buf[2] == 0x00 { 4 } else { 3 };
                    let Some(end) = find_start_code(&buf, next_search) else {
                        break;
                    };
                    let nalu = &buf[..end];
                    let len_be = (nalu.len() as u32).to_be_bytes();
                    if stream.write_all(&len_be).is_err()
                        || stream.write_all(nalu).is_err()
                        || stream.flush().is_err()
                    {
                        let _ = child.kill();
                        let _ = child.wait();
                        return;
                    }
                    buf.drain(0..end);
                }
                if buf.len() > 2 * 1024 * 1024 {
                    buf.clear();
                }
            }
        }
    }

    let _ = child.kill();
    let _ = child.wait();
}

fn handle_screen_mjpeg_stream(mut stream: TcpStream, state: Arc<AppState>, path: &str) {
    let target_w: u32 = query_param(path, "w")
        .and_then(|v| v.parse().ok())
        .unwrap_or(840)
        .clamp(320, 1280);
    let fps: u32 = query_param(path, "fps")
        .and_then(|v| v.parse().ok())
        .unwrap_or(18)
        .clamp(5, 30);

    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let (w, h) = get_cached_display_geometry(&state, &display);
    let size_arg = format!("{}x{}", w, h);
    let scale_arg = format!("scale={}:-1", target_w);
    let fps_arg = fps.to_string();

    let mut child = match Command::new("ffmpeg")
        .env("DISPLAY", &display)
        .args([
            "-loglevel",
            "error",
            "-f",
            "x11grab",
            "-framerate",
            &fps_arg,
            "-draw_mouse",
            "1",
            "-video_size",
            &size_arg,
            "-i",
            &display,
            "-vf",
            &scale_arg,
            "-q:v",
            "9",
            "-f",
            "mjpeg",
            "pipe:1",
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
    {
        Ok(c) => c,
        Err(e) => {
            let body = serde_json::json!({"ok": false, "error": format!("ffmpeg spawn failed: {}", e)}).to_string();
            write_http_response(&mut stream, "500 Internal Server Error", &body);
            return;
        }
    };

    let Some(mut stdout) = child.stdout.take() else {
        let _ = child.kill();
        let _ = child.wait();
        write_http_response(&mut stream, "500 Internal Server Error", r#"{"ok":false,"error":"no ffmpeg stdout"}"#);
        return;
    };

    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    let headers = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n";
    if stream.write_all(headers.as_bytes()).is_err() || stream.flush().is_err() {
        let _ = child.kill();
        let _ = child.wait();
        return;
    }

    let mut buf = Vec::with_capacity(256 * 1024);
    let mut chunk = [0u8; 64 * 1024];
    let mut frame_start: Option<usize> = None;

    loop {
        match stdout.read(&mut chunk) {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                let prev_len = buf.len();
                buf.extend_from_slice(&chunk[..n]);

                loop {
                    if frame_start.is_none() {
                        let search_from = prev_len.saturating_sub(1);
                        let mut found = None;
                        for i in search_from..buf.len().saturating_sub(1) {
                            if buf[i] == 0xFF && buf[i + 1] == 0xD8 {
                                found = Some(i);
                                break;
                            }
                        }
                        if let Some(pos) = found {
                            if pos > 0 {
                                buf.drain(0..pos);
                            }
                            frame_start = Some(0);
                        } else {
                            if buf.len() > 1 {
                                let last = buf[buf.len() - 1];
                                buf.clear();
                                buf.push(last);
                            }
                            break;
                        }
                    }

                    if let Some(start) = frame_start {
                        let mut end_pos = None;
                        for i in (start + 2)..buf.len().saturating_sub(1) {
                            if buf[i] == 0xFF && buf[i + 1] == 0xD9 {
                                end_pos = Some(i + 2);
                                break;
                            }
                        }
                        if let Some(end) = end_pos {
                            let jpeg = &buf[start..end];
                            let part_hdr = format!(
                                "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
                                jpeg.len()
                            );
                            if stream.write_all(part_hdr.as_bytes()).is_err()
                                || stream.write_all(jpeg).is_err()
                                || stream.write_all(b"\r\n").is_err()
                                || stream.flush().is_err()
                            {
                                let _ = child.kill();
                                let _ = child.wait();
                                return;
                            }
                            buf.drain(0..end);
                            frame_start = None;
                        } else {
                            break;
                        }
                    }
                }

                if buf.len() > 4 * 1024 * 1024 {
                    buf.clear();
                    frame_start = None;
                }
            }
        }
    }

    let _ = child.kill();
    let _ = child.wait();
}

fn control_mouse_ext(state: &AppState, action: &str, nx: f64, ny: f64, dx: i32, dy: i32) -> Result<(), String> {
    let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
    let dxs = dx.to_string();
    let dys = dy.to_string();

    let (w, h) = get_cached_display_geometry(state, &display);
    let x = ((nx.clamp(0.0, 1.0)) * (w as f64)).round() as i32;
    let y = ((ny.clamp(0.0, 1.0)) * (h as f64)).round() as i32;
    let xs = x.to_string();
    let ys = y.to_string();

    let args: Vec<&str> = match action {
        "rmove" => vec!["mousemove_relative", "--", &dxs, &dys],
        "click_cur" => vec!["click", "1"],
        "rclick_cur" => vec!["click", "3"],
        "dclick_cur" => vec!["click", "--repeat", "2", "1"],
        "down_cur" => vec!["mousedown", "1"],
        "up_cur" => vec!["mouseup", "1"],
        "scroll_up_cur" => vec!["click", "--repeat", "2", "4"],
        "scroll_down_cur" => vec!["click", "--repeat", "2", "5"],
        "alt_tab" => vec!["key", "alt+Tab"],
        "alt_shift_tab" => vec!["key", "alt+Shift+Tab"],
        "ws_next" => vec!["key", "ctrl+alt+Right"],
        "ws_prev" => vec!["key", "ctrl+alt+Left"],
        "click" => vec!["mousemove", &xs, &ys, "click", "1"],
        "rclick" => vec!["mousemove", &xs, &ys, "click", "3"],
        "dclick" => vec!["mousemove", &xs, &ys, "click", "--repeat", "2", "1"],
        "down" => vec!["mousemove", &xs, &ys, "mousedown", "1"],
        "up" => vec!["mousemove", &xs, &ys, "mouseup", "1"],
        "scroll_up" => vec!["mousemove", &xs, &ys, "click", "--repeat", "3", "4"],
        "scroll_down" => vec!["mousemove", &xs, &ys, "click", "--repeat", "3", "5"],
        "move" => vec!["mousemove", &xs, &ys],
        other => return Err(format!("unknown mouse action: {}", other)),
    };

    if is_wayland() {
        let yd_ok = match action {
            "rmove" => Command::new("ydotool")
                .args(["mousemove", "-x", &dxs, "-y", &dys])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            "click_cur" => Command::new("ydotool")
                .args(["click", "0xC0"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            "rclick_cur" => Command::new("ydotool")
                .args(["click", "0xC1"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            "scroll_up" | "scroll_up_cur" => Command::new("ydotool")
                .args(["mousemove", "-w", "--", "0", "3"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            "scroll_down" | "scroll_down_cur" => Command::new("ydotool")
                .args(["mousemove", "-w", "--", "0", "-3"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            "click" => Command::new("ydotool")
                .args(["mousemove", "-a", "-x", &xs, "-y", &ys])
                .status()
                .map(|s| s.success())
                .unwrap_or(false)
                && Command::new("ydotool")
                    .args(["click", "0xC0"])
                    .status()
                    .map(|s| s.success())
                    .unwrap_or(false),
            "rclick" => Command::new("ydotool")
                .args(["mousemove", "-a", "-x", &xs, "-y", &ys])
                .status()
                .map(|s| s.success())
                .unwrap_or(false)
                && Command::new("ydotool")
                    .args(["click", "0xC1"])
                    .status()
                    .map(|s| s.success())
                    .unwrap_or(false),
            "move" => Command::new("ydotool")
                .args(["mousemove", "-a", "-x", &xs, "-y", &ys])
                .status()
                .map(|s| s.success())
                .unwrap_or(false),
            _ => false,
        };
        if yd_ok {
            return Ok(());
        }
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

fn control_mouse(state: &AppState, action: &str, nx: f64, ny: f64) -> Result<(), String> {
    control_mouse_ext(state, action, nx, ny, 0, 0)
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
        if is_wayland() {
            let wt_ok = Command::new("wtype")
                .args(["-k", allowed])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if wt_ok {
                return Ok(());
            }
        }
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
        if is_wayland() {
            let wt_ok = Command::new("wtype")
                .args(["--", t])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if wt_ok {
                return Ok(());
            }
            let yd_ok = Command::new("ydotool")
                .args(["type", "--", t])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if yd_ok {
                return Ok(());
            }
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

fn extract_otp_code(app: &str, title: &str, text: &str) -> Option<String> {
    let combined = format!("{} {} {}", app, title, text);
    let lower = combined.to_ascii_lowercase();
    let has_otp_hint = [
        "otp",
        "code",
        "verif",
        "2fa",
        "two-factor",
        "passcode",
        "pin",
        "token",
        "auth",
        "confirm",
        "security",
        "one-time",
        "one time",
        "login",
        "sign-in",
        "sign in",
    ]
    .iter()
    .any(|kw| lower.contains(kw));
    if !has_otp_hint {
        return None;
    }

    let search = format!("{} {}", title, text);
    for raw_tok in search.split_whitespace() {
        let trimmed = raw_tok.trim_matches(|c: char| !c.is_ascii_alphanumeric() && c != '-');
        if trimmed.is_empty() {
            continue;
        }
        // Support 3-3 or 4-4 hyphenated codes like 123-456
        let digits_only: String = if trimmed.contains('-') && trimmed.chars().all(|c| c.is_ascii_digit() || c == '-') {
            trimmed.replace('-', "")
        } else if trimmed.chars().all(|c| c.is_ascii_digit()) {
            trimmed.to_string()
        } else {
            continue;
        };
        if (4..=8).contains(&digits_only.len()) {
            return Some(digits_only);
        }
    }
    None
}

fn send_notification_with_app(app_name: &str, title: &str, body: &str) {
    let _ = Command::new("notify-send")
        .arg("--app-name")
        .arg(if app_name.is_empty() { "De Librarian" } else { app_name })
        .arg(title)
        .arg(body)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();
}

fn list_mpris_players() -> Vec<String> {
    let Ok(out) = Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            "org.freedesktop.DBus",
            "--object-path",
            "/org/freedesktop/DBus",
            "--method",
            "org.freedesktop.DBus.ListNames",
        ])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    else {
        return Vec::new();
    };
    if !out.status.success() {
        return Vec::new();
    }
    let s = String::from_utf8_lossy(&out.stdout);
    let mut players = Vec::new();
    for part in s.split('\'') {
        if part.starts_with("org.mpris.MediaPlayer2.") {
            players.push(part.to_string());
        }
    }
    players
}

fn mpris_get_prop(player: &str, prop: &str) -> String {
    let Ok(out) = Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            player,
            "--object-path",
            "/org/mpris/MediaPlayer2",
            "--method",
            "org.freedesktop.DBus.Properties.Get",
            "org.mpris.MediaPlayer2.Player",
            prop,
        ])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    else {
        return String::new();
    };
    if !out.status.success() {
        return String::new();
    }
    String::from_utf8_lossy(&out.stdout).trim().to_string()
}

fn extract_mpris_field(metadata: &str, key: &str) -> String {
    let needle = format!("'{}':", key);
    let Some(pos) = metadata.find(&needle) else {
        return String::new();
    };
    let rest = &metadata[pos + needle.len()..];
    if let Some(q1) = rest.find('\'') {
        let after = &rest[q1 + 1..];
        if let Some(q2) = after.find('\'') {
            return after[..q2].to_string();
        }
    }
    String::new()
}

fn mpris_call(player: &str, method: &str) -> Result<(), String> {
    let full_method = format!("org.mpris.MediaPlayer2.Player.{}", method);
    let status = Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            player,
            "--object-path",
            "/org/mpris/MediaPlayer2",
            "--method",
            &full_method,
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("gdbus failed: {}", e))?;
    if !status.success() {
        return Err(format!("gdbus exited with {}", status));
    }
    Ok(())
}

fn mpris_seek(player: &str, offset_us: i64) -> Result<(), String> {
    let off = offset_us.to_string();
    let status = Command::new("gdbus")
        .args([
            "call",
            "--session",
            "--dest",
            player,
            "--object-path",
            "/org/mpris/MediaPlayer2",
            "--method",
            "org.mpris.MediaPlayer2.Player.Seek",
            &off,
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| format!("gdbus seek failed: {}", e))?;
    if !status.success() {
        return Err(format!("gdbus seek exited with {}", status));
    }
    Ok(())
}

fn get_system_volume() -> (i32, bool) {
    if let Ok(out) = Command::new("wpctl")
        .args(["get-volume", "@DEFAULT_AUDIO_SINK@"])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            let muted = s.contains("[MUTED]");
            for tok in s.split_whitespace() {
                if let Ok(v) = tok.parse::<f64>() {
                    let pct = (v * 100.0).round() as i32;
                    return (pct.clamp(0, 150), muted);
                }
            }
        }
    }
    if let Ok(out) = Command::new("pactl")
        .args(["get-sink-volume", "@DEFAULT_SINK@"])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout);
            let mut pct = 50;
            for tok in s.split_whitespace() {
                if let Some(num) = tok.strip_suffix('%') {
                    if let Ok(v) = num.parse::<i32>() {
                        pct = v.clamp(0, 150);
                        break;
                    }
                }
            }
            let muted = Command::new("pactl")
                .args(["get-sink-mute", "@DEFAULT_SINK@"])
                .stdin(Stdio::null())
                .stderr(Stdio::null())
                .output()
                .ok()
                .map(|m| String::from_utf8_lossy(&m.stdout).to_lowercase().contains("yes"))
                .unwrap_or(false);
            return (pct, muted);
        }
    }
    (50, false)
}

fn get_media_status_json() -> serde_json::Value {
    let players = list_mpris_players();
    let mut chosen: Option<(String, String)> = None;
    for p in &players {
        let st = mpris_get_prop(p, "PlaybackStatus");
        let clean_st = st
            .trim_start_matches("(<'")
            .trim_end_matches("'>,)")
            .trim_matches(|c| c == '(' || c == ')' || c == '<' || c == '>' || c == '\'' || c == ',')
            .to_string();
        if clean_st == "Playing" {
            chosen = Some((p.clone(), clean_st));
            break;
        }
        if chosen.is_none() {
            chosen = Some((p.clone(), clean_st));
        }
    }

    let (player, status, title, artist) = if let Some((p, st)) = chosen {
        let meta = mpris_get_prop(&p, "Metadata");
        let title = extract_mpris_field(&meta, "xesam:title");
        let artist = extract_mpris_field(&meta, "xesam:artist");
        (p, st, title, artist)
    } else {
        (String::new(), "Stopped".to_string(), String::new(), String::new())
    };
    let (volume, muted) = get_system_volume();
    serde_json::json!({
        "ok": true,
        "player": player,
        "status": status,
        "title": title,
        "artist": artist,
        "volume": volume,
        "muted": muted,
    })
}

fn handle_media_action(state: &AppState, action: &str, value: Option<f64>) -> Result<serde_json::Value, String> {
    let players = list_mpris_players();
    let target_player = players
        .iter()
        .find(|p| mpris_get_prop(p, "PlaybackStatus").contains("Playing"))
        .or_else(|| players.first())
        .cloned();

    match action {
        "play_pause" => {
            if let Some(p) = &target_player {
                mpris_call(p, "PlayPause")?;
            }
        }
        "next" => {
            if let Some(p) = &target_player {
                mpris_call(p, "Next")?;
            }
        }
        "prev" => {
            if let Some(p) = &target_player {
                mpris_call(p, "Previous")?;
            }
        }
        "seek_back" => {
            if let Some(p) = &target_player {
                mpris_seek(p, -10_000_000)?;
            }
        }
        "seek_fwd" => {
            if let Some(p) = &target_player {
                mpris_seek(p, 10_000_000)?;
            }
        }
        "vol_up" => {
            let ok = Command::new("wpctl")
                .args(["set-volume", "-l", "1.0", "@DEFAULT_AUDIO_SINK@", "5%+"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if !ok {
                let _ = Command::new("pactl")
                    .args(["set-sink-volume", "@DEFAULT_SINK@", "+5%"])
                    .status();
            }
        }
        "vol_down" => {
            let ok = Command::new("wpctl")
                .args(["set-volume", "@DEFAULT_AUDIO_SINK@", "5%-"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if !ok {
                let _ = Command::new("pactl")
                    .args(["set-sink-volume", "@DEFAULT_SINK@", "-5%"])
                    .status();
            }
        }
        "vol_set" => {
            let raw_pct = value.unwrap_or(50.0).clamp(0.0, 100.0);
            let arg = format!("{:.2}", raw_pct / 100.0);
            let ok = Command::new("wpctl")
                .args(["set-volume", "@DEFAULT_AUDIO_SINK@", &arg])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if !ok {
                let pct_arg = format!("{}%", raw_pct.round() as i32);
                let _ = Command::new("pactl")
                    .args(["set-sink-volume", "@DEFAULT_SINK@", &pct_arg])
                    .status();
            }
        }
        "mute" => {
            let ok = Command::new("wpctl")
                .args(["set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if !ok {
                let _ = Command::new("pactl")
                    .args(["set-sink-mute", "@DEFAULT_SINK@", "toggle"])
                    .status();
            }
        }
        "call_ringing" => {
            let mut paused_any = false;
            for p in &players {
                if mpris_get_prop(p, "PlaybackStatus").contains("Playing") {
                    if mpris_call(p, "Pause").is_ok() {
                        paused_any = true;
                    }
                }
            }
            if paused_any {
                *state.media_paused_by_call.lock().unwrap() = true;
                println!("[{}] MEDIA auto-paused (phone call)", timestamp());
            }
        }
        "call_ended" => {
            let should_resume = {
                let mut flag = state.media_paused_by_call.lock().unwrap();
                let cur = *flag;
                *flag = false;
                cur
            };
            if should_resume {
                if let Some(p) = &target_player {
                    let _ = mpris_call(p, "Play");
                    println!("[{}] MEDIA auto-resumed (call ended)", timestamp());
                }
            }
        }
        "status" => {}
        other => return Err(format!("unknown media action: {}", other)),
    }

    Ok(get_media_status_json())
}

fn send_notification(title: &str, body: &str) {
    let truncated = if body.len() > 160 {
        format!("{}…", &body[..160])
    } else {
        body.to_string()
    };
    let _ = Command::new("notify-send")
        .args(["--app-name=De Librarian", title, &truncated])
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
    let save_dir = PathBuf::from(home).join("Downloads").join("DeLibrarian");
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
            &format!("{} ({}) saved to Downloads/DeLibrarian", final_name, format_bytes(total)),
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

fn query_param<'a>(path: &'a str, key: &str) -> Option<&'a str> {
    let (_, query) = path.split_once('?')?;
    for pair in query.split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            if k == key {
                return Some(v);
            }
        }
    }
    None
}

fn write_sse_event(stream: &mut TcpStream, event: &str, data: &str) -> std::io::Result<()> {
    let payload = format!("event: {}\ndata: {}\n\n", event, data);
    stream.write_all(payload.as_bytes())?;
    stream.flush()
}

fn handle_sse_events(mut stream: TcpStream, state: Arc<AppState>, path: &str) {
    let _ = stream.set_read_timeout(None);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(10)));

    let headers = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nAccess-Control-Allow-Origin: *\r\n\r\n";
    if stream.write_all(headers.as_bytes()).is_err() || stream.flush().is_err() {
        return;
    }

    let mut last_clip_seq: u64 = query_param(path, "clip_seq")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);
    {
        let mut watch = state.watch.lock().unwrap();
        if let Some(v) = query_param(path, "screen") {
            watch.screen = v == "1" || v == "true";
        }
        if let Some(w) = query_param(path, "screen_w").and_then(|v| v.parse::<u32>().ok()) {
            watch.screen_w = w.clamp(320, 1280);
        }
        if let Some(v) = query_param(path, "terminal") {
            watch.terminal = v == "1" || v == "true";
        }
        if let Some(src) = query_param(path, "term_source") {
            if !src.is_empty() {
                watch.term_source = src.to_string();
            }
        }
    }

    let mut last_inbox_ids: Vec<u64> = Vec::new();
    let mut last_term_output = String::new();
    let mut last_term_source = String::new();
    let mut last_screen_hash: u64 = 0;
    let mut last_term_check = Instant::now() - Duration::from_secs(1);
    let mut last_screen_check = Instant::now() - Duration::from_secs(1);
    let mut last_keepalive = Instant::now();
    let mut seen_bus_seq = state.events.current_seq();

    loop {
        // 1. Clipboard push
        let clip_payload = {
            let clip = state.clipboard.lock().unwrap();
            if clip.seq > last_clip_seq && !clip.text.is_empty() {
                last_clip_seq = clip.seq;
                if clip.origin != "phone" {
                    Some(
                        serde_json::json!({
                            "seq": clip.seq,
                            "origin": clip.origin,
                            "text": clip.text,
                        })
                        .to_string(),
                    )
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some(data) = clip_payload {
            if write_sse_event(&mut stream, "clipboard", &data).is_err() {
                break;
            }
            last_keepalive = Instant::now();
        }

        // 2. Inbox push (PC -> Phone)
        let inbox_payload = {
            let inbox = state.inbox.lock().unwrap();
            if inbox.is_empty() {
                last_inbox_ids.clear();
                None
            } else {
                let ids: Vec<u64> = inbox.iter().map(|it| it.id).collect();
                if ids != last_inbox_ids {
                    last_inbox_ids = ids;
                    Some(serde_json::json!({ "items": *inbox }).to_string())
                } else {
                    None
                }
            }
        };
        if let Some(data) = inbox_payload {
            if write_sse_event(&mut stream, "inbox", &data).is_err() {
                break;
            }
            last_keepalive = Instant::now();
        }

        // 3. Watch state for terminal & screen diff streaming
        let (watch_screen, screen_w, watch_term, term_source) = {
            let w = state.watch.lock().unwrap();
            (w.screen, w.screen_w, w.terminal, w.term_source.clone())
        };

        if !watch_term {
            last_term_output.clear();
        } else if last_term_check.elapsed() >= Duration::from_millis(140) {
            last_term_check = Instant::now();
            if let Ok((session, output)) = capture_terminal(&term_source) {
                if output != last_term_output || term_source != last_term_source {
                    last_term_output = output.clone();
                    last_term_source = term_source;
                    let data = serde_json::json!({
                        "session": session,
                        "output": output,
                    })
                    .to_string();
                    if write_sse_event(&mut stream, "terminal", &data).is_err() {
                        break;
                    }
                    last_keepalive = Instant::now();
                }
            }
        }

        if !watch_screen {
            last_screen_hash = 0;
        } else if last_screen_check.elapsed() >= Duration::from_millis(240) {
            last_screen_check = Instant::now();
            if let Ok((jpeg, w, h)) = capture_screen_jpeg(screen_w) {
                let mut hasher = DefaultHasher::new();
                jpeg.hash(&mut hasher);
                let hash = hasher.finish();
                if hash != last_screen_hash {
                    last_screen_hash = hash;
                    let data = serde_json::json!({
                        "w": w,
                        "h": h,
                        "jpeg_b64": b64_encode(&jpeg),
                    })
                    .to_string();
                    if write_sse_event(&mut stream, "screen", &data).is_err() {
                        break;
                    }
                    last_keepalive = Instant::now();
                }
            }
        }

        if last_keepalive.elapsed() >= Duration::from_secs(15) {
            if stream.write_all(b": keepalive\n\n").is_err() || stream.flush().is_err() {
                break;
            }
            last_keepalive = Instant::now();
        }

        let wait_dur = if watch_term || watch_screen {
            Duration::from_millis(120)
        } else {
            Duration::from_secs(5)
        };
        let next_seq = state.events.wait_timeout(seen_bus_seq, wait_dur);
        if next_seq != seen_bus_seq {
            seen_bus_seq = next_seq;
            // Force immediate check of terminal/screen when woken by input/watch change.
            last_term_check = Instant::now() - Duration::from_secs(1);
            last_screen_check = Instant::now() - Duration::from_secs(1);
        }
    }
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

    let query_token = query_param(path, "token");
    let effective_token = provided_token.as_deref().or(query_token.as_deref());
    let active_expected = state.runtime_token.lock().unwrap().clone();
    let is_loopback = stream
        .peer_addr()
        .map(|a| a.ip().is_loopback())
        .unwrap_or(false);

    if let Some(expected) = &active_expected {
        let is_public = path.starts_with("/ping") || (is_loopback && path.starts_with("/pair/local"));
        if !is_public && effective_token != Some(expected.as_str()) {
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
            service: "de-librarian",
            version: "0.1.0",
            hostname: &state.config.hostname,
            port: state.config.port,
            bt_channel: state.config.bt_channel,
            paired: active_expected.is_some(),
            display_server: if is_wayland() { "wayland" } else { "x11" },
        };
        let body = serde_json::to_string(&resp).unwrap_or_else(|_| r#"{"ok":true}"#.to_string());
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "GET" && path.starts_with("/pair/local") {
        if !is_loopback {
            write_http_response(
                &mut stream,
                "403 Forbidden",
                r#"{"ok":false,"error":"loopback only"}"#,
            );
            return;
        }
        let rotate = query_param(path, "rotate").as_deref() == Some("1");
        let tok = {
            let mut guard = state.runtime_token.lock().unwrap();
            if rotate || guard.is_none() {
                let new_tok = generate_random_token();
                let _ = save_token(&new_tok);
                *guard = Some(new_tok.clone());
                new_tok
            } else {
                guard.clone().unwrap()
            }
        };
        let uri = build_pair_uri(&state.config.hostname, state.config.port, &tok);
        let body = serde_json::json!({
            "ok": true,
            "uri": uri,
            "token": tok,
            "hostname": state.config.hostname,
            "port": state.config.port,
            "host": detect_lan_ip(),
        })
        .to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "GET" && path.starts_with("/macros") {
        let list = load_macros();
        let body = serde_json::json!({
            "ok": true,
            "macros": list,
        })
        .to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "POST" && path.starts_with("/macro/run") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let id = val.get("id").and_then(|v| v.as_str()).unwrap_or("");
        let list = load_macros();
        let Some(entry) = list.into_iter().find(|m| m.id == id) else {
            write_http_response(
                &mut stream,
                "404 Not Found",
                r#"{"ok":false,"error":"macro not found"}"#,
            );
            return;
        };
        let display = std::env::var("DISPLAY").unwrap_or_else(|_| ":0.0".to_string());
        match Command::new("sh")
            .arg("-c")
            .arg(&entry.cmd)
            .env("DISPLAY", &display)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            Ok(_) => {
                println!("[{}] MACRO RUN: {} ({})", timestamp(), entry.label, entry.id);
                let resp = serde_json::json!({"ok": true, "id": entry.id, "label": entry.label}).to_string();
                write_http_response(&mut stream, "200 OK", &resp);
            }
            Err(e) => {
                let resp = serde_json::json!({"ok": false, "error": format!("macro spawn failed: {}", e)}).to_string();
                write_http_response(&mut stream, "500 Internal Server Error", &resp);
            }
        }
        return;
    }

    if method == "GET" && path.starts_with("/events") {
        handle_sse_events(stream, state, path);
        return;
    }

    if method == "POST" && path.starts_with("/events/watch") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        {
            let mut watch = state.watch.lock().unwrap();
            if let Some(v) = val.get("screen").and_then(|x| x.as_bool()) {
                watch.screen = v;
            }
            if let Some(w) = val.get("screen_w").and_then(|x| x.as_u64()) {
                watch.screen_w = (w as u32).clamp(320, 1280);
            }
            if let Some(v) = val.get("terminal").and_then(|x| x.as_bool()) {
                watch.terminal = v;
            }
            if let Some(src) = val.get("term_source").and_then(|x| x.as_str()) {
                if !src.is_empty() {
                    watch.term_source = src.to_string();
                }
            }
        }
        state.events.notify();
        write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#);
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
        state.events.notify();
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

    if method == "GET" && path.starts_with("/screen/h264") {
        handle_screen_h264_stream(stream, state, path);
        return;
    }

    if method == "GET" && path.starts_with("/screen/stream") {
        handle_screen_mjpeg_stream(stream, state, path);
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
        let dx = val.get("dx").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
        let dy = val.get("dy").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
        match control_mouse_ext(&state, action, nx, ny, dx, dy) {
            Ok(()) => {
                state.events.notify();
                write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#);
            }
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
            Ok(()) => {
                state.events.notify();
                write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#);
            }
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
            Ok(()) => {
                state.events.notify();
                write_http_response(&mut stream, "200 OK", r#"{"ok":true}"#);
            }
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
                state.events.notify();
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

    if method == "GET" && path.starts_with("/media") {
        let body = get_media_status_json().to_string();
        write_http_response(&mut stream, "200 OK", &body);
        return;
    }

    if method == "POST" && path.starts_with("/media") {
        let capped = (content_length as usize).min(4096);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let action = val.get("action").and_then(|v| v.as_str()).unwrap_or("status");
        let value = val.get("value").and_then(|v| v.as_f64());
        match handle_media_action(&state, action, value) {
            Ok(resp) => write_http_response(&mut stream, "200 OK", &resp.to_string()),
            Err(e) => {
                let msg = serde_json::json!({"ok": false, "error": e}).to_string();
                write_http_response(&mut stream, "400 Bad Request", &msg);
            }
        }
        return;
    }

    if method == "POST" && path.starts_with("/notify") {
        let capped = (content_length as usize).min(16 * 1024);
        let mut buf = vec![0u8; capped];
        if capped > 0 {
            let _ = reader.read_exact(&mut buf);
        }
        let body_str = String::from_utf8_lossy(&buf);
        let val = serde_json::from_str::<serde_json::Value>(&body_str).unwrap_or_default();
        let app = val.get("app").and_then(|v| v.as_str()).unwrap_or("Phone");
        let title = val.get("title").and_then(|v| v.as_str()).unwrap_or("");
        let text = val.get("text").and_then(|v| v.as_str()).unwrap_or("");

        if title.is_empty() && text.is_empty() {
            write_http_response(&mut stream, "400 Bad Request", r#"{"ok":false,"error":"empty notification"}"#);
            return;
        }

        let otp = extract_otp_code(app, title, text);
        if let Some(ref code) = otp {
            let _ = copy_to_clipboard(code);
            {
                let mut clip = state.clipboard.lock().unwrap();
                clip.text = code.clone();
                clip.seq = clip.seq.saturating_add(1);
                clip.origin = "phone".to_string();
            }
            state.events.notify();
            println!("[{}] OTP COPIED ({}): {}", timestamp(), app, code);
            if !state.config.no_notify {
                send_notification_with_app(
                    "De Librarian OTP",
                    &format!("OTP Copied: {}", code),
                    &format!("{}: {}", app, if title.is_empty() { text } else { title }),
                );
            }
        } else {
            println!("[{}] NOTIFY [{}] {}: {}", timestamp(), app, title, text);
            if !state.config.no_notify {
                send_notification_with_app(app, if title.is_empty() { app } else { title }, text);
            }
        }

        let resp = serde_json::json!({
            "ok": true,
            "otp": otp,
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
                        "service": "de-librarian",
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
                                    "service": "de-librarian",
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
                                            match control_mouse(&state_clone, action, nx, ny) {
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
                                            let save_dir = PathBuf::from(home).join("Downloads").join("DeLibrarian");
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
                                                        &format!("{} ({}) saved to Downloads/DeLibrarian", up.filename, format_bytes(up.bytes)),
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
                    "de-librarian-daemon\n\n\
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
    let mut config = match parse_args() {
        Ok(c) => c,
        Err(e) => {
            eprintln!("error: {}", e);
            std::process::exit(2);
        }
    };

    if config.token.is_none() {
        config.token = load_saved_token();
    }
    let initial_token = config.token.clone();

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
        events: EventBus::new(),
        watch: Mutex::new(WatchState {
            screen: false,
            screen_w: 840,
            terminal: false,
            term_source: "tmux".to_string(),
        }),
        display_geom: Mutex::new((0, 0, Instant::now() - Duration::from_secs(60))),
        media_paused_by_call: Mutex::new(false),
        runtime_token: Mutex::new(initial_token),
        config,
    });

    println!(
        "=== De Librarian Daemon ({}) ===",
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
