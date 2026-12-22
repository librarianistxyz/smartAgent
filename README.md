# Smart Agent (PC Daemon + Android SDK/NDK/Rust)

**Smart Agent** (`com.smartscanner.app`) turns your Android phone into a wireless QR/barcode scanner and instant file-thrower for your Linux PC.

- **QR Codes → Auto-Open Browser:** Any scanned URL (`http://`, `https://`, `www.`, or multi-line `MEBKM:` QR payloads) automatically launches in your PC's default browser (`xdg-open`, Chromium, Chrome, or Firefox)—even if the browser was closed.
- **Barcodes & Text → PC Clipboard:** 1D/2D barcodes (`EAN_13`, `EAN_8`, `UPC_A`, `UPC_E`, `CODE_128`, `CODE_39`, `CODE_93`, `ITF`, `CODABAR`, `DATA_MATRIX`, `PDF_417`, `AZTEC`) copy directly to your PC clipboard (`wl-copy` / `xclip`) with a desktop notification (`notify-send`).
- **Shake-to-Throw Files:** Pick photos, videos, or any files with thumbnail previews, then shake your phone to stream them to `~/Downloads/SmartScanner/` at full Wi-Fi speed via a zero-copy Rust NDK file-descriptor uploader.
- **Zero-Tap Auto-Pairing:** Automatically discovers your PC on the same Wi-Fi network (UDP broadcast + parallel `/24` TCP `/ping` sweep), with optional **Bluetooth RFCOMM** fallback for scans.

---

## Project Structure

- [daemon/src/main.rs](file:///home/librarianist/Documents/SCRIPTS/smart-scanner/daemon/src/main.rs) — Rust PC daemon:
  - Wi-Fi HTTP server on `0.0.0.0:8787` (`GET /ping`, `POST /scan`, `POST /upload`) with `512 KB` `TCP_NODELAY` streaming
  - UDP discovery responder on `0.0.0.0:8788` (`SMART_SCANNER_DISCOVER`)
  - Linux BlueZ RFCOMM server on channel `1` (with best-effort `sdptool` SPP registration)
  - Duplicate scan cooldown (`--cooldown-ms`) and `X-Idempotency-Key` upload deduplication (5-minute window)
- [android/rust-core/src/lib.rs](file:///home/librarianist/Documents/SCRIPTS/smart-scanner/android/rust-core/src/lib.rs) — Rust NDK shared library (`libsmart_scanner_core.so`, `arm64-v8a`):
  - Pure-Rust QR/barcode decoding via `rxing` directly on Camera2 `YUV_420_888` Y-plane frames
  - UDP/TCP subnet auto-discovery (`nativeDiscoverPcInSubnet`) & Wi-Fi scan client (`nativeSendScanWifi`)
  - Zero-copy `ParcelFileDescriptor` streaming (`nativeSendFileFd`) with `512 KB` buffers and `TCP_NODELAY`
- [android/src/com/smartscanner/app/MainActivity.java](file:///home/librarianist/Documents/SCRIPTS/smart-scanner/android/src/com/smartscanner/app/MainActivity.java) — Light-mode Android SDK UI:
  - **Index** tab: Clean hub (`Smart Agent` / `powered by librarianist`) with top-left brand logo and live PC connection pill
  - **Scan** tab: Camera2 live preview with pinch-to-zoom (`SCALER_CROP_REGION`, `1.0x`–`4.0x`), tap-to-focus (`CONTROL_AF_REGIONS`), and torch toggle
  - **Send** tab: Multi-file picker, thumbnail preview list (images & videos), 4-way parallel upload pool, and `SensorManager` shake-to-throw trigger with atomic queue locking
  - **More** tab: Transport mode (`Auto` / `Wi-Fi` / `Bluetooth`), manual PC IP override, network scan, Bluetooth pairing picker, and zoom reset
- [systemd/smart-scanner.service](file:///home/librarianist/Documents/SCRIPTS/smart-scanner/systemd/smart-scanner.service) — User systemd service configured to auto-start on boot
- [scripts/](file:///home/librarianist/Documents/SCRIPTS/smart-scanner/scripts) — Helper scripts (`build-apk.sh`, `push-adb.sh`, `run-daemon.sh`)

---

## Setup & Installation

### 1. Allow Wi-Fi Ports Through Firewall (Linux `ufw`)
If `ufw` is enabled on your PC, allow the daemon's TCP and UDP ports:
```bash
sudo ufw allow 8787/tcp
sudo ufw allow 8788/udp
```

### 2. Enable & Start the PC Daemon (Survives Reboots)
```bash
mkdir -p ~/.config/systemd/user
cp systemd/smart-scanner.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now smart-scanner.service
loginctl enable-linger "$USER"
```

Check status or watch live scan/upload logs anytime:
```bash
systemctl --user status smart-scanner.service
journalctl --user -u smart-scanner.service -f
```

Or run manually in a terminal:
```bash
./scripts/run-daemon.sh
```

**Daemon CLI Flags:**
| Flag | Default | Description |
| :--- | :--- | :--- |
| `--host <ADDR>` | `0.0.0.0` | Bind address |
| `--port <PORT>` | `8787` | HTTP Wi-Fi port |
| `--discovery-port <PORT>` | `8788` | UDP discovery port |
| `--bt-channel <CH>` | `1` | Bluetooth RFCOMM channel |
| `--cooldown-ms <MS>` | `2500` | Duplicate scan suppression window |
| `--token <SECRET>` | *(none)* | Require `X-Scanner-Token` header |
| `--no-bt` | `false` | Disable Bluetooth RFCOMM listener |
| `--no-browser` | `false` | Dry-run mode (log URLs without opening browser) |
| `--no-notify` | `false` | Disable desktop notifications |

### 3. Build & Push the Android APK via ADB
Connect your Android phone over USB with **USB Debugging** enabled, then run:
```bash
./scripts/build-apk.sh
./scripts/push-adb.sh
```

---

## How to Use Smart Agent

1. **Automatic Pairing (Same Wi-Fi):**
   - Make sure your phone and PC are on the same Wi-Fi network.
   - Open **Smart Agent** — the top status pill automatically finds your PC and turns green (`Auto-paired <hostname> (<ip>:8787)`).
   - *(Optional Bluetooth)* Pair your phone and PC in system Bluetooth settings, then go to **More → Select Paired PC (Bluetooth)**.

2. **Scan QR Codes & Barcodes:**
   - Tap **Scan** in the bottom bar.
   - Point your camera at any QR code or barcode. Pinch to zoom (`1.0x`–`4.0x`) or tap anywhere on the preview to refocus; tap the **⚡** button for torchlight.
   - **Links** open immediately in your PC browser; **barcodes/text** copy to your PC clipboard.

3. **Shake-to-Throw Files, Photos & Videos:**
   - Tap **Send** in the bottom bar and choose **Select Photos, Videos or Files** (single or multiple).
   - Review the thumbnail preview list (tap **✕** on any item to remove it).
   - **Shake your phone** (or tap **Throw Now**). The queue locks and clears immediately to prevent duplicates, and files stream in parallel to `~/Downloads/SmartScanner/` on your PC.
