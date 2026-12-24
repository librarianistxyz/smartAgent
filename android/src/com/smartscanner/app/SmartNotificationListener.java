package com.smartscanner.app;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SmartNotificationListener extends NotificationListenerService {
    private static final String PREFS_NAME = "smart_scanner_prefs";
    private static final String KEY_HOST = "pc_host";
    private static final String KEY_NOTIF_SYNC = "notif_sync_enabled";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile String lastKey = "";
    private volatile long lastSentMs = 0L;

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;

        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_NOTIF_SYNC, true)) return;
        String endpoint = prefs.getString(KEY_HOST, "");
        if (endpoint == null || endpoint.trim().isEmpty()) return;

        Bundle extras = n.extras;
        if (extras == null) return;
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigTextCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);

        String title = titleCs != null ? titleCs.toString().trim() : "";
        String text = bigTextCs != null && bigTextCs.length() > 0
                ? bigTextCs.toString().trim()
                : (textCs != null ? textCs.toString().trim() : "");
        if (title.isEmpty() && text.isEmpty()) return;

        String dedupeKey = pkg + "|" + title + "|" + text;
        long now = System.currentTimeMillis();
        if (dedupeKey.equals(lastKey) && (now - lastSentMs) < 4000L) {
            return;
        }
        lastKey = dedupeKey;
        lastSentMs = now;

        String appName = resolveAppName(pkg);
        String host = extractHost(endpoint);
        int port = extractPort(endpoint);
        if (host.isEmpty()) return;

        executor.execute(() -> postNotification(host, port, appName, title, text, pkg));
    }

    private String resolveAppName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) {
                return label.toString();
            }
        } catch (Exception ignored) {
        }
        return pkg;
    }

    private static String extractHost(String endpoint) {
        String t = endpoint.trim();
        if (t.startsWith("http://")) t = t.substring(7);
        else if (t.startsWith("https://")) t = t.substring(8);
        int slash = t.indexOf('/');
        if (slash >= 0) t = t.substring(0, slash);
        int colon = t.lastIndexOf(':');
        return (colon > 0) ? t.substring(0, colon) : t;
    }

    private static int extractPort(String endpoint) {
        int colon = endpoint.lastIndexOf(':');
        if (colon > 0 && colon < endpoint.length() - 1) {
            try {
                return Integer.parseInt(endpoint.substring(colon + 1).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 8787;
    }

    private static void postNotification(String host, int port, String app, String title, String text, String pkg) {
        HttpURLConnection conn = null;
        try {
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("app", app);
            body.put("title", title);
            body.put("text", text);
            body.put("package", pkg);

            URL url = new URL("http://" + host + ":" + port + "/notify");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(2500);
            conn.setRequestProperty("Content-Type", "application/json");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
                os.flush();
            }
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @Override
    public void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}
