#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="${DE_LIBRARIAN_VERSION:-0.1.0}"
ARCH="$(dpkg --print-architecture)"
PKG_NAME="de-librarian_${VERSION}_${ARCH}"
STAGE_DIR="$ROOT_DIR/dist/$PKG_NAME"
OUT_DEB="$ROOT_DIR/dist/${PKG_NAME}.deb"

BIN_SRC="$ROOT_DIR/daemon/target/release/de-librarian-daemon"
if [[ ! -f "$BIN_SRC" ]]; then
    echo "==> Building release daemon first..."
    (cd "$ROOT_DIR/daemon" && cargo build --release)
fi

rm -rf "$STAGE_DIR"
mkdir -p \
    "$STAGE_DIR/DEBIAN" \
    "$STAGE_DIR/usr/bin" \
    "$STAGE_DIR/usr/lib/systemd/user" \
    "$STAGE_DIR/usr/share/applications" \
    "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps"

# Binaries & helpers
install -m 0755 "$BIN_SRC" "$STAGE_DIR/usr/bin/de-librarian-daemon"
install -m 0755 "$ROOT_DIR/scripts/pair-qr.sh" "$STAGE_DIR/usr/bin/de-librarian-pair"
install -m 0755 "$ROOT_DIR/scripts/de-librarian-ui" "$STAGE_DIR/usr/bin/de-librarian-ui"

# Icon
if [[ -f "$ROOT_DIR/android/res/drawable-nodpi/brand_logo.png" ]]; then
    install -m 0644 "$ROOT_DIR/android/res/drawable-nodpi/brand_logo.png" \
        "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps/de-librarian.png"
fi

# Systemd user unit (auto-start for any user)
cat > "$STAGE_DIR/usr/lib/systemd/user/de-librarian.service" <<'EOF'
[Unit]
Description=De Librarian PC Daemon (Wi-Fi + Bluetooth RFCOMM)
After=network-online.target bluetooth.target graphical-session.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=/usr/bin/de-librarian-daemon
Restart=on-failure
RestartSec=3
Environment=DISPLAY=:0.0
Environment=PATH=/usr/local/bin:/usr/bin:/bin:/snap/bin
Environment=XAUTHORITY=%h/.Xauthority

[Install]
WantedBy=default.target
EOF

# Desktop launcher
cat > "$STAGE_DIR/usr/share/applications/de-librarian.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=De Librarian
Comment=Android ↔ Linux Bridge Control Panel & QR Pairing
Exec=/usr/bin/de-librarian-ui
Icon=de-librarian
Terminal=false
Categories=Utility;Network;
EOF

# DEBIAN/control
cat > "$STAGE_DIR/DEBIAN/control" <<EOF
Package: de-librarian
Version: ${VERSION}
Section: utils
Priority: optional
Architecture: ${ARCH}
Maintainer: De Librarian <noreply@delibrarian.local>
Depends: python3, python3-gi, gir1.2-gtk-3.0
Recommends: xclip, wl-clipboard, xdotool, ffmpeg, libnotify-bin, tmux, qrencode, grim, wtype, ydotool
Description: De Librarian Android-to-Linux bridge daemon and native GTK3 app
 Local-first daemon enabling QR pairing, live PC screen/trackpad, clipboard
 sync, notification/OTP forwarding, file transfers, media control, and macros.
 Includes auto-start systemd user unit, terminal QR pairing helper, and a
 local loopback web dashboard.
EOF

# DEBIAN/postinst
cat > "$STAGE_DIR/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e

if command -v systemctl >/dev/null 2>&1; then
    # Enable globally for all future user sessions
    systemctl --global enable de-librarian.service >/dev/null 2>&1 || true

    # Start immediately for the invoking sudo user if available
    if [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != "root" ]; then
        USER_UID="$(id -u "$SUDO_USER" 2>/dev/null || true)"
        if [ -n "$USER_UID" ] && [ -d "/run/user/$USER_UID" ]; then
            su - "$SUDO_USER" -c "XDG_RUNTIME_DIR=/run/user/$USER_UID systemctl --user daemon-reload && XDG_RUNTIME_DIR=/run/user/$USER_UID systemctl --user enable --now de-librarian.service" >/dev/null 2>&1 || true
        fi
        loginctl enable-linger "$SUDO_USER" >/dev/null 2>&1 || true
    fi
fi

if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database /usr/share/applications >/dev/null 2>&1 || true
fi

echo "==> De Librarian installed!"
echo "    1. Open 'De Librarian' from your app menu (or run: de-librarian-ui)"
echo "       to view the QR code pairing session & control panel."
echo "    2. Or pair from terminal: de-librarian-pair"
echo "    3. If UFW is enabled: sudo ufw allow 8787/tcp && sudo ufw allow 8788/udp"
exit 0
EOF
chmod 0755 "$STAGE_DIR/DEBIAN/postinst"

# Build package
dpkg-deb --build --root-owner-group "$STAGE_DIR" "$OUT_DEB"
echo "==> Built .deb package: $OUT_DEB ($(du -h "$OUT_DEB" | cut -f1))"
