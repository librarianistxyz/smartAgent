use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use rxing::common::HybridBinarizer;
use rxing::{
    BarcodeFormat, BinaryBitmap, DecodeHints, MultiFormatReader, PlanarYUVLuminanceSource, Reader,
};
use std::collections::HashSet;
use std::fs::File;
use std::io::{Read, Write};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpStream, ToSocketAddrs, UdpSocket};
use std::os::unix::io::FromRawFd;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};
use std::thread;
use std::time::Duration;

const DISCOVER_PORT: u16 = 8788;
const DISCOVER_MAGIC: &[u8] = b"DE_LIBRARIAN_DISCOVER";

/// Copy the Y (luminance) plane from Android's ImageFormat.YUV_420_888 into a
/// tightly packed grayscale buffer and apply clockwise rotation so barcodes
/// oriented vertically in sensor coordinates decode upright.
fn extract_and_rotate_y(
    src: &[u8],
    width: usize,
    height: usize,
    row_stride: usize,
    pixel_stride: usize,
    rotation_deg: i32,
) -> (Vec<u8>, usize, usize) {
    let rot = ((rotation_deg % 360) + 360) % 360;
    let (out_w, out_h) = match rot {
        90 | 270 => (height, width),
        _ => (width, height),
    };
    let mut out = vec![0u8; out_w * out_h];

    for y in 0..height {
        let row_off = y * row_stride;
        for x in 0..width {
            let idx = row_off + x * pixel_stride;
            let lum = if idx < src.len() { src[idx] } else { 0 };
            let (dx, dy) = match rot {
                90 => (height - 1 - y, x),
                180 => (width - 1 - x, height - 1 - y),
                270 => (y, width - 1 - x),
                _ => (x, y),
            };
            out[dy * out_w + dx] = lum;
        }
    }
    (out, out_w, out_h)
}

fn decode_luma(luma: Vec<u8>, width: usize, height: usize) -> Option<(String, String)> {
    if width < 16 || height < 16 || luma.len() < width * height {
        return None;
    }

    let source = PlanarYUVLuminanceSource::new_with_all(
        luma,
        width,
        height,
        0,
        0,
        width,
        height,
        false,
        false,
    )
    .ok()?;

    let binarizer = HybridBinarizer::new(source);
    let mut bitmap = BinaryBitmap::new(binarizer);
    let mut reader = MultiFormatReader::default();

    let mut hints = DecodeHints::default();
    hints.TryHarder = Some(true);

    let mut formats = HashSet::new();
    formats.insert(BarcodeFormat::QR_CODE);
    formats.insert(BarcodeFormat::EAN_13);
    formats.insert(BarcodeFormat::EAN_8);
    formats.insert(BarcodeFormat::UPC_A);
    formats.insert(BarcodeFormat::UPC_E);
    formats.insert(BarcodeFormat::CODE_128);
    formats.insert(BarcodeFormat::CODE_39);
    formats.insert(BarcodeFormat::CODE_93);
    formats.insert(BarcodeFormat::ITF);
    formats.insert(BarcodeFormat::CODABAR);
    formats.insert(BarcodeFormat::DATA_MATRIX);
    formats.insert(BarcodeFormat::PDF_417);
    formats.insert(BarcodeFormat::AZTEC);
    hints.PossibleFormats = Some(formats);

    match reader.decode_with_hints(&mut bitmap, &hints) {
        Ok(res) => {
            let fmt = format!("{:?}", res.getBarcodeFormat());
            let txt = res.getText().to_string();
            Some((fmt, txt))
        }
        Err(_) => None,
    }
}

