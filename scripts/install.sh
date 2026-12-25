#!/usr/bin/env bash
set -euo pipefail

REPO="${DE_LIBRARIAN_REPO:-librarianistxyz/smartAgent}"
VERSION="${DE_LIBRARIAN_VERSION:-latest}"
INSTALL_DIR="${DE_LIBRARIAN_INSTALL_DIR:-$HOME/.local/bin}"
BIN_NAME="de-librarian-daemon"
BIN_PATH="$INSTALL_DIR/$BIN_NAME"
SERVICE_DIR="$HOME/.config/systemd/user"
SERVICE_PATH="$SERVICE_DIR/de-librarian.service"

echo "==> Installing De Librarian PC Daemon"

# 1. Detect OS and CPU architecture
OS="$(uname -s)"
if [[ "$OS" != "Linux" ]]; then
    echo "ERROR: Unsupported OS '$OS'. This daemon installer is for Linux." >&2
    exit 1
fi

ARCH="$(uname -m)"
case "$ARCH" in
    x86_64|amd64)
        ASSET_NAME="de-librarian-daemon-linux-x86_64"
        ;;
    aarch64|arm64)
        ASSET_NAME="de-librarian-daemon-linux-aarch64"
        ;;
    *)
        echo "ERROR: Unsupported architecture '$ARCH'." >&2
        exit 1
        ;;
esac

# 2. Resolve release download base URL
if [[ "$VERSION" == "latest" ]]; then
    BASE_URL="https://github.com/${REPO}/releases/latest/download"
else
    BASE_URL="https://github.com/${REPO}/releases/download/${VERSION}"
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "==> Downloading ${ASSET_NAME} from ${REPO} (${VERSION})..."
curl -fsSL "${BASE_URL}/${ASSET_NAME}" -o "${TMP_DIR}/${ASSET_NAME}"

# 3. Verify SHA256 checksum if SHA256SUMS is available in the release
if curl -fsSL "${BASE_URL}/SHA256SUMS" -o "${TMP_DIR}/SHA256SUMS" 2>/dev/null; then
    echo "==> Verifying SHA256 checksum..."
    if command -v sha256sum >/dev/null 2>&1; then
        EXPECTED="$(grep "  ${ASSET_NAME}$" "${TMP_DIR}/SHA256SUMS" | awk '{print $1}' || true)"
        if [[ -n "$EXPECTED" ]]; then
            ACTUAL="$(sha256sum "${TMP_DIR}/${ASSET_NAME}" | awk '{print $1}')"
            if [[ "$ACTUAL" != "$EXPECTED" ]]; then
                echo "ERROR: Checksum mismatch for ${ASSET_NAME}!" >&2
                echo "  Expected: $EXPECTED" >&2
                echo "  Actual:   $ACTUAL" >&2
                exit 1
            fi
            echo "    Checksum OK."
        else
            echo "    NOTE: ${ASSET_NAME} not listed in SHA256SUMS; skipping verification."
        fi
    else
        echo "    NOTE: sha256sum not found; skipping checksum verification."
    fi
else
    echo "    NOTE: No SHA256SUMS found in release; skipping verification."
fi

# 4. Install binary
mkdir -p "$INSTALL_DIR"
install -m 0755 "${TMP_DIR}/${ASSET_NAME}" "$BIN_PATH"
echo "==> Installed binary to ${BIN_PATH}"

# 5. Disable legacy smart-scanner.service if present
if command -v systemctl >/dev/null 2>&1; then
    if systemctl --user list-unit-files smart-scanner.service >/dev/null 2>&1 \
        && systemctl --user list-unit-files smart-scanner.service | grep -q '^smart-scanner\.service'; then
        echo "==> Stopping legacy smart-scanner.service..."
        systemctl --user disable --now smart-scanner.service || true
    fi
fi

# 6. Write portable systemd user unit
mkdir -p "$SERVICE_DIR"
DISPLAY_VAL="${DISPLAY:-:0.0}"

cat > "$SERVICE_PATH" <<EOF
[Unit]
Description=De Librarian PC Daemon (Wi-Fi + Bluetooth RFCOMM)
After=network-online.target bluetooth.target graphical-session.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=%h/.local/bin/de-librarian-daemon
Restart=on-failure
RestartSec=3
Environment=DISPLAY=${DISPLAY_VAL}
Environment=PATH=%h/.local/bin:/usr/local/bin:/usr/bin:/bin:/snap/bin
Environment=XAUTHORITY=%h/.Xauthority

[Install]
WantedBy=default.target
EOF

# If custom INSTALL_DIR was provided, update ExecStart accordingly
if [[ "$INSTALL_DIR" != "$HOME/.local/bin" ]]; then
    sed -i "s|%h/.local/bin/de-librarian-daemon|${BIN_PATH}|" "$SERVICE_PATH"
fi

echo "==> Wrote systemd unit to ${SERVICE_PATH}"

# 7. Enable & start service
if command -v systemctl >/dev/null 2>&1; then
    systemctl --user daemon-reload
    systemctl --user enable --now de-librarian.service
    echo "==> Enabled and started de-librarian.service"

    if command -v loginctl >/dev/null 2>&1; then
        loginctl enable-linger "$USER" 2>/dev/null || echo "    NOTE: Could not enable linger automatically (run: loginctl enable-linger \$USER)"
    fi
else
    echo "NOTE: systemctl not found. Start the daemon manually with: ${BIN_PATH}"
fi

# 8. Print helpful post-install checks
echo ""
echo "==> Optional runtime tool check:"
MISSING_ANY=0
for tool in notify-send xclip wl-copy xdotool ffmpeg gdbus wpctl pactl tmux; do
    if command -v "$tool" >/dev/null 2>&1; then
        echo "    [ok]      $tool"
    else
        echo "    [missing] $tool (optional)"
        MISSING_ANY=1
    fi
done

if [[ "$MISSING_ANY" -eq 1 ]]; then
    echo ""
    echo "==> To enable all optional desktop features:"
    if command -v apt-get >/dev/null 2>&1; then
        echo "    sudo apt install xclip wl-clipboard xdotool ffmpeg libnotify-bin tmux"
    elif command -v pacman >/dev/null 2>&1; then
        echo "    sudo pacman -S xclip wl-clipboard xdotool ffmpeg libnotify tmux"
    elif command -v dnf >/dev/null 2>&1; then
        echo "    sudo dnf install xclip wl-clipboard xdotool ffmpeg libnotify tmux"
    elif command -v zypper >/dev/null 2>&1; then
        echo "    sudo zypper install xclip wl-clipboard xdotool ffmpeg libnotify-tools tmux"
    elif command -v apk >/dev/null 2>&1; then
        echo "    sudo apk add xclip wl-clipboard xdotool ffmpeg libnotify tmux"
    fi
fi

if command -v ufw >/dev/null 2>&1; then
    echo ""
    echo "==> If UFW firewall is enabled, allow LAN ports with:"
    echo "    sudo ufw allow 8787/tcp"
    echo "    sudo ufw allow 8788/udp"
elif command -v firewall-cmd >/dev/null 2>&1; then
    echo ""
    echo "==> If firewalld is enabled, allow LAN ports with:"
    echo "    sudo firewall-cmd --add-port=8787/tcp --add-port=8788/udp --permanent"
    echo "    sudo firewall-cmd --reload"
fi

echo ""
echo "==> Done! Check status with:"
echo "    systemctl --user status de-librarian.service"
echo "    journalctl --user -u de-librarian.service -f"
