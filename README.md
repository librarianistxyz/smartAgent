# De Librarian

**De Librarian** (`com.delibrarian.app`) is a local-first Android ↔ Linux PC bridge built with a Rust PC daemon, a Rust NDK Android core, and a native Android SDK client.

---

## Features

### 1. Zero-Tap Multi-Transport Auto-Pairing & QR Multi-PC Switcher
- **LAN Auto-Discovery:** UDP broadcast (`8788`, `DE_LIBRARIAN_DISCOVER`) + parallel `/24` TCP `/ping` sweep (`nativeDiscoverPcInSubnet`).
- **QR Code Pairing & Persistent Token Auth:** The daemon auto-generates and persists an auth token at `~/.config/de-librarian/token` (unless `--token` is passed). Scan the `delibrarian://pair?...` QR code from `de-librarian-ui` or `./scripts/pair-qr.sh` in the **Scan** tab (or tap **Pair via QR**) to pair securely and save PCs in the **Multi-PC Switcher**.
- **Tailscale Remote Fallback:** Automatically falls back to your PC's Tailscale IP when away from home Wi-Fi.
- **Bluetooth RFCOMM Fallback:** Optional Linux BlueZ RFCOMM server for scans, remote control, and biometric unlock when Wi-Fi is unavailable.
- **Event-Driven Push (SSE):** Persistent `GET /events` (`text/event-stream`) connection pushes clipboard updates, PC → Phone file transfers, and terminal diffs immediately without polling (with automatic polling fallback over Bluetooth).

### 2. PC Media & Volume Remote + Call Auto-Pause (**Home** Tab)
- **MPRIS Media Controls:** Play/Pause, Previous, Next, `-10s` / `+10s` seek, and live Now Playing title/artist via `gdbus` (`org.mpris.MediaPlayer2.*`).
- **PipeWire Volume & Mute:** Live volume slider and mute toggle (`wpctl`).
- **Auto-Pause on Phone Call:** Automatically pauses playing PC media when a phone call rings or connects (`READ_PHONE_STATE`) and resumes when the call ends.

### 3. Biometric PC Unlock (**Unlock** Tab)
- **Fingerprint Challenge-Response:** Authenticates via Android `BiometricPrompt` / `FingerprintManager` against `/bio/challenge` and `/bio/auth` over Wi-Fi or Bluetooth RFCOMM.

### 4. Wireless QR & Barcode Scanner (**Scan** Tab)
- **Pure-Rust `rxing` Decoder:** Decodes directly on Camera2 `YUV_420_888` Y-plane frames with pinch-to-zoom (`1.0x`–`4.0x`), tap-to-focus, and torch toggle.
- **QR Codes → Auto-Open Browser:** Scanned URLs (`http://`, `https://`, `www.`, or `MEBKM:` payloads) launch in your PC's browser (`xdg-open`, Chromium, Chrome, or Firefox).
- **Barcodes & Text → PC Clipboard:** 1D/2D barcodes (`EAN_13`, `EAN_8`, `UPC_A`, `UPC_E`, `CODE_128`, `CODE_39`, `CODE_93`, `ITF`, `CODABAR`, `DATA_MATRIX`, `PDF_417`, `AZTEC`) copy to your PC clipboard (`wl-copy` / `xclip`) with a desktop notification (`notify-send`).

### 5. Two-Way File Transfer (**Send** Tab & PC CLI)
- **Phone → PC (Shake-to-Throw):** Pick photos, videos, or any files (or share from any Android app via Share Intent) with thumbnail previews, then shake your phone or tap **Throw Now** to stream in 4-way parallel via zero-copy `ParcelFileDescriptor` (`512 KB` buffers, `TCP_NODELAY`) to `~/Downloads/DeLibrarian/`.
- **PC → Phone (`send-to-phone.sh`):** Run `./scripts/send-to-phone.sh <file1> [file2 ...]` on your PC to queue files via `POST /pc-send`; SSE pushes them immediately to `Downloads/DeLibrarian/` on your phone.

### 6. Live PC, Trackpad, Macros, Terminal Mirror, Typing, Clipboard & Notifications (**More** Tab)
- **Live PC Screen + Trackpad Mode (X11 & Wayland):**
  - Persistent 18 FPS MJPEG screen stream (`GET /screen/stream`) with Wake/Unlock (`POST /wake`), 2x Zoom, and Right-Click toggle. Supports both X11 (`ffmpeg` / `scrot` / `import` + `xdotool`) and Wayland (`grim` + `ydotool` / `wtype`).
  - **Touch Mode:** Tap (left-click), double-tap (double-click), long-press (right-click), 1-finger drag, and 2-finger vertical scroll.
  - **Trackpad Mode (`Trackpad` toggle):** Relative cursor movement (`xdotool mousemove_relative` / `ydotool`), tap/double-tap/long-press clicks, 2-finger scroll, 3-finger horizontal swipe (`Alt+Tab` / `Alt+Shift+Tab`), and 3-finger vertical swipe (switch workspace).
- **Custom PC Macros:** Define shell commands in `~/.config/de-librarian/macros.json` and trigger them directly from the Android app (`GET /macros`, `POST /macro/run`).
- **Live Terminal Mirror:** Streams your PC's `tmux` session (`de-librarian`) or `de-librarian.service` logs with quick keys (`Ctrl+C`, `Enter`, `Clear`, `y`, `n`), command input, and automatic shell RC reload (`~/.config/fish/config.fish`, `~/.bashrc`, `~/.bash_aliases`, `~/.zshrc`) so new aliases sync immediately.
- **Live Typing:** Real-time keystroke and special key forwarding (`POST /type`) via `xdotool` (X11) or `wtype` / `ydotool` (Wayland).
- **Auto Clipboard Sync:** Instant two-way PC ↔ Phone clipboard synchronization.
- **Notification & Auto-OTP Sync:** `SmartNotificationListener` forwards phone notifications to Linux `notify-send` (`POST /notify`) and automatically extracts 4–8 digit 2FA/OTP codes directly into your PC clipboard.

