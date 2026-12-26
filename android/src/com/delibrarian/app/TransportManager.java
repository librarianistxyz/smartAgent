package com.delibrarian.app;

public class TransportManager {
    public enum Mode {
        AUTO,
        WIFI,
        BLUETOOTH
    }

    public static class SendResult {
        public final boolean ok;
        public final String via;
        public final String detail;

        public SendResult(boolean ok, String via, String detail) {
            this.ok = ok;
            this.via = via;
            this.detail = detail;
        }
    }

    private final BluetoothClient btClient = new BluetoothClient();
    private volatile Mode mode = Mode.AUTO;
    private volatile String host = "";
    private volatile int port = 8787;
    private volatile String token = "";

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String getToken() {
        return token != null ? token : "";
    }

    public void setToken(String token) {
        this.token = token != null ? token.trim() : "";
    }

    public void setEndpoint(String rawHostPort) {
        if (rawHostPort == null) {
            this.host = "";
            return;
        }
        String trimmed = rawHostPort.trim();
        if (trimmed.startsWith("http://")) {
            trimmed = trimmed.substring(7);
        } else if (trimmed.startsWith("https://")) {
            trimmed = trimmed.substring(8);
        }
        int slash = trimmed.indexOf('/');
        if (slash >= 0) {
            trimmed = trimmed.substring(0, slash);
        }
        int colon = trimmed.lastIndexOf(':');
        if (colon > 0 && colon < trimmed.length() - 1) {
            this.host = trimmed.substring(0, colon);
            try {
                this.port = Integer.parseInt(trimmed.substring(colon + 1));
            } catch (NumberFormatException ignored) {
                this.port = 8787;
            }
        } else {
            this.host = trimmed;
            this.port = 8787;
        }
    }

    public BluetoothClient getBtClient() {
        return btClient;
    }

    public SendResult send(String format, String payload) {
        Mode current = mode;
        if (current == Mode.WIFI || current == Mode.AUTO) {
            if (host != null && !host.isEmpty()) {
                String resp = NativeScanner.nativeSendScanWifi(host, port, token, format, payload);
                if (resp != null && !resp.startsWith("ERR:")) {
                    return new SendResult(true, "Wi-Fi", resp);
                }
                if (current == Mode.WIFI) {
                    return new SendResult(false, "Wi-Fi", resp != null ? resp : "send failed");
                }
            } else if (current == Mode.WIFI) {
                return new SendResult(false, "Wi-Fi", "no PC host configured");
            }
        }

        if (current == Mode.BLUETOOTH || current == Mode.AUTO) {
            if (btClient.isConnected()) {
                String json = NativeScanner.nativeBuildJsonPayload(format, payload, "bluetooth");
                String resp = btClient.sendJsonLine(json);
                if (resp != null && !resp.startsWith("ERR:")) {
                    return new SendResult(true, "Bluetooth", resp);
                }
                return new SendResult(false, "Bluetooth", resp != null ? resp : "bt error");
            }
            if (current == Mode.BLUETOOTH) {
                return new SendResult(false, "Bluetooth", "not connected to paired PC");
            }
        }

        return new SendResult(false, "None", "No PC connected via Wi-Fi or Bluetooth");
    }
}