fn jstring_from_str(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn get_string(env: &mut JNIEnv, js: &JString) -> String {
    env.get_string(js)
        .map(|s| s.into())
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jstring_from_str(&mut env, concat!("de_librarian_core v", env!("CARGO_PKG_VERSION")))
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeScanYuv(
    mut env: JNIEnv,
    _class: JClass,
    y_data: JByteArray,
    width: jint,
    height: jint,
    row_stride: jint,
    pixel_stride: jint,
    rotation_deg: jint,
) -> jstring {
    if width <= 0 || height <= 0 || row_stride <= 0 || pixel_stride <= 0 {
        return std::ptr::null_mut();
    }

    let bytes_signed = match env.convert_byte_array(&y_data) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    let (luma, w, h) = extract_and_rotate_y(
        &bytes_signed,
        width as usize,
        height as usize,
        row_stride as usize,
        pixel_stride as usize,
        rotation_deg,
    );

    if let Some((fmt, txt)) = decode_luma(luma.clone(), w, h) {
        let joined = format!("{}\t{}", fmt, txt);
        return jstring_from_str(&mut env, &joined);
    }

    // If first orientation misses and frame is portrait, try unrotated for horizontal barcodes.
    if rotation_deg % 180 != 0 {
        let (raw_luma, rw, rh) = extract_and_rotate_y(
            &bytes_signed,
            width as usize,
            height as usize,
            row_stride as usize,
            pixel_stride as usize,
            0,
        );
        if let Some((fmt, txt)) = decode_luma(raw_luma, rw, rh) {
            let joined = format!("{}\t{}", fmt, txt);
            return jstring_from_str(&mut env, &joined);
        }
    }

    std::ptr::null_mut()
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeBuildJsonPayload(
    mut env: JNIEnv,
    _class: JClass,
    format: JString,
    payload: JString,
    source: JString,
) -> jstring {
    let fmt = get_string(&mut env, &format);
    let pay = get_string(&mut env, &payload);
    let src = get_string(&mut env, &source);
    let json = serde_json::json!({
        "format": fmt,
        "payload": pay,
        "source": src,
    })
    .to_string();
    jstring_from_str(&mut env, &json)
}

fn probe_tcp_ping(ip: Ipv4Addr, port: u16, timeout_ms: u64) -> Option<String> {
    let addr = SocketAddr::V4(SocketAddrV4::new(ip, port));
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(timeout_ms)).ok()?;
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(1200)));
    let req = format!(
        "GET /ping HTTP/1.1\r\nHost: {}:{}\r\nConnection: close\r\n\r\n",
        ip, port
    );
    stream.write_all(req.as_bytes()).ok()?;
    let _ = stream.flush();
    let mut resp = String::new();
    let _ = stream.read_to_string(&mut resp);
    let (_, body) = resp.split_once("\r\n\r\n")?;
    let val = serde_json::from_str::<serde_json::Value>(body).ok()?;
    if val.get("service").and_then(|v| v.as_str()) == Some("de-librarian") {
        let p = val.get("port").and_then(|v| v.as_u64()).unwrap_or(port as u64);
        let host = val.get("hostname").and_then(|v| v.as_str()).unwrap_or("PC");
        return Some(format!("{}:{}|{}", ip, p, host));
    }
    None
}