### 7. Native GTK3 Desktop Control Panel (`de-librarian-ui`)
- Standalone GTK3 desktop app ([scripts/de-librarian-ui](file:///home/librarianist/Documents/SCRIPTS/de-librarian/scripts/de-librarian-ui)) with **Home**, **Send**, **Pair**, and **Daemon** tabs for viewing the pairing QR code, rotating the auth token, sending files to your phone, and managing the daemon.

---

## Project Structure

- [daemon/src/main.rs](file:///home/librarianist/Documents/SCRIPTS/de-librarian/daemon/src/main.rs) — Rust PC daemon:
  - HTTP server (`0.0.0.0:8787`): `/ping`, `/pair/local`, `/events`, `/events/watch`, `/scan`, `/upload`, `/pc-send`, `/inbox`, `/inbox/file`, `/inbox/ack`, `/clipboard`, `/notify`, `/media`, `/macros`, `/macro/run`, `/screen`, `/screen/stream`, `/screen/h264`, `/mouse`, `/wake`, `/type`, `/terminal`, `/terminal/key`, `/bio/challenge`, `/bio/auth`
  - UDP discovery responder (`0.0.0.0:8788`)
  - Linux BlueZ RFCOMM server (channel `1`)
  - Background clipboard watcher and shell RC auto-reload watcher
- [android/rust-core/src/lib.rs](file:///home/librarianist/Documents/SCRIPTS/de-librarian/android/rust-core/src/lib.rs) — Rust NDK shared library (`libde_librarian_core.so`, `arm64-v8a`) for `rxing` decoding, subnet discovery, and zero-copy `ParcelFileDescriptor` uploads
- [android/src/com/delibrarian/app/MainActivity.java](file:///home/librarianist/Documents/SCRIPTS/de-librarian/android/src/com/delibrarian/app/MainActivity.java) — Native Android UI, Camera2 scanner, SSE/MJPEG clients, Trackpad gestures, Media Remote, and Call Auto-Pause receiver
- [android/src/com/delibrarian/app/SmartNotificationListener.java](file:///home/librarianist/Documents/SCRIPTS/de-librarian/android/src/com/delibrarian/app/SmartNotificationListener.java) — Android `NotificationListenerService` for notification & OTP forwarding
- [systemd/de-librarian.service](file:///home/librarianist/Documents/SCRIPTS/de-librarian/systemd/de-librarian.service) — User systemd service configured to auto-start on boot
- [scripts/](file:///home/librarianist/Documents/SCRIPTS/de-librarian/scripts) — Helper scripts (`build-apk.sh`, `build-deb.sh`, `de-librarian-ui`, `install.sh`, `pair-qr.sh`, `push-adb.sh`, `run-daemon.sh`, `send-to-phone.sh`)

---

## Setup & Installation

### 1. Allow Wi-Fi Ports Through Firewall (Linux `ufw`)
```bash
sudo ufw allow 8787/tcp
sudo ufw allow 8788/udp
```

### 2. Install & Start the PC Daemon

**Quick Install (Recommended — prebuilt Linux binary + auto-start systemd service):**
```bash
curl -fsSL https://raw.githubusercontent.com/librarianistxyz/smartAgent/master/scripts/install.sh | bash
```
This downloads the latest `de-librarian-daemon` binary to `~/.local/bin/`, verifies its SHA256 checksum, writes `~/.config/systemd/user/de-librarian.service`, enables and starts it immediately, and checks optional runtime tools (`notify-send`, `xclip`/`wl-copy`, `xdotool`, `gdbus`, `wpctl`, `tmux`).

**Or Build a `.deb` Package (Debian/Ubuntu — includes daemon, GTK3 UI, `de-librarian-pair`, and systemd auto-start):**
```bash
./scripts/build-deb.sh
sudo apt install ./dist/de-librarian_*_amd64.deb
```
Once installed, launch **De Librarian** from your application menu (`de-librarian-ui`) or run `de-librarian-pair` in a terminal to display the pairing QR code.

**Or Build & Enable from Source (`systemd --user`):**
```bash
(cd daemon && cargo build --release)
mkdir -p ~/.config/systemd/user
cp systemd/de-librarian.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now de-librarian.service
loginctl enable-linger "$USER"
```

Check status or watch live logs anytime:
```bash
systemctl --user status de-librarian.service
journalctl --user -u de-librarian.service -f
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
| `--token <SECRET>` | `~/.config/de-librarian/token` | Override auto-generated `X-Scanner-Token` secret |
| `--no-bt` | `false` | Disable Bluetooth RFCOMM listener |
| `--no-browser` | `false` | Dry-run mode (log URLs without opening browser) |
| `--no-notify` | `false` | Disable desktop notifications |

### 3. Build & Push the Android APK via ADB
Connect your Android phone over USB with **USB Debugging** enabled, then run:
```bash
./scripts/build-apk.sh
./scripts/push-adb.sh
```

### 4. One-Time Phone Permissions
- **Notification & OTP Sync:** Go to **More → Grant Notification Access** and enable **De Librarian Notification Sync**.
- **Call Auto-Pause:** Tap **Auto-Pause PC Media on Call** in **More** (or accept the Phone state permission prompt) to allow `READ_PHONE_STATE`.