fn discover_pc_impl(timeout_ms: jint, local_ip: &str) -> Option<String> {
    let parsed_ip: Option<Ipv4Addr> = local_ip.trim().parse().ok();

    if let Ok(socket) = UdpSocket::bind("0.0.0.0:0") {
        let _ = socket.set_broadcast(true);
        let timeout = Duration::from_millis(timeout_ms.clamp(200, 1200) as u64);
        let _ = socket.set_read_timeout(Some(timeout));

        let _ = socket.send_to(DISCOVER_MAGIC, format!("255.255.255.255:{}", DISCOVER_PORT));
        if let Some(ip) = parsed_ip {
            let [a, b, c, _] = ip.octets();
            let _ = socket.send_to(
                DISCOVER_MAGIC,
                format!("{}.{}.{}.255:{}", a, b, c, DISCOVER_PORT),
            );
            // Also try /22 common LAN broadcast if applicable
            let _ = socket.send_to(
                DISCOVER_MAGIC,
                format!("{}.{}.{}.255:{}", a, b, c | 3, DISCOVER_PORT),
            );
        }

        let mut buf = [0u8; 512];
        if let Ok((n, addr)) = socket.recv_from(&mut buf) {
            let text = String::from_utf8_lossy(&buf[..n]);
            if let Ok(val) = serde_json::from_str::<serde_json::Value>(&text) {
                let port = val.get("port").and_then(|v| v.as_u64()).unwrap_or(8787);
                let host = val
                    .get("hostname")
                    .and_then(|v| v.as_str())
                    .unwrap_or("PC");
                return Some(format!("{}:{}|{}", addr.ip(), port, host));
            }
            return Some(format!("{}:8787|PC", addr.ip()));
        }
    }

    // Fallback: parallel TCP /ping sweep on the phone's /24 Wi-Fi subnet
    // (works even when UDP broadcast is filtered by router or ufw).
    if let Some(ip) = parsed_ip {
        let [a, b, c, self_last] = ip.octets();
        let found: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        let done = Arc::new(AtomicBool::new(false));
        let mut handles = Vec::new();
        let chunks: Vec<Vec<u8>> = (1u8..=254u8)
            .filter(|&last| last != self_last)
            .collect::<Vec<u8>>()
            .chunks(16)
            .map(|ch| ch.to_vec())
            .collect();

        for chunk in chunks {
            let found_c = Arc::clone(&found);
            let done_c = Arc::clone(&done);
            handles.push(thread::spawn(move || {
                for last in chunk {
                    if done_c.load(Ordering::Relaxed) {
                        break;
                    }
                    let cand = Ipv4Addr::new(a, b, c, last);
                    if let Some(res) = probe_tcp_ping(cand, 8787, 450) {
                        *found_c.lock().unwrap() = Some(res);
                        done_c.store(true, Ordering::Relaxed);
                        break;
                    }
                }
            }));
        }
        for h in handles {
            let _ = h.join();
        }
        let result = found.lock().unwrap().take();
        if result.is_some() {
            return result;
        }
    }

    None
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeDiscoverPc(
    mut env: JNIEnv,
    _class: JClass,
    timeout_ms: jint,
) -> jstring {
    match discover_pc_impl(timeout_ms, "") {
        Some(out) => jstring_from_str(&mut env, &out),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeDiscoverPcInSubnet(
    mut env: JNIEnv,
    _class: JClass,
    timeout_ms: jint,
    local_ip: JString,
) -> jstring {
    let ip = get_string(&mut env, &local_ip);
    match discover_pc_impl(timeout_ms, &ip) {
        Some(out) => jstring_from_str(&mut env, &out),
        None => std::ptr::null_mut(),
    }
}

fn http_request(
    host: &str,
    port: u16,
    method: &str,
    path: &str,
    token: Option<&str>,
    body: Option<&str>,
) -> Result<String, String> {
    let addr_str = format!("{}:{}", host, port);
    let addr = addr_str
        .to_socket_addrs()
        .map_err(|e| format!("resolve failed: {}", e))?
        .next()
        .ok_or_else(|| "no socket addr".to_string())?;

    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(3000))
        .map_err(|e| format!("connect failed: {}", e))?;
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(4000)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(4000)));

    let payload = body.unwrap_or("");
    let mut req = format!(
        "{} {} HTTP/1.1\r\nHost: {}\r\nConnection: close\r\n",
        method, path, addr_str
    );
    if let Some(tok) = token {
        if !tok.is_empty() {
            req.push_str(&format!("X-Scanner-Token: {}\r\n", tok));
        }
    }
    if body.is_some() {
        req.push_str(&format!(
            "Content-Type: application/json\r\nContent-Length: {}\r\n",
            payload.len()
        ));
    }
    req.push_str("\r\n");
    if body.is_some() {
        req.push_str(payload);
    }

    stream
        .write_all(req.as_bytes())
        .map_err(|e| format!("write failed: {}", e))?;
    let _ = stream.flush();

    let mut resp = String::new();
    let _ = stream.read_to_string(&mut resp);
    if let Some((_, body_part)) = resp.split_once("\r\n\r\n") {
        Ok(body_part.to_string())
    } else {
        Ok(resp)
    }
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativePingPc(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
) -> jstring {
    let h = get_string(&mut env, &host);
    match http_request(&h, port.max(1) as u16, "GET", "/ping", None, None) {
        Ok(body) => jstring_from_str(&mut env, &body),
        Err(e) => jstring_from_str(&mut env, &format!("ERR:{}", e)),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeSendScanWifi(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
    token: JString,
    format: JString,
    payload: JString,
) -> jstring {
    let h = get_string(&mut env, &host);
    let tok = get_string(&mut env, &token);
    let fmt = get_string(&mut env, &format);
    let pay = get_string(&mut env, &payload);

    let json = serde_json::json!({
        "format": fmt,
        "payload": pay,
        "source": "wifi",
    })
    .to_string();

    let tok_opt = if tok.is_empty() { None } else { Some(tok.as_str()) };
    match http_request(&h, port.max(1) as u16, "POST", "/scan", tok_opt, Some(&json)) {
        Ok(body) => jstring_from_str(&mut env, &body),
        Err(e) => jstring_from_str(&mut env, &format!("ERR:{}", e)),
    }
}

/// Stream a file directly from a detached Android ParcelFileDescriptor over a
/// TCP_NODELAY socket using 512 KB buffers (zero JVM byte-array copies).
#[no_mangle]
pub extern "system" fn Java_com_delibrarian_app_NativeScanner_nativeSendFileFd(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
    token: JString,
    filename: JString,
    idempotency_key: JString,
    fd: jint,
    file_size: jlong,
) -> jstring {
    if fd < 0 {
        return jstring_from_str(&mut env, "ERR:invalid fd");
    }
    let mut file = unsafe { File::from_raw_fd(fd) };

    let h = get_string(&mut env, &host);
    let tok = get_string(&mut env, &token);
    let fname = get_string(&mut env, &filename);
    let idem = get_string(&mut env, &idempotency_key);
    let port_u16 = port.max(1) as u16;

    let actual_size: u64 = if file_size >= 0 {
        file_size as u64
    } else {
        match file.metadata() {
            Ok(m) => m.len(),
            Err(e) => return jstring_from_str(&mut env, &format!("ERR:stat failed: {}", e)),
        }
    };

    let addr_str = format!("{}:{}", h, port_u16);
    let addr = match addr_str
        .to_socket_addrs()
        .ok()
        .and_then(|mut it| it.next())
    {
        Some(a) => a,
        None => return jstring_from_str(&mut env, "ERR:resolve failed"),
    };

    let mut stream = match TcpStream::connect_timeout(&addr, Duration::from_millis(3500)) {
        Ok(s) => s,
        Err(e) => return jstring_from_str(&mut env, &format!("ERR:connect: {}", e)),
    };
    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(60)));
    let _ = stream.set_read_timeout(Some(Duration::from_secs(15)));

    let clean_name = fname.replace(['\r', '\n'], "_");
    let clean_idem = idem.replace(['\r', '\n'], "_");
    let mut header = format!(
        "POST /upload HTTP/1.1\r\nHost: {}\r\nX-File-Name: {}\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n",
        addr_str, clean_name, actual_size
    );
    if !clean_idem.is_empty() {
        header.push_str(&format!("X-Idempotency-Key: {}\r\n", clean_idem));
    }
    if !tok.is_empty() {
        header.push_str(&format!("X-Scanner-Token: {}\r\n", tok));
    }
    header.push_str("\r\n");

    if let Err(e) = stream.write_all(header.as_bytes()) {
        return jstring_from_str(&mut env, &format!("ERR:header write: {}", e));
    }

    let mut buf = vec![0u8; 512 * 1024];
    let mut sent: u64 = 0;
    while sent < actual_size {
        let to_read = ((actual_size - sent) as usize).min(buf.len());
        match file.read(&mut buf[..to_read]) {
            Ok(0) => break,
            Ok(n) => {
                if let Err(e) = stream.write_all(&buf[..n]) {
                    return jstring_from_str(&mut env, &format!("ERR:socket write: {}", e));
                }
                sent += n as u64;
            }
            Err(e) => return jstring_from_str(&mut env, &format!("ERR:file read: {}", e)),
        }
    }
    let _ = stream.flush();

    let mut resp = String::new();
    let _ = stream.read_to_string(&mut resp);
    if resp.starts_with("HTTP/1.1 200") || resp.starts_with("HTTP/1.0 200") {
        jstring_from_str(&mut env, "OK")
    } else {
        jstring_from_str(&mut env, &format!("ERR:server: {}", resp.lines().next().unwrap_or("unknown")))
    }
}
