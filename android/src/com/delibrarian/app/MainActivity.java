package com.delibrarian.app;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Environment;
import android.provider.MediaStore;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.GestureDetector;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.util.Base64;
import android.util.Size;
import android.view.Gravity;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.InputMethodManager;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class MainActivity extends Activity implements SensorEventListener {
    private static final int REQ_PERMISSIONS = 42;
    private static final int REQ_PICK_FILES = 43;
    private static final String PREFS = "de_librarian_prefs";
    private static final String KEY_HOST = "pc_host";
    private static final String KEY_TAILSCALE_HOST = "tailscale_host";
    private static final String DEFAULT_TAILSCALE_HOST = "100.81.150.86:8787";
    private static final String KEY_BT_MAC = "bt_mac";
    private static final String KEY_CLIP_SYNC = "clip_sync_enabled";
    private static final String KEY_NOTIF_SYNC = "notif_sync_enabled";
    private static final String KEY_CALL_AUTOPAUSE = "call_autopause_enabled";
    private static final String KEY_LOCK_PIN_HASH = "lock_pin_hash";
    private static final String KEY_LOCK_PIN_SALT = "lock_pin_salt";
    private static final String KEY_LOCK_FP_ENABLED = "lock_fp_enabled";
    private static final String KEY_LOCK_SESSION_EXPIRES_MS = "lock_session_expires_ms";
    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_TOKEN = "pc_token";
    private static final String KEY_SAVED_PCS = "saved_pcs_json";
    private static final long SESSION_DURATION_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final String STATUS_NOTIF_CHANNEL_ID = "de_librarian_status";
    private static final int STATUS_NOTIF_ID = 1001;
    private static final int BIO_TCP_PORT = 29422;
    private static final int BIO_UDP_PORT = 29423;
    private static final int BIO_RFCOMM_CH = 22;
    private static final String BIO_PC_MAC = "A4:D1:8C:62:0B:25";
    private static final String BIO_SECRET_HEX = "afec2608476dde798028c9dab7b9064e8c5e1987517623073969f6b1f05ec0c6";
    private static final long SCAN_COOLDOWN_MS = 2200L;
    private static final float SHAKE_THRESHOLD = 13.5f;
    private static final long SHAKE_DEBOUNCE_MS = 1600L;

    private enum Tab {
        HOME, UNLOCK, SCAN, SEND, MORE
    }

    private Tab currentTab = Tab.HOME;
    private View viewHome;
    private View viewUnlock;
    private View viewScan;
    private View viewSend;
    private View viewMore;
    private ImageView navHomeIcon, navUnlockIcon, navScanIcon, navSendIcon, navMoreIcon;
    private TextView navHomeLabel, navUnlockLabel, navScanLabel, navSendLabel, navMoreLabel;
    private TextView bioUnlockStatus;
    private volatile InputStream bioIn;
    private volatile OutputStream bioOut;
    private volatile Runnable bioCloser;
    private volatile String bioNonce;
    private volatile String bioError;
    private volatile String bioTransportLabel;
    private volatile String bioHttpHost;
    private volatile int bioHttpPort = 8787;
    private volatile CountDownLatch bioChallengeLatch;
    private CancellationSignal bioCancelSignal;

    private TextureView previewView;
    private ScannerOverlayView overlayView;
    private View statusDot;
    private TextView statusText;
    private TextView lastFormatText;
    private TextView lastResultText;
    private TextView zoomBadge;
    private TextView engineVersionText;
    private EditText inputHost;
    private EditText inputTailscaleHost;
    private volatile String tailscaleHost = DEFAULT_TAILSCALE_HOST;
    private Button btnModeAuto;
    private Button btnModeWifi;
    private Button btnModeBt;
    private ImageButton btnTorch;
    private View throwPill;
    private TextView throwPillText;
    private TextView throwQueueStatus;
    private LinearLayout uploadPreviewList;
    private Button btnClipSync;
    private TextView clipSyncPreview;
    private Button btnNotifSync;
    private Button btnNotifAccess;
    private Button btnCallAutoPause;
    private TextView mediaTitle;
    private TextView mediaArtist;
    private TextView mediaVolLabel;
    private SeekBar seekMediaVol;
    private Button btnMediaPlay;
    private Button btnMediaMute;
    private volatile boolean notifSyncEnabled = true;
    private volatile boolean callAutoPauseEnabled = true;
    private volatile boolean inPhoneCall = false;
    private volatile boolean updatingSeekVol = false;
    private final ExecutorService mediaExecutor = Executors.newSingleThreadExecutor();
    private BroadcastReceiver phoneStateReceiver;
    private Button btnLiveTyping;
    private View liveTypingPanel;
    private EditText inputLiveTyping;
    private Button btnConnDropdown;
    private View connDropdownBody;
    private Button btnTermMirror;
    private View termMirrorPanel;
    private Button btnTermSrcTmux;
    private Button btnTermSrcDaemon;
    private TextView termSessionLabel;
    private ScrollView termScroll;
    private TextView termOutput;
    private EditText inputTermCmd;
    private Button btnLivePc;
    private View livePcPanel;
    private ScrollView pcVScroll;
    private HorizontalScrollView pcHScroll;
    private FrameLayout pcScreenContainer;
    private ImageView pcScreenView;
    private SurfaceView pcH264Surface;
    private Button btnPcTrackpad;
    private Button btnPcRClick;
    private Button btnPcZoom;
    private EditText inputPcUnlock;
    private View panelMoreSettings;
    private boolean moreSettingsOpen = false;
    private View overlayAppLock;
    private TextView appLockStatus;
    private Button btnAppUnlockFp, btnAppUnlockPin;
    private TextView settingsLockStatus;
    private TextView settingsSessionStatus;
    private Switch switchSettingsFp;
    private Button btnThemeSystem, btnThemeLight, btnThemeDark;
    private LinearLayout savedPcsContainer;
    private LinearLayout macrosContainer;
    private boolean livePcOpen = false;
    private boolean pcTrackpadMode = false;
    private boolean pcRightClickNext = false;
    private boolean pcZoomed = false;
    private float pcTouchDownX = 0f;
    private float pcTouchDownY = 0f;
    private float lastTrackpadX = 0f;
    private float lastTrackpadY = 0f;
    private float accTrackpadDx = 0f;
    private float accTrackpadDy = 0f;
    private float threeFingerStartX = 0f;
    private float threeFingerStartY = 0f;
    private boolean threeFingerFired = false;
    private boolean pcDragging = false;
    private long lastMoveSendMs = 0L;
    private long lastScrollSendMs = 0L;
    private float lastTwoFingerY = 0f;
    private final ExecutorService screenExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService mjpegExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService mouseExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService inboxExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService sseExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean pollingInbox = new AtomicBoolean(false);
    private final AtomicBoolean sseRunning = new AtomicBoolean(false);
    private final AtomicBoolean screenStreamRunning = new AtomicBoolean(false);
    private volatile boolean sseConnected = false;
    private volatile HttpURLConnection sseConn = null;
    private volatile HttpURLConnection screenStreamConn = null;
    private volatile String sseActiveEndpoint = "";
    private boolean connDropdownOpen = false;
    private boolean liveTypingOpen = false;
    private boolean termMirrorOpen = false;
    private String termSource = "tmux";
    private String lastTermOutput = "";
    private String prevLiveText = "";
    private boolean suppressingLiveEdit = false;

    private ClipboardManager clipboardManager;
    private volatile boolean clipSyncEnabled = true;
    private volatile long lastClipSeq = 0L;
    private volatile String lastSyncedClipText = "";
    private final ExecutorService clipExecutor = Executors.newSingleThreadExecutor();
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private android.net.wifi.WifiManager.WifiLock wifiLock;
    private final java.util.concurrent.atomic.AtomicInteger wifiPingFailures = new java.util.concurrent.atomic.AtomicInteger(0);
    private volatile long lastSseActivityMs = 0L;

    private final List<Uri> queuedFiles = new ArrayList<>();
    private final AtomicBoolean throwingFiles = new AtomicBoolean(false);
    private SensorManager sensorManager;
    private Sensor accelSensor;
    private boolean usingRawAccel = false;
    private final float[] gravity = new float[]{0f, 0f, 0f};
    private long lastShakeTime = 0L;

    private final TransportManager transport = new TransportManager();
    private final ExecutorService netExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService uploadPool = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService autoPairScheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean decodingFrame = new AtomicBoolean(false);
    private final AtomicBoolean discovering = new AtomicBoolean(false);
    private volatile boolean wifiReachable = false;

    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private ImageReader imageReader;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private Size previewSize = new Size(1280, 720);
    private int sensorOrientation = 90;
    private boolean torchOn = false;
    private Rect sensorArraySize;
    private float maxZoom = 4.0f;
    private float currentZoom = 1.0f;
    private int maxAfRegions = 0;
    private ScaleGestureDetector scaleDetector;

    private String lastPayload = "";
    private long lastPayloadTime = 0L;
    private SharedPreferences prefs;

    @Override
    protected void attachBaseContext(Context newBase) {
        SharedPreferences p = newBase.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String mode = p.getString(KEY_THEME_MODE, "system");
        if ("dark".equals(mode) || "light".equals(mode)) {
            android.content.res.Configuration cfg =
                    new android.content.res.Configuration(newBase.getResources().getConfiguration());
            int nightBit = "dark".equals(mode)
                    ? android.content.res.Configuration.UI_MODE_NIGHT_YES
                    : android.content.res.Configuration.UI_MODE_NIGHT_NO;
            cfg.uiMode = (cfg.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK) | nightBit;
            super.attachBaseContext(newBase.createConfigurationContext(cfg));
        } else {
            super.attachBaseContext(newBase);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        applyThemeBeforeSetContent();
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        viewHome = findViewById(R.id.view_home);
        viewUnlock = findViewById(R.id.view_unlock);
        viewScan = findViewById(R.id.view_scan);
        viewSend = findViewById(R.id.view_send);
        viewMore = findViewById(R.id.view_more);
        navHomeIcon = findViewById(R.id.nav_home_icon);
        navUnlockIcon = findViewById(R.id.nav_unlock_icon);
        navScanIcon = findViewById(R.id.nav_scan_icon);
        navSendIcon = findViewById(R.id.nav_send_icon);
        navMoreIcon = findViewById(R.id.nav_more_icon);
        navHomeLabel = findViewById(R.id.nav_home_label);
        navUnlockLabel = findViewById(R.id.nav_unlock_label);
        navScanLabel = findViewById(R.id.nav_scan_label);
        navSendLabel = findViewById(R.id.nav_send_label);
        navMoreLabel = findViewById(R.id.nav_more_label);
        bioUnlockStatus = findViewById(R.id.bio_unlock_status);
        View btnBioCircle = findViewById(R.id.btn_bio_unlock_circle);
        Button btnBioUnlock = findViewById(R.id.btn_bio_unlock);

        previewView = findViewById(R.id.camera_preview);
        overlayView = findViewById(R.id.scanner_overlay);
        statusDot = findViewById(R.id.status_dot);
        statusText = findViewById(R.id.status_text);
        lastFormatText = findViewById(R.id.last_format);
        lastResultText = findViewById(R.id.last_result);
        zoomBadge = findViewById(R.id.zoom_badge);
        engineVersionText = findViewById(R.id.engine_version);
        inputHost = findViewById(R.id.input_host);
        inputTailscaleHost = findViewById(R.id.input_tailscale_host);
        btnModeAuto = findViewById(R.id.btn_mode_auto);
        btnModeWifi = findViewById(R.id.btn_mode_wifi);
        btnModeBt = findViewById(R.id.btn_mode_bt);
        btnTorch = findViewById(R.id.btn_torch);
        throwPill = findViewById(R.id.throw_pill);
        throwPillText = findViewById(R.id.throw_pill_text);
        throwQueueStatus = findViewById(R.id.throw_queue_status);
        uploadPreviewList = findViewById(R.id.upload_preview_list);
        View statusPill = findViewById(R.id.status_pill);
        View navHome = findViewById(R.id.nav_home);
        View navUnlock = findViewById(R.id.nav_unlock);
        View navScan = findViewById(R.id.nav_scan);
        View navSend = findViewById(R.id.nav_send);
        View navMore = findViewById(R.id.nav_more);
        Button btnDiscover = findViewById(R.id.btn_discover);
        Button btnBtPick = findViewById(R.id.btn_bt_pick);
        Button btnResetZoom = findViewById(R.id.btn_reset_zoom);
        btnClipSync = findViewById(R.id.btn_clip_sync);
        clipSyncPreview = findViewById(R.id.clip_sync_preview);
        btnNotifSync = findViewById(R.id.btn_notif_sync);
        btnNotifAccess = findViewById(R.id.btn_notif_access);
        btnCallAutoPause = findViewById(R.id.btn_call_autopause);
        mediaTitle = findViewById(R.id.media_title);
        mediaArtist = findViewById(R.id.media_artist);
        mediaVolLabel = findViewById(R.id.media_vol_label);
        seekMediaVol = findViewById(R.id.seek_media_vol);
        btnMediaPlay = findViewById(R.id.btn_media_play);
        btnMediaMute = findViewById(R.id.btn_media_mute);
        Button btnMediaPrev = findViewById(R.id.btn_media_prev);
        Button btnMediaNext = findViewById(R.id.btn_media_next);
        Button btnMediaSeekBack = findViewById(R.id.btn_media_seek_back);
        Button btnMediaSeekFwd = findViewById(R.id.btn_media_seek_fwd);
        btnLiveTyping = findViewById(R.id.btn_live_typing);
        liveTypingPanel = findViewById(R.id.live_typing_panel);
        inputLiveTyping = findViewById(R.id.input_live_typing);
        btnLivePc = findViewById(R.id.btn_live_pc);
        livePcPanel = findViewById(R.id.live_pc_panel);
        pcVScroll = findViewById(R.id.pc_v_scroll);
        pcHScroll = findViewById(R.id.pc_h_scroll);
        pcScreenContainer = findViewById(R.id.pc_screen_container);
        pcScreenView = findViewById(R.id.pc_screen_view);
        pcH264Surface = findViewById(R.id.pc_h264_surface);
        btnPcTrackpad = findViewById(R.id.btn_pc_trackpad);
        btnPcRClick = findViewById(R.id.btn_pc_rclick);
        btnPcZoom = findViewById(R.id.btn_pc_zoom);
        inputPcUnlock = findViewById(R.id.input_pc_unlock);
        Button btnPcWake = findViewById(R.id.btn_pc_wake);
        Button btnPcScrollUp = findViewById(R.id.btn_pc_scroll_up);
        Button btnPcScrollDown = findViewById(R.id.btn_pc_scroll_down);
        Button btnPcUnlock = findViewById(R.id.btn_pc_unlock);
        btnConnDropdown = findViewById(R.id.btn_conn_dropdown);
        connDropdownBody = findViewById(R.id.conn_dropdown_body);
        btnTermMirror = findViewById(R.id.btn_term_mirror);
        termMirrorPanel = findViewById(R.id.term_mirror_panel);
        btnTermSrcTmux = findViewById(R.id.btn_term_src_tmux);
        btnTermSrcDaemon = findViewById(R.id.btn_term_src_daemon);
        termSessionLabel = findViewById(R.id.term_session_label);
        termScroll = findViewById(R.id.term_scroll);
        termOutput = findViewById(R.id.term_output);
        inputTermCmd = findViewById(R.id.input_term_cmd);
        Button btnTermCtrlC = findViewById(R.id.btn_term_ctrlc);
        Button btnTermEnter = findViewById(R.id.btn_term_enter);
        Button btnTermY = findViewById(R.id.btn_term_y);
        Button btnTermN = findViewById(R.id.btn_term_n);
        Button btnTermRun = findViewById(R.id.btn_term_run);
        Button btnKeyBksp = findViewById(R.id.btn_key_bksp);
        Button btnKeyTab = findViewById(R.id.btn_key_tab);
        Button btnKeyEnter = findViewById(R.id.btn_key_enter);
        View btnPickFiles = findViewById(R.id.btn_pick_files);
        Button btnThrowNow = findViewById(R.id.btn_throw_now);
        Button btnClearFiles = findViewById(R.id.btn_clear_files);
        Button btnThrowClearPill = findViewById(R.id.btn_throw_clear_pill);

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
            if (accelSensor == null) {
                accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                usingRawAccel = true;
            }
        }

        String savedHost = prefs.getString(KEY_HOST, "");
        if (!savedHost.isEmpty()) {
            inputHost.setText(savedHost);
            transport.setEndpoint(savedHost);
        }

        tailscaleHost = prefs.getString(KEY_TAILSCALE_HOST, DEFAULT_TAILSCALE_HOST);
        inputTailscaleHost.setText(tailscaleHost);
        inputTailscaleHost.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String val = s.toString().trim();
                tailscaleHost = val;
                prefs.edit().putString(KEY_TAILSCALE_HOST, val).apply();
            }
        });

        inputHost.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String val = s.toString().trim();
                transport.setEndpoint(val);
                prefs.edit().putString(KEY_HOST, val).apply();
            }
        });

        btnModeAuto.setOnClickListener(v -> setMode(TransportManager.Mode.AUTO));
        btnModeWifi.setOnClickListener(v -> setMode(TransportManager.Mode.WIFI));
        btnModeBt.setOnClickListener(v -> setMode(TransportManager.Mode.BLUETOOTH));
        btnTorch.setOnClickListener(v -> toggleTorch());
        statusPill.setOnClickListener(v -> selectTab(Tab.MORE));
        navHome.setOnClickListener(v -> selectTab(Tab.HOME));
        navUnlock.setOnClickListener(v -> selectTab(Tab.UNLOCK));
        navScan.setOnClickListener(v -> selectTab(Tab.SCAN));
        navSend.setOnClickListener(v -> selectTab(Tab.SEND));
        navMore.setOnClickListener(v -> selectTab(Tab.MORE));
        btnBioCircle.setOnClickListener(v -> startBioUnlockFlow());
        btnBioUnlock.setOnClickListener(v -> startBioUnlockFlow());
        btnDiscover.setOnClickListener(v -> {
            wifiReachable = false;
            discoverPcAsync();
        });
        btnBtPick.setOnClickListener(v -> showBluetoothPicker());
        btnResetZoom.setOnClickListener(v -> {
            currentZoom = 1.0f;
            applyZoomAndFocus(true);
            updateZoomBadge();
        });
        btnClipSync.setOnClickListener(v -> {
            clipSyncEnabled = !clipSyncEnabled;
            prefs.edit().putBoolean(KEY_CLIP_SYNC, clipSyncEnabled).apply();
            updateClipSyncButton();
        });
        btnLiveTyping.setOnClickListener(v -> toggleLiveTyping());
        btnLivePc.setOnClickListener(v -> toggleLivePc());
        btnPcWake.setOnClickListener(v -> sendPcWake(null));
        btnPcRClick.setOnClickListener(v -> {
            pcRightClickNext = !pcRightClickNext;
            btnPcRClick.setBackgroundResource(pcRightClickNext ? R.drawable.btn_primary : R.drawable.btn_secondary);
            btnPcRClick.setTextColor(pcRightClickNext ? 0xFFFFFFFF : getColor(R.color.text_primary));
        });
        btnPcScrollUp.setOnClickListener(v -> sendPcMouse("scroll_up", 0.5f, 0.5f));
        btnPcScrollDown.setOnClickListener(v -> sendPcMouse("scroll_down", 0.5f, 0.5f));
        btnPcTrackpad.setOnClickListener(v -> {
            pcTrackpadMode = !pcTrackpadMode;
            btnPcTrackpad.setBackgroundResource(pcTrackpadMode ? R.drawable.btn_primary : R.drawable.btn_secondary);
            btnPcTrackpad.setTextColor(pcTrackpadMode ? 0xFFFFFFFF : getColor(R.color.text_primary));
            btnPcTrackpad.setText(pcTrackpadMode ? "Trackpad ✓" : "Trackpad");
            vibrateShort();
        });
        btnPcZoom.setOnClickListener(v -> togglePcZoom());
        btnPcUnlock.setOnClickListener(v -> {
            String pw = inputPcUnlock.getText().toString();
            inputPcUnlock.setText("");
            sendPcWake(pw);
        });
        initSettingsDropdown();
        transport.setToken(prefs.getString(KEY_TOKEN, ""));
        initMultiPcAndMacros();
        pcVScroll.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            if ((event.getAction() & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_UP) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        final GestureDetector pcGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (pcScreenContainer.getWidth() > 0 && pcScreenContainer.getHeight() > 0) {
                    float nx = Math.max(0f, Math.min(1f, e.getX() / pcScreenContainer.getWidth()));
                    float ny = Math.max(0f, Math.min(1f, e.getY() / pcScreenContainer.getHeight()));
                    String act = pcTrackpadMode
                            ? (pcRightClickNext ? "rclick_cur" : "click_cur")
                            : (pcRightClickNext ? "rclick" : "click");
                    if (pcRightClickNext) {
                        pcRightClickNext = false;
                        btnPcRClick.setBackgroundResource(R.drawable.btn_secondary);
                        btnPcRClick.setTextColor(getColor(R.color.text_primary));
                    }
                    vibrateShort();
                    sendPcMouse(act, nx, ny);
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (pcScreenContainer.getWidth() > 0 && pcScreenContainer.getHeight() > 0) {
                    float nx = Math.max(0f, Math.min(1f, e.getX() / pcScreenContainer.getWidth()));
                    float ny = Math.max(0f, Math.min(1f, e.getY() / pcScreenContainer.getHeight()));
                    vibrateShort();
                    sendPcMouse(pcTrackpadMode ? "dclick_cur" : "dclick", nx, ny);
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (!pcDragging && pcScreenContainer.getWidth() > 0 && pcScreenContainer.getHeight() > 0) {
                    float nx = Math.max(0f, Math.min(1f, e.getX() / pcScreenContainer.getWidth()));
                    float ny = Math.max(0f, Math.min(1f, e.getY() / pcScreenContainer.getHeight()));
                    vibrateShort();
                    sendPcMouse(pcTrackpadMode ? "rclick_cur" : "rclick", nx, ny);
                }
            }
        });
        pcScreenContainer.setOnTouchListener((v, event) -> {
            pcGestureDetector.onTouchEvent(event);
            int action = event.getAction() & MotionEvent.ACTION_MASK;
            if (action == MotionEvent.ACTION_DOWN) {
                for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
                    p.requestDisallowInterceptTouchEvent(true);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
                    p.requestDisallowInterceptTouchEvent(false);
                }
            }
            int pointers = event.getPointerCount();
            if (pointers >= 3) {
                if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    threeFingerStartX = (event.getX(0) + event.getX(1) + event.getX(2)) / 3f;
                    threeFingerStartY = (event.getY(0) + event.getY(1) + event.getY(2)) / 3f;
                    threeFingerFired = false;
                } else if (action == MotionEvent.ACTION_MOVE && !threeFingerFired) {
                    float curX = (event.getX(0) + event.getX(1) + event.getX(2)) / 3f;
                    float curY = (event.getY(0) + event.getY(1) + event.getY(2)) / 3f;
                    float dx = curX - threeFingerStartX;
                    float dy = curY - threeFingerStartY;
                    if (Math.abs(dx) > 90f || Math.abs(dy) > 90f) {
                        threeFingerFired = true;
                        vibrateShort();
                        if (Math.abs(dx) > Math.abs(dy)) {
                            sendPcMouse(dx > 0 ? "alt_tab" : "alt_shift_tab", 0.5f, 0.5f);
                        } else {
                            sendPcMouse(dy < 0 ? "ws_next" : "ws_prev", 0.5f, 0.5f);
                        }
                    }
                }
                return true;
            }
            if (pointers == 2) {
                if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    lastTwoFingerY = (event.getY(0) + event.getY(1)) * 0.5f;
                    if (pcDragging) {
                        pcDragging = false;
                        sendPcMouse("up", Math.max(0f, Math.min(1f, event.getX() / Math.max(1, v.getWidth()))),
                                Math.max(0f, Math.min(1f, event.getY() / Math.max(1, v.getHeight()))));
                    }
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float curY = (event.getY(0) + event.getY(1)) * 0.5f;
                    float dy = curY - lastTwoFingerY;
                    long now = System.currentTimeMillis();
                    if (Math.abs(dy) >= 24f && (now - lastScrollSendMs) >= 70L) {
                        lastTwoFingerY = curY;
                        lastScrollSendMs = now;
                        float nx = Math.max(0f, Math.min(1f, event.getX(0) / Math.max(1, v.getWidth())));
                        float ny = Math.max(0f, Math.min(1f, event.getY(0) / Math.max(1, v.getHeight())));
                        String act = pcTrackpadMode
                                ? (dy > 0 ? "scroll_up_cur" : "scroll_down_cur")
                                : (dy > 0 ? "scroll_up" : "scroll_down");
                        sendPcMouse(act, nx, ny);
                    }
                }
                return true;
            }
            if (pcTrackpadMode) {
                if (action == MotionEvent.ACTION_DOWN) {
                    lastTrackpadX = event.getX();
                    lastTrackpadY = event.getY();
                    accTrackpadDx = 0f;
                    accTrackpadDy = 0f;
                    pcDragging = false;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float dx = (event.getX() - lastTrackpadX) * 1.65f;
                    float dy = (event.getY() - lastTrackpadY) * 1.65f;
                    lastTrackpadX = event.getX();
                    lastTrackpadY = event.getY();
                    accTrackpadDx += dx;
                    accTrackpadDy += dy;
                    long now = System.currentTimeMillis();
                    if ((Math.abs(accTrackpadDx) >= 2f || Math.abs(accTrackpadDy) >= 2f) && (now - lastMoveSendMs) >= 25L) {
                        int sendDx = Math.round(accTrackpadDx);
                        int sendDy = Math.round(accTrackpadDy);
                        accTrackpadDx -= sendDx;
                        accTrackpadDy -= sendDy;
                        lastMoveSendMs = now;
                        if (sendDx != 0 || sendDy != 0) {
                            sendPcMouseDelta(sendDx, sendDy);
                        }
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                pcTouchDownX = event.getX();
                pcTouchDownY = event.getY();
                lastTwoFingerY = event.getY();
                pcDragging = false;
            } else if (action == MotionEvent.ACTION_MOVE && v.getWidth() > 0 && v.getHeight() > 0) {
                float dyFromLast = event.getY() - lastTwoFingerY;
                float nx = Math.max(0f, Math.min(1f, event.getX() / v.getWidth()));
                float ny = Math.max(0f, Math.min(1f, event.getY() / v.getHeight()));
                long now = System.currentTimeMillis();
                // 1-finger vertical swipe scrolls the PC workspace (just like scrolling in Live
                // Terminal)
                if (Math.abs(dyFromLast) >= 24f && (now - lastScrollSendMs) >= 65L) {
                    lastTwoFingerY = event.getY();
                    lastScrollSendMs = now;
                    pcDragging = false;
                    sendPcMouse(dyFromLast > 0 ? "scroll_up" : "scroll_down", nx, ny);
                }
            } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && pcDragging) {
                pcDragging = false;
                if (v.getWidth() > 0 && v.getHeight() > 0) {
                    float nx = Math.max(0f, Math.min(1f, event.getX() / v.getWidth()));
                    float ny = Math.max(0f, Math.min(1f, event.getY() / v.getHeight()));
                    sendPcMouse("up", nx, ny);
                }
            }
            return true;
        });
        btnTermMirror.setOnClickListener(v -> toggleTermMirror());
        termScroll.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            if ((event.getAction() & MotionEvent.ACTION_MASK) == MotionEvent.ACTION_UP) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        btnTermSrcTmux.setOnClickListener(v -> setTermSource("tmux"));
        btnTermSrcDaemon.setOnClickListener(v -> setTermSource("daemon"));
        btnTermCtrlC.setOnClickListener(v -> sendTerminalKey("C-c", null));
        btnTermEnter.setOnClickListener(v -> sendTerminalKey("Enter", null));
        btnTermY.setOnClickListener(v -> sendTerminalKey("y", null));
        btnTermN.setOnClickListener(v -> sendTerminalKey("n", null));
        btnTermRun.setOnClickListener(v -> {
            String cmd = inputTermCmd.getText().toString();
            if (!cmd.trim().isEmpty()) {
                sendTerminalKey("Enter", cmd);
                inputTermCmd.setText("");
            }
        });
        btnConnDropdown.setOnClickListener(v -> {
            connDropdownOpen = !connDropdownOpen;
            connDropdownBody.setVisibility(connDropdownOpen ? View.VISIBLE : View.GONE);
            btnConnDropdown.setText(connDropdownOpen ? "Connection & Pairing  ▴" : "Connection & Pairing  ▾");
        });
        btnKeyBksp.setOnClickListener(v -> sendPcKey("BackSpace"));
        btnKeyTab.setOnClickListener(v -> sendPcKey("Tab"));
        btnKeyEnter.setOnClickListener(v -> {
            sendPcKey("Return");
            suppressingLiveEdit = true;
            prevLiveText = "";
            inputLiveTyping.setText("");
            suppressingLiveEdit = false;
        });
        inputLiveTyping.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (suppressingLiveEdit) return;
                String curr = s.toString();
                if (curr.equals(prevLiveText)) return;
                // Compute common prefix to handle incremental typing + backspaces cleanly
                int common = 0;
                int minLen = Math.min(prevLiveText.length(), curr.length());
                while (common < minLen && prevLiveText.charAt(common) == curr.charAt(common)) {
                    common++;
                }
                int backspaces = prevLiveText.length() - common;
                String added = curr.substring(common);
                prevLiveText = curr;
                for (int i = 0; i < backspaces; i++) {
                    sendPcKey("BackSpace");
                }
                if (!added.isEmpty()) {
                    sendPcText(added);
                }
            }
        });
        btnPickFiles.setOnClickListener(v -> openFilePicker());
        btnThrowNow.setOnClickListener(v -> throwQueuedFiles());
        btnClearFiles.setOnClickListener(v -> clearQueuedFiles());
        btnThrowClearPill.setOnClickListener(v -> clearQueuedFiles());
        throwPill.setOnClickListener(v -> throwQueuedFiles());

        clipSyncEnabled = prefs.getBoolean(KEY_CLIP_SYNC, true);
        updateClipSyncButton();
        notifSyncEnabled = prefs.getBoolean(KEY_NOTIF_SYNC, true);
        callAutoPauseEnabled = prefs.getBoolean(KEY_CALL_AUTOPAUSE, true);
        updateNotifSyncButtons();
        btnNotifSync.setOnClickListener(v -> {
            notifSyncEnabled = !notifSyncEnabled;
            prefs.edit().putBoolean(KEY_NOTIF_SYNC, notifSyncEnabled).apply();
            updateNotifSyncButtons();
        });
        btnNotifAccess.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "Open Settings → Notification Access → De Librarian", Toast.LENGTH_LONG).show();
            }
        });
        btnCallAutoPause.setOnClickListener(v -> {
            callAutoPauseEnabled = !callAutoPauseEnabled;
            prefs.edit().putBoolean(KEY_CALL_AUTOPAUSE, callAutoPauseEnabled).apply();
            if (callAutoPauseEnabled && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, 202);
            }
            updateNotifSyncButtons();
        });
        btnMediaPlay.setOnClickListener(v -> sendMediaAction("play_pause", null));
        btnMediaPrev.setOnClickListener(v -> sendMediaAction("prev", null));
        btnMediaNext.setOnClickListener(v -> sendMediaAction("next", null));
        btnMediaSeekBack.setOnClickListener(v -> sendMediaAction("seek_back", null));
        btnMediaSeekFwd.setOnClickListener(v -> sendMediaAction("seek_fwd", null));
        btnMediaMute.setOnClickListener(v -> sendMediaAction("mute", null));
        seekMediaVol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && !updatingSeekVol) {
                    mediaVolLabel.setText(progress + "%");
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                sendMediaAction("vol_set", (double) seekBar.getProgress());
            }
        });
        registerPhoneCallReceiver();
        clipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboardManager != null) {
            clipboardManager.addPrimaryClipChangedListener(phoneClipListener);
        }

        String ver = NativeScanner.nativeVersion();
        engineVersionText.setText("Engine: " + ver);

        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float nextZoom = Math.max(1.0f, Math.min(maxZoom, currentZoom * detector.getScaleFactor()));
                if (Math.abs(nextZoom - currentZoom) >= 0.02f) {
                    currentZoom = nextZoom;
                    applyZoomAndFocus(false);
                    updateZoomBadge();
                }
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector detector) {
                applyZoomAndFocus(true);
            }
        });

        previewView.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP && !scaleDetector.isInProgress()) {
                triggerTapFocus(event.getX(), event.getY());
            }
            return true;
        });

        previewView.setSurfaceTextureListener(surfaceListener);
        requestNeededPermissions();
        registerNetworkWatcher();
        discoverPcAsync();
        autoReconnectBt();
        autoPairScheduler.scheduleWithFixedDelay(() -> {
            if (!isFinishing() && !isDestroyed()) {
                if (!wifiReachable) {
                    discoverPcAsync();
                } else {
                    String h = transport.getHost();
                    if (h == null || h.isEmpty()) {
                        wifiPingFailures.set(0);
                        wifiReachable = false;
                        stopSseStream();
                        stopScreenStream();
                        discoverPcAsync();
                    } else if (sseConnected && (System.currentTimeMillis() - lastSseActivityMs) < 20_000L) {
                        // Healthy SSE stream (events or keepalive within 20s) — don't tear down Wi-Fi on a redundant ping
                        wifiPingFailures.set(0);
                    } else {
                        String ping = NativeScanner.nativePingPc(h, transport.getPort());
                        if (ping != null && !ping.startsWith("ERR:") && ping.contains("de-librarian")) {
                            wifiPingFailures.set(0);
                        } else if (wifiPingFailures.incrementAndGet() >= 3) {
                            // Require 3 consecutive failed pings before dropping Wi-Fi/SSE
                            wifiPingFailures.set(0);
                            wifiReachable = false;
                            stopSseStream();
                            stopScreenStream();
                            discoverPcAsync();
                        }
                    }
                }
            }
        }, 5, 5, TimeUnit.SECONDS);

        autoPairScheduler.scheduleWithFixedDelay(() -> {
            if (!sseConnected && (wifiReachable || transport.getBtClient().isConnected()) && clipSyncEnabled && !isFinishing() && !isDestroyed()) {
                pollPcClipboard();
            }
        }, 1200, 1200, TimeUnit.MILLISECONDS);

        autoPairScheduler.scheduleWithFixedDelay(() -> {
            if (!sseConnected && (wifiReachable || transport.getBtClient().isConnected()) && termMirrorOpen && currentTab == Tab.MORE && !isFinishing() && !isDestroyed()) {
                pollTerminalMirror();
            }
        }, 650, 650, TimeUnit.MILLISECONDS);

        autoPairScheduler.scheduleWithFixedDelay(() -> {
            if (!sseConnected && (wifiReachable || transport.getBtClient().isConnected()) && livePcOpen && currentTab == Tab.MORE && !isFinishing() && !isDestroyed()) {
                pollPcScreen();
            }
        }, 450, 450, TimeUnit.MILLISECONDS);

        autoPairScheduler.scheduleWithFixedDelay(() -> {
            if (!sseConnected && wifiReachable && !isFinishing() && !isDestroyed()) {
                pollPcInbox();
            }
        }, 2000, 2000, TimeUnit.MILLISECONDS);

        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (streamUri != null) {
                synchronized (queuedFiles) {
                    if (!queuedFiles.contains(streamUri)) {
                        queuedFiles.add(streamUri);
                    }
                }
                selectTab(Tab.SEND);
                updateThrowUi();
                throwQueuedFiles();
                return;
            }
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText != null && !sharedText.trim().isEmpty()) {
                final String payload = sharedText.trim();
                netExecutor.execute(() -> {
                    TransportManager.SendResult res = transport.send("SHARE", payload);
                    runOnUiThread(() -> {
                        if (res.ok) {
                            Toast.makeText(this, "Sent link/text to PC ✓", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "PC not connected: " + res.detail, Toast.LENGTH_LONG).show();
                        }
                    });
                });
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                synchronized (queuedFiles) {
                    for (Uri u : uris) {
                        if (u != null && !queuedFiles.contains(u)) {
                            queuedFiles.add(u);
                        }
                    }
                }
                selectTab(Tab.SEND);
                updateThrowUi();
                throwQueuedFiles();
            }
        }
    }

    private void pollPcInbox() {
        if (!pollingInbox.compareAndSet(false, true)) return;
        String host = transport.getHost();
        if (host == null || host.isEmpty()) {
            pollingInbox.set(false);
            return;
        }
        int port = transport.getPort();
        inboxExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + host + ":" + port + "/inbox");
                conn = (HttpURLConnection) url.openConnection();
                attachTokenHeader(conn);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2500);
                if (conn.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
                org.json.JSONArray items = obj.optJSONArray("items");
                if (items == null || items.length() == 0) return;

                for (int i = 0; i < items.length(); i++) {
                    org.json.JSONObject it = items.getJSONObject(i);
                    long id = it.getLong("id");
                    String fname = it.optString("filename", "file_" + id);
                    if (downloadInboxFile(host, port, id, fname)) {
                        ackInboxFile(host, port, id);
                        vibrateShort();
                        runOnUiThread(() -> {
                            statusDot.setBackgroundResource(R.drawable.status_dot_green);
                            statusText.setText("Received from PC: " + fname);
                            Toast.makeText(this, "Saved to Downloads/DeLibrarian: " + fname, Toast.LENGTH_SHORT).show();
                        });
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
                pollingInbox.set(false);
            }
        });
    }

    private boolean downloadInboxFile(String host, int port, long id, String filename) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + port + "/inbox/file?id=" + id);
            conn = (HttpURLConnection) url.openConnection();
            attachTokenHeader(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(60000);
            if (conn.getResponseCode() != 200) return false;

            try (InputStream is = new BufferedInputStream(conn.getInputStream())) {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DeLibrarian");
                    cv.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri outUri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (outUri == null) return false;
                    try (OutputStream os = getContentResolver().openOutputStream(outUri)) {
                        if (os == null) return false;
                        byte[] buf = new byte[256 * 1024];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            os.write(buf, 0, n);
                        }
                        os.flush();
                    }
                    cv.clear();
                    cv.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(outUri, cv, null, null);
                    return true;
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DeLibrarian");
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(dir, filename);
                    try (OutputStream os = new FileOutputStream(outFile)) {
                        byte[] buf = new byte[256 * 1024];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            os.write(buf, 0, n);
                        }
                        os.flush();
                    }
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void ackInboxFile(String host, int port, long id) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + port + "/inbox/ack?id=" + id);
            conn = (HttpURLConnection) url.openConnection();
            attachTokenHeader(conn);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(2000);
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            List<String> needed = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.CAMERA);
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.POST_NOTIFICATIONS");
            }
            if (!needed.isEmpty()) {
                requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
            }
        } else if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.CAMERA,
                        Manifest.permission.BLUETOOTH_CONNECT
                }, REQ_PERMISSIONS);
            }
        } else {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERMISSIONS);
            }
        }
        ensureStatusNotifChannel();
        updateStatusBarNotification("De Librarian", "Starting bridge...");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMISSIONS) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                if (currentTab == Tab.SCAN && previewView.isAvailable()) {
                    openCamera();
                }
            } else {
                Toast.makeText(this, "Camera permission is required to scan codes", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void setMode(TransportManager.Mode mode) {
        transport.setMode(mode);
        btnModeAuto.setBackgroundResource(mode == TransportManager.Mode.AUTO ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnModeWifi.setBackgroundResource(mode == TransportManager.Mode.WIFI ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnModeBt.setBackgroundResource(mode == TransportManager.Mode.BLUETOOTH ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnModeAuto.setTextColor(mode == TransportManager.Mode.AUTO ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnModeWifi.setTextColor(mode == TransportManager.Mode.WIFI ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnModeBt.setTextColor(mode == TransportManager.Mode.BLUETOOTH ? 0xFFFFFFFF : getColor(R.color.text_primary));
        refreshStatusBanner();
    }

    private boolean isTailscaleHost(String host) {
        if (host == null || host.isEmpty())
            return false;
        String tsOnly = extractHostOnly(tailscaleHost);
        return (!tsOnly.isEmpty() && host.equals(tsOnly)) || host.startsWith("100.");
    }

    private String formatNotifStatus(boolean netOk, boolean isTs, boolean btOk) {
        if (netOk && btOk) {
            return isTs ? "Connected • Tailscale & BT" : "Connected • Wi-Fi & BT";
        } else if (netOk) {
            return isTs ? "Connected • Tailscale" : "Connected • Wi-Fi";
        } else if (btOk) {
            return "Connected • BT";
        }
        return "Searching Wi-Fi, Tailscale & BT...";
    }

    private void refreshStatusBanner() {
        runOnUiThread(() -> {
            String host = transport.getHost();
            boolean btOk = transport.getBtClient().isConnected();
            boolean netOk = wifiReachable && host != null && !host.isEmpty();
            boolean isTs = netOk && isTailscaleHost(host);
            if (btOk && netOk) {
                statusDot.setBackgroundResource(R.drawable.status_dot_green);
                statusText.setText((isTs ? "Tailscale " : "Wi-Fi ") + host + " • BT "
                        + safeName(transport.getBtClient().getConnectedName()));
            } else if (netOk) {
                statusDot.setBackgroundResource(R.drawable.status_dot_green);
                statusText.setText((isTs ? "Tailscale → " : "Wi-Fi → ") + host + ":" + transport.getPort());
            } else if (btOk) {
                statusDot.setBackgroundResource(R.drawable.status_dot_green);
                statusText.setText("BT → " + safeName(transport.getBtClient().getConnectedName()));
            } else {
                statusDot.setBackgroundResource(R.drawable.status_dot_amber);
                statusText.setText("Searching LAN, Tailscale & BT...");
            }
            updateStatusBarNotification("De Librarian", formatNotifStatus(netOk, isTs, btOk));
        });
    }

    private void ensureStatusNotifChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm == null)
                return;
            android.app.NotificationChannel ch = new android.app.NotificationChannel(
                    STATUS_NOTIF_CHANNEL_ID,
                    "De Librarian Connection Status",
                    android.app.NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows live PC connection status in the status bar");
            ch.setShowBadge(false);
            ch.enableLights(false);
            ch.enableVibration(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
    }

    private void updateStatusBarNotification(String title, String text) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(
                            "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm == null)
                return;
            Intent launch = new Intent(this, MainActivity.class);
            launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                piFlags |= android.app.PendingIntent.FLAG_IMMUTABLE;
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 0, launch, piFlags);

            android.app.Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new android.app.Notification.Builder(this, STATUS_NOTIF_CHANNEL_ID)
                    : new android.app.Notification.Builder(this);

            builder.setSmallIcon(R.drawable.ic_stat_delibrarian)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(pi)
                    .setCategory(android.app.Notification.CATEGORY_SERVICE);

            nm.notify(STATUS_NOTIF_ID, builder.build());
        } catch (Exception ignored) {
        }
    }

    private void registerNetworkWatcher() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    // Don't kill an already-healthy SSE session on transient network callbacks
                    if (!wifiReachable || !sseConnected) {
                        discoverPcAsync();
                    }
                }

                @Override
                public void onLost(Network network) {
                    wifiPingFailures.set(0);
                    wifiReachable = false;
                    stopSseStream();
                    stopScreenStream();
                    discoverPcAsync();
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception ignored) {
        }
    }

    private static String safeName(String name) {
        return (name == null || name.isEmpty()) ? "PC" : name;
    }

    private static String getWifiIpv4Address() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName();
                if (name == null || (!name.startsWith("wlan") && !name.startsWith("ap"))) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String extractHostOnly(String endpoint) {
        if (endpoint == null) return "";
        String t = endpoint.trim();
        if (t.startsWith("http://")) t = t.substring(7);
        else if (t.startsWith("https://")) t = t.substring(8);
        int slash = t.indexOf('/');
        if (slash >= 0) t = t.substring(0, slash);
        int colon = t.lastIndexOf(':');
        return (colon > 0) ? t.substring(0, colon) : t;
    }

    private static int extractPort(String endpoint) {
        if (endpoint == null) return 8787;
        int colon = endpoint.lastIndexOf(':');
        if (colon > 0 && colon < endpoint.length() - 1) {
            try {
                return Integer.parseInt(endpoint.substring(colon + 1).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 8787;
    }

    private void discoverPcAsync() {
        if (!discovering.compareAndSet(false, true)) {
            return;
        }
        netExecutor.execute(() -> {
            try {
                // 1. Try saved LAN host first
                String savedLan = prefs.getString(KEY_HOST, "");
                if (!savedLan.isEmpty()) {
                    String lanIp = extractHostOnly(savedLan);
                    int lanPort = extractPort(savedLan);
                    String ping = NativeScanner.nativePingPc(lanIp, lanPort);
                    if (ping != null && !ping.startsWith("ERR:") && ping.contains("de-librarian")) {
                        wifiPingFailures.set(0);
                        wifiReachable = true;
                        transport.setEndpoint(savedLan);
                        refreshStatusBanner();
                        ensureSseStream();
                        if (livePcOpen && currentTab == Tab.MORE) startScreenStream();
                        return;
                    }
                }

                // 2. Scan local Wi-Fi subnet if connected to Wi-Fi
                String localIp = getWifiIpv4Address();
                if (!localIp.isEmpty()) {
                    String found = NativeScanner.nativeDiscoverPcInSubnet(900, localIp);
                    if (found != null && !found.isEmpty()) {
                        String[] parts = found.split("\\|", 2);
                        String endpoint = parts[0];
                        String hostname = parts.length > 1 ? parts[1] : "PC";
                        wifiPingFailures.set(0);
                        wifiReachable = true;
                        transport.setEndpoint(endpoint);
                        prefs.edit().putString(KEY_HOST, endpoint).apply();
                        ensureSseStream();
                        if (livePcOpen && currentTab == Tab.MORE) startScreenStream();
                        runOnUiThread(() -> {
                            if (!endpoint.equals(inputHost.getText().toString().trim())) {
                                inputHost.setText(endpoint);
                            }
                            statusDot.setBackgroundResource(R.drawable.status_dot_green);
                            statusText.setText("LAN → " + hostname + " (" + endpoint + ")");
                            updateStatusBarNotification("De Librarian",
                                    formatNotifStatus(true, false, transport.getBtClient().isConnected()));
                        });
                        return;
                    }
                }

                // 3. Fallback to Tailscale remote endpoint (works on mobile data / remote Wi-Fi)
                String ts = tailscaleHost != null ? tailscaleHost.trim() : "";
                if (!ts.isEmpty()) {
                    String tsHost = extractHostOnly(ts);
                    int tsPort = extractPort(ts);
                    String ping = NativeScanner.nativePingPc(tsHost, tsPort);
                    if (ping != null && !ping.startsWith("ERR:") && ping.contains("de-librarian")) {
                        wifiPingFailures.set(0);
                        wifiReachable = true;
                        transport.setEndpoint(ts);
                        ensureSseStream();
                        if (livePcOpen && currentTab == Tab.MORE) startScreenStream();
                        String hostname = "PC";
                        try {
                            org.json.JSONObject obj = new org.json.JSONObject(ping);
                            hostname = obj.optString("hostname", "PC");
                        } catch (Exception ignored) {
                        }
                        final String finalHost = hostname;
                        runOnUiThread(() -> {
                            statusDot.setBackgroundResource(R.drawable.status_dot_green);
                            statusText.setText("Tailscale → " + finalHost + " (" + ts + ")");
                            updateStatusBarNotification("De Librarian",
                                    formatNotifStatus(true, true, transport.getBtClient().isConnected()));
                        });
                        return;
                    }
                }

                wifiReachable = false;
                stopSseStream();
                stopScreenStream();
                if (!transport.getBtClient().isConnected()) {
                    String mac = prefs.getString(KEY_BT_MAC, BIO_PC_MAC);
                    if (mac == null || mac.isEmpty()) mac = BIO_PC_MAC;
                    transport.getBtClient().connect(mac);
                }
                refreshStatusBanner();
            } finally {
                discovering.set(false);
            }
        });
    }

    private void autoReconnectBt() {
        String mac = prefs.getString(KEY_BT_MAC, BIO_PC_MAC);
        if (mac == null || mac.isEmpty()) {
            mac = BIO_PC_MAC;
        }
        final String targetMac = mac;
        netExecutor.execute(() -> {
            if (transport.getBtClient().connect(targetMac)) {
                refreshStatusBanner();
            }
        });
    }

    @SuppressLint("MissingPermission")
    private void showBluetoothPicker() {
        List<BluetoothDevice> devices = BluetoothClient.getPairedDevices();
        if (devices.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth devices found. Pair your PC in Android Settings first.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            BluetoothDevice d = devices.get(i);
            String name = d.getName();
            labels[i] = (name != null ? name : "Unknown") + "\n" + d.getAddress();
        }
        new AlertDialog.Builder(this)
                .setTitle("Select Paired PC (Bluetooth)")
                .setItems(labels, (dialog, which) -> {
                    BluetoothDevice chosen = devices.get(which);
                    String mac = chosen.getAddress();
                    prefs.edit().putString(KEY_BT_MAC, mac).apply();
                    statusText.setText("Connecting BT to " + safeName(chosen.getName()) + "...");
                    netExecutor.execute(() -> {
                        boolean ok = transport.getBtClient().connect(mac);
                        runOnUiThread(() -> {
                            if (ok) {
                                Toast.makeText(this, "Bluetooth connected!", Toast.LENGTH_SHORT).show();
                            } else {
                                Toast.makeText(this, "Bluetooth connection failed. Is the PC daemon running?", Toast.LENGTH_LONG).show();
                            }
                            refreshStatusBanner();
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateZoomBadge() {
        if (zoomBadge != null) {
            zoomBadge.setText(String.format(java.util.Locale.US, "%.1fx", currentZoom));
        }
    }

    private void selectTab(Tab tab) {
        currentTab = tab;
        viewHome.setVisibility(tab == Tab.HOME ? View.VISIBLE : View.GONE);
        viewUnlock.setVisibility(tab == Tab.UNLOCK ? View.VISIBLE : View.GONE);
        viewScan.setVisibility(tab == Tab.SCAN ? View.VISIBLE : View.GONE);
        viewSend.setVisibility(tab == Tab.SEND ? View.VISIBLE : View.GONE);
        viewMore.setVisibility(tab == Tab.MORE ? View.VISIBLE : View.GONE);
        btnTorch.setVisibility(tab == Tab.SCAN ? View.VISIBLE : View.GONE);

        int active = getColor(R.color.accent_blue);
        int inactive = getColor(R.color.text_secondary);
        updateNavItem(navHomeIcon, navHomeLabel, tab == Tab.HOME, active, inactive);
        updateNavItem(navUnlockIcon, navUnlockLabel, tab == Tab.UNLOCK, active, inactive);
        updateNavItem(navScanIcon, navScanLabel, tab == Tab.SCAN, active, inactive);
        updateNavItem(navSendIcon, navSendLabel, tab == Tab.SEND, active, inactive);
        updateNavItem(navMoreIcon, navMoreLabel, tab == Tab.MORE, active, inactive);

        if (tab == Tab.UNLOCK) {
            startBioUnlockFlow();
        } else {
            if (bioCancelSignal != null) {
                bioCancelSignal.cancel();
            }
            closeBioActive();
        }

        if (tab == Tab.HOME && wifiReachable) {
            refreshMediaStatus();
        }

        if (tab == Tab.MORE && livePcOpen && wifiReachable) {
            startScreenStream();
        } else {
            stopScreenStream();
        }

        if (tab == Tab.SCAN) {
            if (previewView.isAvailable() && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                if (cameraDevice == null) {
                    openCamera();
                }
            }
        } else {
            torchOn = false;
            btnTorch.setColorFilter(getColor(R.color.text_primary));
            closeCamera();
        }
    }

    private static void updateNavItem(ImageView icon, TextView label, boolean selected, int active, int inactive) {
        int color = selected ? active : inactive;
        icon.setColorFilter(color);
        label.setTextColor(color);
    }

    @Override
    public void onBackPressed() {
        if (currentTab != Tab.HOME) {
            selectTab(Tab.HOME);
        } else {
            super.onBackPressed();
        }
    }

    private void toggleTorch() {
        if (captureSession == null || previewRequestBuilder == null) {
            return;
        }
        torchOn = !torchOn;
        try {
            previewRequestBuilder.set(
                    CaptureRequest.FLASH_MODE,
                    torchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF
            );
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, cameraHandler);
            btnTorch.setColorFilter(getColor(torchOn ? R.color.accent_cyan : R.color.text_primary));
        } catch (CameraAccessException e) {
            torchOn = false;
        }
    }

    private void vibrateShort() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(45);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private final TextureView.SurfaceTextureListener surfaceListener = new TextureView.SurfaceTextureListener() {
        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
            configureTransform(width, height);
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                openCamera();
            }
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            configureTransform(width, height);
        }
        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { return true; }
        @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
    };

    private void startCameraThread() {
        if (cameraThread == null) {
            cameraThread = new HandlerThread("DeLibrarianCamera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
        }
    }

    private void stopCameraThread() {
        if (cameraThread != null) {
            cameraThread.quitSafely();
            try {
                cameraThread.join(500);
            } catch (InterruptedException ignored) {
            }
            cameraThread = null;
            cameraHandler = null;
        }
    }

    @SuppressLint("MissingPermission")
    private void openCamera() {
        startCameraThread();
        CameraManager mgr = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (mgr == null) return;
        try {
            String backId = null;
            for (String id : mgr.getCameraIdList()) {
                CameraCharacteristics c = mgr.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    backId = id;
                    Integer orient = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    sensorOrientation = orient != null ? orient : 90;
                    sensorArraySize = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                    Float maxDigital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                    if (maxDigital != null && maxDigital > 1.0f) {
                        maxZoom = Math.min(4.0f, maxDigital);
                    }
                    Integer afRegs = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
                    maxAfRegions = afRegs != null ? afRegs : 0;
                    StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map != null) {
                        previewSize = chooseSize(map.getOutputSizes(ImageFormat.YUV_420_888));
                    }
                    break;
                }
            }
            if (backId == null) return;

            imageReader = ImageReader.newInstance(
                    previewSize.getWidth(),
                    previewSize.getHeight(),
                    ImageFormat.YUV_420_888,
                    2
            );
            imageReader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);

            mgr.openCamera(backId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    startPreviewSession();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                }
            }, cameraHandler);
        } catch (CameraAccessException e) {
            Toast.makeText(this, "Camera error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static Size chooseSize(Size[] choices) {
        if (choices == null || choices.length == 0) return new Size(1280, 720);
        Size best = choices[0];
        int bestDiff = Integer.MAX_VALUE;
        int targetPixels = 1280 * 720;
        for (Size s : choices) {
            int w = s.getWidth();
            int h = s.getHeight();
            if (w < 640 || h < 480 || w > 1920) continue;
            int diff = Math.abs(w * h - targetPixels);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = s;
            }
        }
        return best;
    }

    private void configureTransform(int viewWidth, int viewHeight) {
        if (previewView == null || previewSize == null || viewWidth == 0 || viewHeight == 0) {
            return;
        }
        float previewW = (sensorOrientation == 90 || sensorOrientation == 270)
                ? previewSize.getHeight() : previewSize.getWidth();
        float previewH = (sensorOrientation == 90 || sensorOrientation == 270)
                ? previewSize.getWidth() : previewSize.getHeight();

        float scaleX = viewWidth / previewW;
        float scaleY = viewHeight / previewH;
        float scale = Math.max(scaleX, scaleY);

        Matrix matrix = new Matrix();
        float scaledW = previewW * scale;
        float scaledH = previewH * scale;
        matrix.setScale(scaledW / viewWidth, scaledH / viewHeight, viewWidth / 2f, viewHeight / 2f);
        runOnUiThread(() -> previewView.setTransform(matrix));
    }

    private Rect computeZoomCropRect() {
        if (sensorArraySize == null) return null;
        int fullW = sensorArraySize.width();
        int fullH = sensorArraySize.height();
        int cropW = Math.round(fullW / currentZoom);
        int cropH = Math.round(fullH / currentZoom);
        int left = (fullW - cropW) / 2;
        int top = (fullH - cropH) / 2;
        return new Rect(left, top, left + cropW, top + cropH);
    }

    private void applyAfSettings(CaptureRequest.Builder builder, Rect crop) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if (crop != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, crop);
            if (maxAfRegions > 0) {
                int rw = Math.max(100, crop.width() / 4);
                int rh = Math.max(100, crop.height() / 4);
                int cx = crop.centerX();
                int cy = crop.centerY();
                Rect afRect = new Rect(
                        Math.max(crop.left, cx - rw / 2),
                        Math.max(crop.top, cy - rh / 2),
                        Math.min(crop.right, cx + rw / 2),
                        Math.min(crop.bottom, cy + rh / 2)
                );
                builder.set(
                        CaptureRequest.CONTROL_AF_REGIONS,
                        new MeteringRectangle[]{new MeteringRectangle(afRect, MeteringRectangle.METERING_WEIGHT_MAX)}
                );
            }
        }
    }

    private void applyZoomAndFocus(boolean triggerRefocus) {
        if (captureSession == null || previewRequestBuilder == null || cameraHandler == null) return;
        try {
            Rect crop = computeZoomCropRect();
            applyAfSettings(previewRequestBuilder, crop);
            if (triggerRefocus) {
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                captureSession.capture(previewRequestBuilder.build(), null, cameraHandler);
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                captureSession.capture(previewRequestBuilder.build(), null, cameraHandler);
                previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            }
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, cameraHandler);
        } catch (CameraAccessException ignored) {
        }
    }

    private void triggerTapFocus(float viewX, float viewY) {
        if (captureSession == null || previewRequestBuilder == null || cameraHandler == null) return;
        Rect crop = computeZoomCropRect();
        if (crop == null || maxAfRegions <= 0 || previewView.getWidth() == 0 || previewView.getHeight() == 0) {
            applyZoomAndFocus(true);
            return;
        }
        try {
            float nx = Math.max(0f, Math.min(1f, viewX / previewView.getWidth()));
            float ny = Math.max(0f, Math.min(1f, viewY / previewView.getHeight()));
            // Map portrait view coords to 90-deg rotated sensor coords
            float sx = (sensorOrientation == 90) ? ny : (sensorOrientation == 270 ? 1f - ny : nx);
            float sy = (sensorOrientation == 90) ? 1f - nx : (sensorOrientation == 270 ? nx : ny);
            int cx = crop.left + Math.round(sx * crop.width());
            int cy = crop.top + Math.round(sy * crop.height());
            int half = Math.max(80, Math.min(crop.width(), crop.height()) / 6);
            Rect afRect = new Rect(
                    Math.max(crop.left, cx - half),
                    Math.max(crop.top, cy - half),
                    Math.min(crop.right, cx + half),
                    Math.min(crop.bottom, cy + half)
            );
            applyAfSettings(previewRequestBuilder, crop);
            previewRequestBuilder.set(
                    CaptureRequest.CONTROL_AF_REGIONS,
                    new MeteringRectangle[]{new MeteringRectangle(afRect, MeteringRectangle.METERING_WEIGHT_MAX)}
            );
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
            captureSession.capture(previewRequestBuilder.build(), null, cameraHandler);
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
            captureSession.capture(previewRequestBuilder.build(), null, cameraHandler);
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, cameraHandler);
        } catch (CameraAccessException ignored) {
        }
    }

    private void startPreviewSession() {
        if (cameraDevice == null || !previewView.isAvailable()) return;
        try {
            configureTransform(previewView.getWidth(), previewView.getHeight());
            SurfaceTexture texture = previewView.getSurfaceTexture();
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface previewSurface = new Surface(texture);
            Surface readerSurface = imageReader.getSurface();

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequestBuilder.addTarget(previewSurface);
            previewRequestBuilder.addTarget(readerSurface);
            applyAfSettings(previewRequestBuilder, computeZoomCropRect());

            cameraDevice.createCaptureSession(
                    Arrays.asList(previewSurface, readerSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null) return;
                            captureSession = session;
                            try {
                                captureSession.setRepeatingRequest(
                                        previewRequestBuilder.build(),
                                        null,
                                        cameraHandler
                                );
                            } catch (CameraAccessException ignored) {
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {}
                    },
                    cameraHandler
            );
        } catch (CameraAccessException ignored) {
        }
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = reader.acquireLatestImage();
        if (image == null) return;
        if (!decodingFrame.compareAndSet(false, true)) {
            image.close();
            return;
        }
        try {
            Image.Plane yPlane = image.getPlanes()[0];
            ByteBuffer buffer = yPlane.getBuffer();
            byte[] yBytes = new byte[buffer.remaining()];
            buffer.get(yBytes);
            int width = image.getWidth();
            int height = image.getHeight();
            int rowStride = yPlane.getRowStride();
            int pixelStride = yPlane.getPixelStride();
            image.close();

            String decoded = NativeScanner.nativeScanYuv(
                    yBytes, width, height, rowStride, pixelStride, sensorOrientation
            );
            if (decoded != null && !decoded.isEmpty()) {
                handleDecoded(decoded);
            }
        } catch (Exception e) {
            try { image.close(); } catch (Exception ignored) {}
        } finally {
            decodingFrame.set(false);
        }
    }

    private void handleDecoded(String raw) {
        int tab = raw.indexOf('\t');
        final String format = tab > 0 ? raw.substring(0, tab) : "CODE";
        final String payload = tab > 0 ? raw.substring(tab + 1) : raw;

        long now = System.currentTimeMillis();
        if (payload.equals(lastPayload) && (now - lastPayloadTime) < SCAN_COOLDOWN_MS) {
            return;
        }
        lastPayload = payload;
        lastPayloadTime = now;

        vibrateShort();
        overlayView.triggerSuccessFlash();

        if (payload.startsWith("delibrarian://pair?")) {
            handlePairingQr(payload);
            return;
        }

        runOnUiThread(() -> {
            lastFormatText.setText(format);
            lastResultText.setText(payload);
        });

        netExecutor.execute(() -> {
            TransportManager.SendResult res = transport.send(format, payload);
            runOnUiThread(() -> {
                if (res.ok) {
                    statusDot.setBackgroundResource(R.drawable.status_dot_green);
                    statusText.setText("Sent via " + res.via + " ✓");
                } else {
                    statusDot.setBackgroundResource(R.drawable.status_dot_red);
                    statusText.setText(res.via + ": " + res.detail);
                }
            });
        });
    }

    private void closeCamera() {
        if (captureSession != null) {
            captureSession.close();
            captureSession = null;
        }
        if (cameraDevice != null) {
            cameraDevice.close();
            cameraDevice = null;
        }
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
    }

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, REQ_PICK_FILES);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            synchronized (queuedFiles) {
                ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null && !queuedFiles.contains(u)) {
                            queuedFiles.add(u);
                        }
                    }
                } else if (data.getData() != null) {
                    Uri u = data.getData();
                    if (!queuedFiles.contains(u)) {
                        queuedFiles.add(u);
                    }
                }
            }
            selectTab(Tab.SEND);
            updateThrowUi();
            updateShakeListener();
        }
    }

    private void clearQueuedFiles() {
        synchronized (queuedFiles) {
            queuedFiles.clear();
        }
        updateThrowUi();
        updateShakeListener();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 0) return "Unknown size";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private Bitmap loadPreviewBitmap(Uri uri) {
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "";
        try {
            if (Build.VERSION.SDK_INT >= 29 && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                return getContentResolver().loadThumbnail(uri, new Size(160, 160), null);
            }
        } catch (Exception ignored) {
        }
        if (mime.startsWith("image/")) {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 4;
                return BitmapFactory.decodeStream(is, null, opts);
            } catch (Exception ignored) {
            }
        } else if (mime.startsWith("video/")) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(this, uri);
                return mmr.getFrameAtTime(0);
            } catch (Exception ignored) {
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private void updateThrowUi() {
        final List<Uri> snapshot;
        synchronized (queuedFiles) {
            snapshot = new ArrayList<>(queuedFiles);
        }
        final int count = snapshot.size();
        runOnUiThread(() -> {
            uploadPreviewList.removeAllViews();
            if (count == 0) {
                throwPill.setVisibility(View.GONE);
                throwQueueStatus.setText("No files queued yet");
            } else {
                String label = count + (count == 1 ? " file ready" : " files ready");
                throwPill.setVisibility(View.VISIBLE);
                throwPillText.setText(label + " — Shake phone to throw!");
                throwQueueStatus.setText(label + ". Shake phone or tap Throw Now.");

                float dp = getResources().getDisplayMetrics().density;
                int pad = Math.round(10 * dp);
                int thumbPx = Math.round(52 * dp);
                int marginBottom = Math.round(8 * dp);

                for (Uri uri : snapshot) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackgroundResource(R.drawable.card_bg);
                    row.setPadding(pad, pad, pad, pad);
                    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                    );
                    rowLp.bottomMargin = marginBottom;
                    row.setLayoutParams(rowLp);

                    ImageView thumb = new ImageView(this);
                    LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(thumbPx, thumbPx);
                    thumb.setLayoutParams(thumbLp);
                    thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    thumb.setBackgroundResource(R.drawable.btn_secondary);
                    thumb.setImageResource(R.drawable.ic_folder);
                    thumb.setColorFilter(getColor(R.color.accent_blue));
                    row.addView(thumb);

                    LinearLayout info = new LinearLayout(this);
                    info.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    infoLp.leftMargin = Math.round(12 * dp);
                    infoLp.rightMargin = Math.round(8 * dp);
                    info.setLayoutParams(infoLp);

                    TextView nameTv = new TextView(this);
                    nameTv.setText(queryDisplayName(uri));
                    nameTv.setTextColor(getColor(R.color.text_primary));
                    nameTv.setTextSize(13f);
                    nameTv.setSingleLine(true);
                    info.addView(nameTv);

                    TextView sizeTv = new TextView(this);
                    sizeTv.setText(formatBytes(queryFileSize(uri)));
                    sizeTv.setTextColor(getColor(R.color.text_secondary));
                    sizeTv.setTextSize(11f);
                    info.addView(sizeTv);

                    row.addView(info);

                    Button removeBtn = new Button(this);
                    removeBtn.setText("✕");
                    removeBtn.setTextSize(12f);
                    removeBtn.setTextColor(getColor(R.color.text_secondary));
                    removeBtn.setBackgroundResource(R.drawable.btn_secondary);
                    removeBtn.setPadding(0, 0, 0, 0);
                    int btnPx = Math.round(30 * dp);
                    removeBtn.setLayoutParams(new LinearLayout.LayoutParams(btnPx, btnPx));
                    removeBtn.setOnClickListener(v -> {
                        synchronized (queuedFiles) {
                            queuedFiles.remove(uri);
                        }
                        updateThrowUi();
                        updateShakeListener();
                    });
                    row.addView(removeBtn);

                    uploadPreviewList.addView(row);

                    uploadPool.submit(() -> {
                        Bitmap bmp = loadPreviewBitmap(uri);
                        if (bmp != null) {
                            runOnUiThread(() -> {
                                thumb.clearColorFilter();
                                thumb.setImageBitmap(bmp);
                            });
                        }
                    });
                }
            }
        });
    }

    private void updateShakeListener() {
        if (sensorManager == null || accelSensor == null) return;
        boolean hasFiles;
        synchronized (queuedFiles) {
            hasFiles = !queuedFiles.isEmpty();
        }
        sensorManager.unregisterListener(this);
        if (hasFiles) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor == null) return;
        float ax = event.values[0];
        float ay = event.values[1];
        float az = event.values[2];
        if (usingRawAccel) {
            final float alpha = 0.8f;
            gravity[0] = alpha * gravity[0] + (1 - alpha) * ax;
            gravity[1] = alpha * gravity[1] + (1 - alpha) * ay;
            gravity[2] = alpha * gravity[2] + (1 - alpha) * az;
            ax -= gravity[0];
            ay -= gravity[1];
            az -= gravity[2];
        }
        double mag = Math.sqrt(ax * ax + ay * ay + az * az);
        long now = System.currentTimeMillis();
        if (!throwingFiles.get() && mag >= SHAKE_THRESHOLD && (now - lastShakeTime) > SHAKE_DEBOUNCE_MS) {
            lastShakeTime = now;
            throwQueuedFiles();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private String queryDisplayName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            String last = uri.getLastPathSegment();
            name = (last != null && !last.isEmpty()) ? last : "file.bin";
        }
        return name;
    }

    private long queryFileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private String sendFileOverBluetooth(Uri uri, String filename, String idemKey) {
        try {
            org.json.JSONObject start = new org.json.JSONObject();
            start.put("cmd", "file_start");
            start.put("filename", filename);
            start.put("idempotency_key", idemKey);
            String sResp = transport.getBtClient().sendJsonLine(start.toString());
            if (sResp == null || !sResp.contains("\"ok\":true")) {
                return sResp != null ? sResp : "bt file_start failed";
            }

            try (InputStream is = new BufferedInputStream(getContentResolver().openInputStream(uri))) {
                byte[] buf = new byte[48 * 1024];
                int n;
                while ((n = is.read(buf)) != -1) {
                    String b64 = Base64.encodeToString(buf, 0, n, Base64.NO_WRAP);
                    org.json.JSONObject ch = new org.json.JSONObject();
                    ch.put("cmd", "file_chunk");
                    ch.put("idempotency_key", idemKey);
                    ch.put("data_b64", b64);
                    String cResp = transport.getBtClient().sendJsonLine(ch.toString());
                    if (cResp == null || !cResp.contains("\"ok\":true")) {
                        return cResp != null ? cResp : "bt chunk failed";
                    }
                }
            }

            org.json.JSONObject end = new org.json.JSONObject();
            end.put("cmd", "file_end");
            end.put("idempotency_key", idemKey);
            String eResp = transport.getBtClient().sendJsonLine(end.toString());
            if (eResp != null && eResp.contains("\"ok\":true")) {
                return "OK";
            }
            return eResp != null ? eResp : "bt file_end failed";
        } catch (Exception e) {
            return "ERR:" + (e.getMessage() != null ? e.getMessage() : "bt upload error");
        }
    }

    private void throwQueuedFiles() {
        final boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        String host = transport.getHost();
        if (!useBt && (host == null || host.isEmpty())) {
            runOnUiThread(() -> Toast.makeText(this, "PC not connected via Wi-Fi or Bluetooth yet", Toast.LENGTH_SHORT).show());
            return;
        }
        if (!throwingFiles.compareAndSet(false, true)) {
            return;
        }

        final List<Uri> batch;
        synchronized (queuedFiles) {
            if (queuedFiles.isEmpty()) {
                throwingFiles.set(false);
                return;
            }
            batch = new ArrayList<>(queuedFiles);
            queuedFiles.clear();
        }

        // Immediately clear queue UI and stop shake listener while throw is in progress
        updateThrowUi();
        updateShakeListener();
        vibrateShort();
        overlayView.triggerSuccessFlash();

        final int port = transport.getPort();
        final int totalCount = batch.size();
        final List<Uri> failedUris = Collections.synchronizedList(new ArrayList<>());

        runOnUiThread(() -> {
            statusDot.setBackgroundResource(R.drawable.status_dot_amber);
            statusText.setText("Throwing " + totalCount + (totalCount == 1 ? " file..." : " files..."));
        });

        netExecutor.execute(() -> {
            final AtomicInteger sent = new AtomicInteger(0);
            final StringBuilder lastErr = new StringBuilder();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < batch.size(); i++) {
                    final Uri uri = batch.get(i);
                    final String filename = queryDisplayName(uri);
                    final long size = queryFileSize(uri);
                    final String idemKey = UUID.randomUUID().toString();
                    futures.add(uploadPool.submit(() -> {
                        if (useBt) {
                            String btRes = sendFileOverBluetooth(uri, filename, idemKey);
                            if ("OK".equals(btRes)) {
                                sent.incrementAndGet();
                            } else {
                                failedUris.add(uri);
                                synchronized (lastErr) {
                                    lastErr.setLength(0);
                                    lastErr.append(btRes);
                                }
                            }
                            return;
                        }
                        boolean uploaded = false;
                        // Fast path: zero-copy Rust NDK FD streaming (512 KB TCP_NODELAY)
                        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
                            if (pfd != null) {
                                long fdSize = size >= 0 ? size : pfd.getStatSize();
                                if (fdSize >= 0) {
                                    int detachedFd = pfd.detachFd();
                                    String res = NativeScanner.nativeSendFileFd(
                                            host, port, "", filename, idemKey, detachedFd, fdSize
                                    );
                                    if ("OK".equals(res)) {
                                        sent.incrementAndGet();
                                        uploaded = true;
                                    } else {
                                        failedUris.add(uri);
                                        synchronized (lastErr) {
                                            lastErr.setLength(0);
                                            lastErr.append(res != null ? res : "native upload error");
                                        }
                                    }
                                    return;
                                }
                            }
                        } catch (Exception ignored) {
                        }

                        if (!uploaded) {
                            // Fallback for virtual documents without a seekable FD
                            HttpURLConnection conn = null;
                            try {
                                URL url = new URL("http://" + host + ":" + port + "/upload");
                                conn = (HttpURLConnection) url.openConnection();
                                attachTokenHeader(conn);
                                conn.setRequestMethod("POST");
                                conn.setDoOutput(true);
                                conn.setConnectTimeout(4000);
                                conn.setReadTimeout(60000);
                                conn.setRequestProperty("X-File-Name", filename);
                                conn.setRequestProperty("X-Idempotency-Key", idemKey);
                                conn.setRequestProperty("Content-Type", "application/octet-stream");
                                if (size >= 0) {
                                    conn.setFixedLengthStreamingMode(size);
                                } else {
                                    conn.setChunkedStreamingMode(256 * 1024);
                                }

                                try (InputStream is = new BufferedInputStream(getContentResolver().openInputStream(uri));
                                     OutputStream os = conn.getOutputStream()) {
                                    byte[] buf = new byte[256 * 1024];
                                    int n;
                                    while ((n = is.read(buf)) != -1) {
                                        os.write(buf, 0, n);
                                    }
                                    os.flush();
                                }
                                int code = conn.getResponseCode();
                                if (code >= 200 && code < 300) {
                                    sent.incrementAndGet();
                                } else {
                                    failedUris.add(uri);
                                    synchronized (lastErr) {
                                        lastErr.setLength(0);
                                        lastErr.append("HTTP ").append(code);
                                    }
                                }
                            } catch (Exception e) {
                                failedUris.add(uri);
                                synchronized (lastErr) {
                                    lastErr.setLength(0);
                                    lastErr.append(e.getMessage() != null ? e.getMessage() : "upload error");
                                }
                            } finally {
                                if (conn != null) conn.disconnect();
                            }
                        }
                    }));
                }

                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (Exception ignored) {
                    }
                }
            } finally {
                if (!failedUris.isEmpty()) {
                    synchronized (queuedFiles) {
                        for (Uri u : failedUris) {
                            if (!queuedFiles.contains(u)) {
                                queuedFiles.add(u);
                            }
                        }
                    }
                }
                throwingFiles.set(false);
                updateThrowUi();
                updateShakeListener();
            }

            final int okCount = sent.get();
            final String errMsg = lastErr.toString();
            if (failedUris.isEmpty()) {
                vibrateShort();
                runOnUiThread(() -> {
                    statusDot.setBackgroundResource(R.drawable.status_dot_green);
                    statusText.setText("Threw " + okCount + (okCount == 1 ? " file to PC ✓" : " files to PC ✓"));
                    lastFormatText.setText("FILE");
                    lastResultText.setText("Saved to PC ~/Downloads/DeLibrarian");
                });
            } else {
                runOnUiThread(() -> {
                    statusDot.setBackgroundResource(R.drawable.status_dot_red);
                    statusText.setText("Sent " + okCount + "/" + totalCount + ": " + errMsg);
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        acquireWifiLock();
        if (currentTab == Tab.SCAN && previewView.isAvailable() && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera();
        }
        discoverPcAsync();
        updateShakeListener();
        updateNotifSyncButtons();
        if (currentTab == Tab.HOME && wifiReachable) {
            refreshMediaStatus();
        }
    }

    @Override
    protected void onPause() {
        releaseWifiLock();
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        stopSseStream();
        stopScreenStream();
        closeCamera();
        stopCameraThread();
        super.onPause();
    }

    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                        getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "de-librarian:wifi");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void ensureSseStream() {
        if (!wifiReachable || isFinishing() || isDestroyed()) return;
        String host = transport.getHost();
        if (host == null || host.isEmpty()) return;
        int port = transport.getPort();
        String endpoint = host + ":" + port;
        if (sseRunning.get() && endpoint.equals(sseActiveEndpoint)) {
            return;
        }
        if (sseRunning.get()) {
            stopSseStream();
        }
        sseActiveEndpoint = endpoint;
        sseRunning.set(true);
        sseExecutor.execute(() -> {
            while (sseRunning.get() && wifiReachable && !isFinishing() && !isDestroyed()) {
                HttpURLConnection conn = null;
                try {
                    String h = transport.getHost();
                    int p = transport.getPort();
                    if (h == null || h.isEmpty()) break;
                    String query = "clip_seq=" + lastClipSeq
                            + "&screen=0"
                            + "&screen_w=840"
                            + "&terminal=" + (termMirrorOpen ? "1" : "0")
                            + "&term_source=" + termSource
                            + tokenQueryParam("&");
                    URL url = new URL("http://" + h + ":" + p + "/events?" + query);
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("Accept", "text/event-stream");
                    conn.setConnectTimeout(2500);
                    conn.setReadTimeout(30000);
                    sseConn = conn;
                    if (conn.getResponseCode() != 200) {
                        sseConnected = false;
                        Thread.sleep(1500);
                        continue;
                    }
                    sseConnected = true;
                    lastSseActivityMs = System.currentTimeMillis();
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String eventName = "message";
                        StringBuilder dataBuf = new StringBuilder();
                        String line;
                        while (sseRunning.get() && (line = br.readLine()) != null) {
                            lastSseActivityMs = System.currentTimeMillis();
                            if (line.isEmpty()) {
                                if (dataBuf.length() > 0) {
                                    handleSseEvent(eventName, dataBuf.toString());
                                    dataBuf.setLength(0);
                                }
                                eventName = "message";
                            } else if (line.startsWith(":")) {
                                // Keepalive comment
                            } else if (line.startsWith("event:")) {
                                eventName = line.substring(6).trim();
                            } else if (line.startsWith("data:")) {
                                if (dataBuf.length() > 0) dataBuf.append('\n');
                                dataBuf.append(line.substring(5).trim());
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    sseConnected = false;
                    sseConn = null;
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (sseRunning.get() && wifiReachable && !isFinishing() && !isDestroyed()) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
            sseConnected = false;
            sseRunning.set(false);
        });
    }

    private void stopSseStream() {
        sseRunning.set(false);
        sseConnected = false;
        sseActiveEndpoint = "";
        HttpURLConnection conn = sseConn;
        sseConn = null;
        if (conn != null) {
            new Thread(() -> {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }, "sse-close").start();
        }
    }

    private void pushSseWatchState() {
        String host = transport.getHost();
        if (!wifiReachable || host == null || host.isEmpty()) return;
        int port = transport.getPort();
        boolean scr = false;
        boolean term = termMirrorOpen;
        String src = termSource;
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                body.put("screen", scr);
                body.put("screen_w", 840);
                body.put("terminal", term);
                body.put("term_source", src);
                URL url = new URL("http://" + host + ":" + port + "/events/watch");
                conn = (HttpURLConnection) url.openConnection();
                attachTokenHeader(conn);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
                conn.getResponseCode();
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void handleSseEvent(String eventName, String dataJson) {
        try {
            org.json.JSONObject obj = new org.json.JSONObject(dataJson);
            if ("clipboard".equals(eventName)) {
                long seq = obj.optLong("seq", lastClipSeq);
                String origin = obj.optString("origin", "pc");
                if (seq > lastClipSeq) {
                    lastClipSeq = seq;
                }
                if (clipSyncEnabled && !"phone".equals(origin)) {
                    String text = obj.optString("text", "");
                    if (!text.isEmpty() && !text.equals(lastSyncedClipText)) {
                        lastSyncedClipText = text;
                        runOnUiThread(() -> {
                            if (clipboardManager != null) {
                                clipboardManager.setPrimaryClip(ClipData.newPlainText("De Librarian", text));
                            }
                            if (clipSyncPreview != null) {
                                clipSyncPreview.setText("PC → Phone: " + text);
                            }
                        });
                    }
                }
            } else if ("inbox".equals(eventName)) {
                org.json.JSONArray items = obj.optJSONArray("items");
                if (items == null || items.length() == 0) return;
                String host = transport.getHost();
                if (host == null || host.isEmpty()) return;
                int port = transport.getPort();
                if (!pollingInbox.compareAndSet(false, true)) return;
                inboxExecutor.execute(() -> {
                    try {
                        for (int i = 0; i < items.length(); i++) {
                            org.json.JSONObject it = items.getJSONObject(i);
                            long id = it.getLong("id");
                            String fname = it.optString("filename", "file_" + id);
                            if (downloadInboxFile(host, port, id, fname)) {
                                ackInboxFile(host, port, id);
                                vibrateShort();
                                runOnUiThread(() -> {
                                    statusDot.setBackgroundResource(R.drawable.status_dot_green);
                                    statusText.setText("Received from PC: " + fname);
                                    Toast.makeText(this, "Saved to Downloads/DeLibrarian: " + fname, Toast.LENGTH_SHORT).show();
                                });
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        pollingInbox.set(false);
                    }
                });
            } else if ("terminal".equals(eventName)) {
                if (!termMirrorOpen) return;
                String session = obj.optString("session", termSource);
                String output = obj.optString("output", "");
                if (!output.equals(lastTermOutput)) {
                    boolean firstLoad = lastTermOutput.isEmpty();
                    lastTermOutput = output;
                    String display = output.isEmpty() ? "(empty terminal)" : output;
                    runOnUiThread(() -> {
                        boolean nearBottom = firstLoad || isNearBottom(termScroll);
                        termSessionLabel.setText("Source: " + session);
                        termOutput.setText(display);
                        if (nearBottom) {
                            termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
                        }
                    });
                } else {
                    runOnUiThread(() -> termSessionLabel.setText("Source: " + session));
                }
            } else if ("screen".equals(eventName)) {
                if (!livePcOpen) return;
                String b64 = obj.optString("jpeg_b64", "");
                if (!b64.isEmpty()) {
                    screenExecutor.execute(() -> {
                        try {
                            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
                            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                            if (bmp != null) {
                                runOnUiThread(() -> pcScreenView.setImageBitmap(bmp));
                            }
                        } catch (Exception ignored) {
                        }
                    });
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void startScreenStream() {
        if (!wifiReachable || !livePcOpen || currentTab != Tab.MORE || isFinishing() || isDestroyed()) return;
        String host = transport.getHost();
        if (host == null || host.isEmpty()) return;
        if (!screenStreamRunning.compareAndSet(false, true)) return;
        mjpegExecutor.execute(() -> {
            while (screenStreamRunning.get() && wifiReachable && livePcOpen && !isFinishing() && !isDestroyed()) {
                String h = transport.getHost();
                int p = transport.getPort();
                if (h == null || h.isEmpty()) break;
                runMjpegStreamLoop(h, p);
                if (screenStreamRunning.get() && wifiReachable && livePcOpen && !isFinishing() && !isDestroyed()) {
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
            screenStreamRunning.set(false);
        });
    }

    private boolean runH264StreamLoop(String h, int p) {
        HttpURLConnection conn = null;
        MediaCodec codec = null;
        try {
            URL url = new URL("http://" + h + ":" + p + "/screen/h264?w=1280&fps=30" + tokenQueryParam("&"));
            conn = (HttpURLConnection) url.openConnection();
            attachTokenHeader(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(6000);
            screenStreamConn = conn;
            if (conn.getResponseCode() != 200) {
                return false;
            }
            int vidW = 1280;
            int vidH = 720;
            try {
                String sw = conn.getHeaderField("X-Video-Width");
                String sh = conn.getHeaderField("X-Video-Height");
                if (sw != null) vidW = Integer.parseInt(sw.trim());
                if (sh != null) vidH = Integer.parseInt(sh.trim());
            } catch (Exception ignored) {
            }

            runOnUiThread(() -> {
                pcH264Surface.setVisibility(View.VISIBLE);
                pcScreenView.setVisibility(View.GONE);
            });

            Surface surface = null;
            for (int i = 0; i < 40 && screenStreamRunning.get(); i++) {
                Surface s = pcH264Surface.getHolder().getSurface();
                if (s != null && s.isValid()) {
                    surface = s;
                    break;
                }
                Thread.sleep(25);
            }
            if (surface == null) {
                return false;
            }

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", vidW, vidH);
            codec = MediaCodec.createDecoderByType("video/avc");
            codec.configure(format, surface, null, 0);
            codec.start();

            DataInputStream dis = new DataInputStream(new BufferedInputStream(conn.getInputStream(), 128 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (screenStreamRunning.get() && livePcOpen && wifiReachable) {
                int len = dis.readInt();
                if (len <= 0 || len > 2 * 1024 * 1024) break;
                byte[] nalu = new byte[len];
                dis.readFully(nalu);

                int inIdx = codec.dequeueInputBuffer(15000);
                if (inIdx >= 0) {
                    ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                    if (inBuf != null) {
                        inBuf.clear();
                        inBuf.put(nalu);
                        codec.queueInputBuffer(inIdx, 0, len, System.nanoTime() / 1000L, 0);
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 0);
                while (outIdx >= 0) {
                    codec.releaseOutputBuffer(outIdx, true);
                    outIdx = codec.dequeueOutputBuffer(info, 0);
                }
            }
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            screenStreamConn = null;
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void runMjpegStreamLoop(String h, int p) {
        runOnUiThread(() -> {
            pcH264Surface.setVisibility(View.GONE);
            pcScreenView.setVisibility(View.VISIBLE);
        });
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + h + ":" + p + "/screen/stream?w=840&fps=30" + tokenQueryParam("&"));
            conn = (HttpURLConnection) url.openConnection();
            attachTokenHeader(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(6000);
            screenStreamConn = conn;
            if (conn.getResponseCode() != 200) return;
            try (InputStream is = new BufferedInputStream(conn.getInputStream(), 64 * 1024)) {
                while (screenStreamRunning.get() && livePcOpen && wifiReachable) {
                    String line = readAsciiLine(is);
                    if (line == null) break;
                    if (!line.startsWith("--")) continue;
                    int contentLen = -1;
                    while (true) {
                        String hdr = readAsciiLine(is);
                        if (hdr == null) {
                            contentLen = -2;
                            break;
                        }
                        if (hdr.isEmpty()) break;
                        String lower = hdr.toLowerCase();
                        if (lower.startsWith("content-length:")) {
                            try {
                                contentLen = Integer.parseInt(hdr.substring(15).trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    if (contentLen == -2) break;
                    if (contentLen <= 0 || contentLen > 4 * 1024 * 1024) continue;
                    byte[] jpeg = new byte[contentLen];
                    int off = 0;
                    while (off < contentLen) {
                        int r = is.read(jpeg, off, contentLen - off);
                        if (r < 0) {
                            off = -1;
                            break;
                        }
                        off += r;
                    }
                    if (off != contentLen) break;
                    Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, contentLen);
                    if (bmp != null) {
                        runOnUiThread(() -> pcScreenView.setImageBitmap(bmp));
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            screenStreamConn = null;
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void stopScreenStream() {
        screenStreamRunning.set(false);
        HttpURLConnection conn = screenStreamConn;
        screenStreamConn = null;
        if (conn != null) {
            new Thread(() -> {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }, "mjpeg-close").start();
        }
    }

    private static String readAsciiLine(InputStream is) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        int b;
        while ((b = is.read()) != -1) {
            if (b == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') {
                    sb.setLength(len - 1);
                }
                return sb.toString();
            }
            sb.append((char) b);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private void toggleLivePc() {
        livePcOpen = !livePcOpen;
        livePcPanel.setVisibility(livePcOpen ? View.VISIBLE : View.GONE);
        btnLivePc.setBackgroundResource(livePcOpen ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnLivePc.setTextColor(livePcOpen ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnLivePc.setText(livePcOpen ? "Live PC (Streaming)" : "Live PC");
        if (livePcOpen && wifiReachable) {
            startScreenStream();
        } else {
            stopScreenStream();
            if (livePcOpen) {
                pollPcScreen();
            }
        }
    }

    private void togglePcZoom() {
        pcZoomed = !pcZoomed;
        float dp = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pcScreenContainer.getLayoutParams();
        if (pcZoomed) {
            lp.width = Math.round(640 * dp);
            lp.height = Math.round(400 * dp);
            btnPcZoom.setText("Zoom 2x");
            btnPcZoom.setBackgroundResource(R.drawable.btn_primary);
            btnPcZoom.setTextColor(0xFFFFFFFF);
        } else {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT;
            lp.height = Math.round(210 * dp);
            btnPcZoom.setText("Zoom 1x");
            btnPcZoom.setBackgroundResource(R.drawable.btn_secondary);
            btnPcZoom.setTextColor(getColor(R.color.text_primary));
        }
        pcScreenContainer.setLayoutParams(lp);
    }

    private void pollPcScreen() {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        screenExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                if (useBt) {
                    org.json.JSONObject req = new org.json.JSONObject();
                    req.put("cmd", "screen_get");
                    req.put("w", 480);
                    String resp = transport.getBtClient().sendJsonLine(req.toString());
                    if (resp == null || resp.startsWith("ERR:")) return;
                    org.json.JSONObject obj = new org.json.JSONObject(resp);
                    String b64 = obj.optString("jpeg_b64", "");
                    if (!b64.isEmpty()) {
                        byte[] raw = Base64.decode(b64, Base64.DEFAULT);
                        Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                        if (bmp != null) {
                            runOnUiThread(() -> pcScreenView.setImageBitmap(bmp));
                        }
                    }
                    return;
                }
                URL url = new URL("http://" + host + ":" + port + "/screen?w=840");
                conn = (HttpURLConnection) url.openConnection();
                attachTokenHeader(conn);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(3000);
                if (conn.getResponseCode() != 200) return;
                try (InputStream is = new BufferedInputStream(conn.getInputStream())) {
                    Bitmap bmp = BitmapFactory.decodeStream(is);
                    if (bmp != null) {
                        runOnUiThread(() -> pcScreenView.setImageBitmap(bmp));
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void sendPcMouseDelta(int dx, int dy) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        mouseExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                body.put("action", "rmove");
                body.put("dx", dx);
                body.put("dy", dy);
                if (useBt) {
                    body.put("cmd", "mouse");
                    transport.getBtClient().sendJsonLine(body.toString());
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/mouse");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(800);
                    conn.setReadTimeout(1000);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    conn.getResponseCode();
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void sendPcMouse(String action, float nx, float ny) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        mouseExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                body.put("action", action);
                body.put("nx", nx);
                body.put("ny", ny);
                if (useBt) {
                    body.put("cmd", "mouse");
                    transport.getBtClient().sendJsonLine(body.toString());
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/mouse");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(1000);
                    conn.setReadTimeout(1500);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    conn.getResponseCode();
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (!screenStreamRunning.get() && !sseConnected) {
                pollPcScreen();
            }
        });
    }

    private void sendPcWake(String password) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        vibrateShort();
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                if (password != null && !password.isEmpty()) {
                    body.put("password", password);
                }
                body.put("unlock", true);
                if (useBt) {
                    body.put("cmd", "wake");
                    transport.getBtClient().sendJsonLine(body.toString());
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/wake");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(3000);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    conn.getResponseCode();
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            pollPcScreen();
        });
    }

    private void toggleTermMirror() {
        termMirrorOpen = !termMirrorOpen;
        termMirrorPanel.setVisibility(termMirrorOpen ? View.VISIBLE : View.GONE);
        btnTermMirror.setBackgroundResource(termMirrorOpen ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnTermMirror.setTextColor(termMirrorOpen ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnTermMirror.setText(termMirrorOpen ? "Live Terminal Mirror (Live)" : "Live Terminal Mirror");
        pushSseWatchState();
        if (termMirrorOpen && !sseConnected) {
            pollTerminalMirror();
        }
    }

    private void setTermSource(String src) {
        termSource = src;
        boolean isTmux = "tmux".equals(src);
        btnTermSrcTmux.setBackgroundResource(isTmux ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnTermSrcTmux.setTextColor(isTmux ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnTermSrcDaemon.setBackgroundResource(!isTmux ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnTermSrcDaemon.setTextColor(!isTmux ? 0xFFFFFFFF : getColor(R.color.text_primary));
        lastTermOutput = "";
        pushSseWatchState();
        if (!sseConnected) {
            pollTerminalMirror();
        }
    }

    private void pollTerminalMirror() {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        String src = termSource;
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String jsonResp;
                if (useBt) {
                    org.json.JSONObject req = new org.json.JSONObject();
                    req.put("cmd", "term_get");
                    req.put("source", src);
                    jsonResp = transport.getBtClient().sendJsonLine(req.toString());
                    if (jsonResp == null || jsonResp.startsWith("ERR:")) return;
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/terminal?source=" + src);
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(2000);
                    if (conn.getResponseCode() != 200) return;
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                    jsonResp = sb.toString();
                }
                org.json.JSONObject obj = new org.json.JSONObject(jsonResp);
                String session = obj.optString("session", src);
                String output = obj.optString("output", "");
                if (!output.equals(lastTermOutput)) {
                    boolean firstLoad = lastTermOutput.isEmpty();
                    lastTermOutput = output;
                    String display = output.isEmpty() ? "(empty terminal)" : output;
                    runOnUiThread(() -> {
                        boolean nearBottom = firstLoad || isNearBottom(termScroll);
                        termSessionLabel.setText("Source: " + session);
                        termOutput.setText(display);
                        if (nearBottom) {
                            termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
                        }
                    });
                } else {
                    runOnUiThread(() -> termSessionLabel.setText("Source: " + session));
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static boolean isNearBottom(ScrollView sv) {
        if (sv == null || sv.getChildCount() == 0) return true;
        View child = sv.getChildAt(0);
        int diff = child.getBottom() - (sv.getHeight() + sv.getScrollY());
        return diff <= 80;
    }

    private void sendTerminalKey(String key, String text) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        vibrateShort();
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                if (key != null) body.put("key", key);
                if (text != null) body.put("text", text);
                if (useBt) {
                    body.put("cmd", "term_key");
                    transport.getBtClient().sendJsonLine(body.toString());
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/terminal/key");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(2000);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    conn.getResponseCode();
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            pollTerminalMirror();
        });
    }

    private void toggleLiveTyping() {
        liveTypingOpen = !liveTypingOpen;
        liveTypingPanel.setVisibility(liveTypingOpen ? View.VISIBLE : View.GONE);
        btnLiveTyping.setBackgroundResource(liveTypingOpen ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnLiveTyping.setTextColor(liveTypingOpen ? 0xFFFFFFFF : getColor(R.color.text_primary));
        btnLiveTyping.setText(liveTypingOpen ? "Live Typing (Active)" : "Live Typing");
        if (liveTypingOpen) {
            inputLiveTyping.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(inputLiveTyping, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    private void sendPcText(String text) {
        sendTypePayload(text, null);
    }

    private void sendPcKey(String key) {
        sendTypePayload(null, key);
    }

    private void sendTypePayload(String text, String key) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                if (text != null) body.put("text", text);
                if (key != null) body.put("key", key);
                if (useBt) {
                    body.put("cmd", "type");
                    transport.getBtClient().sendJsonLine(body.toString());
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/type");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(2000);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    conn.getResponseCode();
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private String tokenQueryParam(String prefix) {
        String tok = transport.getToken();
        if (tok == null || tok.isEmpty()) return "";
        try {
            return prefix + "token=" + java.net.URLEncoder.encode(tok, "UTF-8");
        } catch (Exception e) {
            return prefix + "token=" + tok;
        }
    }

    private void attachTokenHeader(HttpURLConnection conn) {
        String tok = transport.getToken();
        if (conn != null && tok != null && !tok.isEmpty()) {
            conn.setRequestProperty("X-Scanner-Token", tok);
        }
    }

    private void initMultiPcAndMacros() {
        savedPcsContainer = findViewById(R.id.saved_pcs_container);
        macrosContainer = findViewById(R.id.macros_container);
        Button btnPairQr = findViewById(R.id.btn_pair_qr);
        Button btnMacrosRefresh = findViewById(R.id.btn_macros_refresh);
        if (btnPairQr != null) {
            btnPairQr.setOnClickListener(v -> {
                Toast.makeText(this, "Scan the QR code from scripts/pair-qr.sh on your PC", Toast.LENGTH_LONG).show();
                selectTab(Tab.SCAN);
            });
        }
        if (btnMacrosRefresh != null) {
            btnMacrosRefresh.setOnClickListener(v -> fetchPcMacros());
        }
        renderSavedPcs();
        fetchPcMacros();
    }

    private void handlePairingQr(String uriStr) {
        try {
            Uri uri = Uri.parse(uriStr);
            String host = uri.getQueryParameter("host");
            String portStr = uri.getQueryParameter("port");
            String token = uri.getQueryParameter("token");
            String name = uri.getQueryParameter("name");
            if (host == null || host.isEmpty() || token == null || token.isEmpty()) {
                runOnUiThread(() -> Toast.makeText(this, "Invalid pairing QR code", Toast.LENGTH_LONG).show());
                return;
            }
            int port = 8787;
            if (portStr != null) {
                try { port = Integer.parseInt(portStr); } catch (NumberFormatException ignored) {}
            }
            String endpoint = host + ":" + port;
            String label = (name != null && !name.isEmpty()) ? name.replace('_', ' ') : host;
            savePairedPc(label, endpoint, token);
            switchToPc(label, endpoint, token);
            runOnUiThread(() -> {
                lastFormatText.setText("PAIR");
                lastResultText.setText("Paired with " + label);
                Toast.makeText(this, "Paired with " + label + " ✓", Toast.LENGTH_LONG).show();
            });
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this, "Pairing error: " + e.getMessage(), Toast.LENGTH_LONG).show());
        }
    }

    private void savePairedPc(String name, String endpoint, String token) {
        try {
            String raw = prefs.getString(KEY_SAVED_PCS, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            org.json.JSONArray next = new org.json.JSONArray();
            org.json.JSONObject entry = new org.json.JSONObject();
            entry.put("name", name);
            entry.put("endpoint", endpoint);
            entry.put("token", token);
            next.put(entry);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject it = arr.optJSONObject(i);
                if (it != null && !endpoint.equals(it.optString("endpoint"))) {
                    next.put(it);
                }
            }
            prefs.edit().putString(KEY_SAVED_PCS, next.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void removePairedPc(String endpoint) {
        try {
            String raw = prefs.getString(KEY_SAVED_PCS, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            org.json.JSONArray next = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject it = arr.optJSONObject(i);
                if (it != null && !endpoint.equals(it.optString("endpoint"))) {
                    next.put(it);
                }
            }
            prefs.edit().putString(KEY_SAVED_PCS, next.toString()).apply();
            renderSavedPcs();
        } catch (Exception ignored) {
        }
    }

    private void switchToPc(String name, String endpoint, String token) {
        transport.setEndpoint(endpoint);
        transport.setToken(token != null ? token : "");
        prefs.edit()
                .putString(KEY_HOST, endpoint)
                .putString(KEY_TOKEN, token != null ? token : "")
                .apply();
        wifiPingFailures.set(0);
        stopSseStream();
        stopScreenStream();
        runOnUiThread(() -> {
            if (inputHost != null) inputHost.setText(endpoint);
            renderSavedPcs();
        });
        discoverPcAsync();
        fetchPcMacros();
    }

    private void renderSavedPcs() {
        runOnUiThread(() -> {
            if (savedPcsContainer == null) return;
            savedPcsContainer.removeAllViews();
            String currentEp = transport.getHost() + ":" + transport.getPort();
            try {
                org.json.JSONArray arr = new org.json.JSONArray(prefs.getString(KEY_SAVED_PCS, "[]"));
                if (arr.length() == 0) {
                    TextView empty = new TextView(this);
                    empty.setText("No paired PCs yet. Tap 'Pair via QR' to connect securely.");
                    empty.setTextColor(getColor(R.color.text_secondary));
                    empty.setTextSize(12f);
                    savedPcsContainer.addView(empty);
                    return;
                }
                int margin = (int) (6 * getResources().getDisplayMetrics().density);
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject it = arr.optJSONObject(i);
                    if (it == null) continue;
                    final String name = it.optString("name", "PC");
                    final String endpoint = it.optString("endpoint", "");
                    final String tok = it.optString("token", "");
                    boolean active = endpoint.equals(currentEp);
                    Button b = new Button(this);
                    b.setAllCaps(false);
                    b.setText(name + (active ? "  • Active" : ""));
                    b.setTextSize(12f);
                    b.setBackgroundResource(active ? R.drawable.btn_primary : R.drawable.btn_secondary);
                    b.setTextColor(active ? 0xFFFFFFFF : getColor(R.color.text_primary));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (int) (40 * getResources().getDisplayMetrics().density));
                    lp.bottomMargin = margin;
                    b.setOnClickListener(v -> {
                        vibrateShort();
                        switchToPc(name, endpoint, tok);
                    });
                    b.setOnLongClickListener(v -> {
                        new AlertDialog.Builder(this)
                                .setTitle("Remove " + name + "?")
                                .setMessage("Remove this paired PC from your switcher?")
                                .setPositiveButton("Remove", (d, w) -> removePairedPc(endpoint))
                                .setNegativeButton("Cancel", null)
                                .show();
                        return true;
                    });
                    savedPcsContainer.addView(b, lp);
                }
            } catch (Exception ignored) {
            }
        });
    }

    private void fetchPcMacros() {
        String host = transport.getHost();
        if (host == null || host.isEmpty()) return;
        int port = transport.getPort();
        netExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + host + ":" + port + "/macros");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(1800);
                conn.setReadTimeout(2500);
                attachTokenHeader(conn);
                if (conn.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
                org.json.JSONArray arr = obj.optJSONArray("macros");
                if (arr == null) return;
                runOnUiThread(() -> renderMacros(arr));
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void renderMacros(org.json.JSONArray arr) {
        if (macrosContainer == null) return;
        macrosContainer.removeAllViews();
        if (arr.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("No macros configured (~/.config/de-librarian/macros.json)");
            empty.setTextColor(getColor(R.color.text_secondary));
            empty.setTextSize(12f);
            macrosContainer.addView(empty);
            return;
        }
        int gap = (int) (6 * getResources().getDisplayMetrics().density);
        int h = (int) (40 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < arr.length(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = gap;
            for (int j = 0; j < 2; j++) {
                int idx = i + j;
                if (idx >= arr.length()) {
                    View spacer = new View(this);
                    row.addView(spacer, new LinearLayout.LayoutParams(0, h, 1f));
                    break;
                }
                org.json.JSONObject m = arr.optJSONObject(idx);
                if (m == null) continue;
                final String id = m.optString("id");
                final String label = m.optString("label", id);
                Button btn = new Button(this);
                btn.setAllCaps(false);
                btn.setText(label);
                btn.setTextSize(12f);
                btn.setBackgroundResource(R.drawable.btn_secondary);
                btn.setTextColor(getColor(R.color.text_primary));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, h, 1f);
                if (j == 0) lp.rightMargin = gap / 2;
                else lp.leftMargin = gap / 2;
                btn.setOnClickListener(v -> runPcMacro(id, label));
                row.addView(btn, lp);
            }
            macrosContainer.addView(row, rowLp);
        }
    }

    private void runPcMacro(String id, String label) {
        String host = transport.getHost();
        if (host == null || host.isEmpty()) return;
        int port = transport.getPort();
        vibrateShort();
        netExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + host + ":" + port + "/macro/run");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(3000);
                conn.setRequestProperty("Content-Type", "application/json");
                attachTokenHeader(conn);
                byte[] body = new org.json.JSONObject().put("id", id).toString().getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                    os.flush();
                }
                int code = conn.getResponseCode();
                runOnUiThread(() -> Toast.makeText(
                        this,
                        code == 200 ? ("Ran: " + label + " ✓") : ("Macro failed (HTTP " + code + ")"),
                        Toast.LENGTH_SHORT
                ).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Macro error: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void applyThemeBeforeSetContent() {
        String mode = prefs.getString(KEY_THEME_MODE, "system");
        boolean isDark;
        if ("dark".equals(mode)) {
            isDark = true;
        } else if ("light".equals(mode)) {
            isDark = false;
        } else {
            int nightFlags = getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            isDark = (nightFlags == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        }
        setTheme(isDark ? R.style.AppTheme_Dark : R.style.AppTheme);
        if (getWindow() != null) {
            getWindow().setStatusBarColor(isDark ? 0xFF0B1120 : 0xFFF8FAFC);
            getWindow().setNavigationBarColor(isDark ? 0xFF0F172A : 0xFFFFFFFF);
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (isDark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void initSettingsDropdown() {
        View btnMoreSettings = findViewById(R.id.btn_more_settings);
        panelMoreSettings = findViewById(R.id.panel_more_settings);
        overlayAppLock = findViewById(R.id.overlay_app_lock);
        appLockStatus = findViewById(R.id.app_lock_status);
        btnAppUnlockFp = findViewById(R.id.btn_app_unlock_fp);
        btnAppUnlockPin = findViewById(R.id.btn_app_unlock_pin);
        Button btnSettingsLockPc = findViewById(R.id.btn_settings_lock_pc);
        Button btnSettingsUnlockPc = findViewById(R.id.btn_settings_unlock_pc);
        settingsLockStatus = findViewById(R.id.settings_lock_status);
        Button btnSettingsSetPin = findViewById(R.id.btn_settings_set_pin);
        switchSettingsFp = findViewById(R.id.switch_settings_fp);
        settingsSessionStatus = findViewById(R.id.settings_session_status);
        Button btnSettingsSaveSession = findViewById(R.id.btn_settings_save_session);
        Button btnSettingsClearSession = findViewById(R.id.btn_settings_clear_session);
        btnThemeSystem = findViewById(R.id.btn_theme_system);
        btnThemeLight = findViewById(R.id.btn_theme_light);
        btnThemeDark = findViewById(R.id.btn_theme_dark);

        if (btnAppUnlockFp != null) {
            btnAppUnlockFp.setOnClickListener(v -> promptLocalFingerprint(
                    "Unlock De Librarian",
                    "Verify fingerprint to open the app",
                    this::unlockAppAndSaveSession,
                    () -> showVerifyPinDialog("Unlock App with PIN", this::unlockAppAndSaveSession)
            ));
        }
        if (btnAppUnlockPin != null) {
            btnAppUnlockPin.setOnClickListener(v -> {
                if (hasPinConfigured()) {
                    showVerifyPinDialog("Unlock App with PIN", this::unlockAppAndSaveSession);
                } else {
                    setAppLockStatus("No PIN set yet", getColor(R.color.status_warn));
                }
            });
        }

        if (btnMoreSettings != null && panelMoreSettings != null) {
            btnMoreSettings.setOnClickListener(v -> {
                moreSettingsOpen = !moreSettingsOpen;
                panelMoreSettings.setVisibility(moreSettingsOpen ? View.VISIBLE : View.GONE);
                if (moreSettingsOpen) {
                    refreshSettingsUi();
                }
            });
        }
        if (switchSettingsFp != null) {
            switchSettingsFp.setChecked(prefs.getBoolean(KEY_LOCK_FP_ENABLED, false));
            switchSettingsFp.setOnCheckedChangeListener((buttonView, isChecked) -> {
                prefs.edit().putBoolean(KEY_LOCK_FP_ENABLED, isChecked).apply();
                setSettingsLockStatus(isChecked ? "App fingerprint lock enabled" : "App fingerprint lock disabled", getColor(R.color.text_secondary));
            });
        }
        if (btnSettingsLockPc != null) {
            btnSettingsLockPc.setOnClickListener(v -> lockAppNow());
        }
        if (btnSettingsUnlockPc != null) {
            btnSettingsUnlockPc.setOnClickListener(v -> startSettingsUnlockFlow());
        }
        if (btnSettingsSetPin != null) {
            btnSettingsSetPin.setOnClickListener(v -> showSetPinDialog());
        }
        if (btnSettingsSaveSession != null) {
            btnSettingsSaveSession.setOnClickListener(v -> authenticateForSessionSave());
        }
        if (btnSettingsClearSession != null) {
            btnSettingsClearSession.setOnClickListener(v -> {
                prefs.edit().remove(KEY_LOCK_SESSION_EXPIRES_MS).apply();
                refreshSettingsUi();
                setSettingsLockStatus("Saved session cleared", getColor(R.color.text_secondary));
            });
        }
        if (btnThemeSystem != null) {
            btnThemeSystem.setOnClickListener(v -> setAppThemeMode("system"));
        }
        if (btnThemeLight != null) {
            btnThemeLight.setOnClickListener(v -> setAppThemeMode("light"));
        }
        if (btnThemeDark != null) {
            btnThemeDark.setOnClickListener(v -> setAppThemeMode("dark"));
        }
        refreshSettingsUi();
        maybeShowAppLockOnLaunch();
    }

    private void setAppThemeMode(String mode) {
        String current = prefs.getString(KEY_THEME_MODE, "system");
        prefs.edit().putString(KEY_THEME_MODE, mode).apply();
        updateThemeButtons();
        if (!mode.equals(current)) {
            recreate();
        }
    }

    private void updateThemeButtons() {
        String mode = prefs.getString(KEY_THEME_MODE, "system");
        styleThemeButton(btnThemeSystem, "system".equals(mode));
        styleThemeButton(btnThemeLight, "light".equals(mode));
        styleThemeButton(btnThemeDark, "dark".equals(mode));
    }

    private void styleThemeButton(Button btn, boolean active) {
        if (btn == null) return;
        btn.setBackgroundResource(active ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btn.setTextColor(active ? 0xFFFFFFFF : getColor(R.color.text_primary));
    }

    private void setSettingsLockStatus(String msg, int color) {
        runOnUiThread(() -> {
            if (settingsLockStatus != null) {
                settingsLockStatus.setText(msg);
                settingsLockStatus.setTextColor(color);
            }
        });
    }

    private boolean hasSavedSession() {
        long expires = prefs.getLong(KEY_LOCK_SESSION_EXPIRES_MS, 0L);
        return expires > System.currentTimeMillis();
    }

    private void saveSevenDaySession() {
        long expires = System.currentTimeMillis() + SESSION_DURATION_MS;
        prefs.edit().putLong(KEY_LOCK_SESSION_EXPIRES_MS, expires).apply();
        refreshSettingsUi();
    }

    private boolean hasPinConfigured() {
        return !prefs.getString(KEY_LOCK_PIN_HASH, "").isEmpty();
    }

    private void refreshSettingsUi() {
        updateThemeButtons();
        if (settingsSessionStatus != null) {
            long expires = prefs.getLong(KEY_LOCK_SESSION_EXPIRES_MS, 0L);
            long rem = expires - System.currentTimeMillis();
            if (rem > 0) {
                long days = rem / (24L * 60L * 60L * 1000L);
                long hours = (rem % (24L * 60L * 60L * 1000L)) / (60L * 60L * 1000L);
                settingsSessionStatus.setText("Active — expires in " + days + "d " + hours + "h");
                settingsSessionStatus.setTextColor(getColor(R.color.status_ok));
            } else {
                settingsSessionStatus.setText("No active saved session");
                settingsSessionStatus.setTextColor(getColor(R.color.text_secondary));
            }
        }
    }

    private String hashPin(String pin, String saltHex) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((saltHex + ":" + pin).getBytes(StandardCharsets.UTF_8));
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String generateSaltHex() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private boolean verifyPin(String pin) {
        String savedHash = prefs.getString(KEY_LOCK_PIN_HASH, "");
        String savedSalt = prefs.getString(KEY_LOCK_PIN_SALT, "");
        if (savedHash.isEmpty() || savedSalt.isEmpty()) return false;
        return savedHash.equals(hashPin(pin, savedSalt));
    }

    private void showSetPinDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad / 2, pad, 0);

        EditText pin1 = new EditText(this);
        pin1.setHint("Enter new PIN (4-8 digits)");
        pin1.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        layout.addView(pin1);

        EditText pin2 = new EditText(this);
        pin2.setHint("Confirm PIN");
        pin2.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        layout.addView(pin2);

        new AlertDialog.Builder(this)
                .setTitle("Set Unlock PIN")
                .setView(layout)
                .setPositiveButton("Save", (d, w) -> {
                    String a = pin1.getText().toString().trim();
                    String b = pin2.getText().toString().trim();
                    if (a.length() < 4 || a.length() > 8) {
                        Toast.makeText(this, "PIN must be 4-8 digits", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!a.equals(b)) {
                        Toast.makeText(this, "PINs do not match", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String salt = generateSaltHex();
                    prefs.edit()
                            .putString(KEY_LOCK_PIN_SALT, salt)
                            .putString(KEY_LOCK_PIN_HASH, hashPin(a, salt))
                            .apply();
                    setSettingsLockStatus("Unlock PIN saved", getColor(R.color.status_ok));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showVerifyPinDialog(String title, Runnable onSuccess) {
        EditText pinInput = new EditText(this);
        pinInput.setHint("Enter PIN");
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout layout = new LinearLayout(this);
        layout.setPadding(pad, pad / 2, pad, 0);
        layout.addView(pinInput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(layout)
                .setPositiveButton("Unlock", (d, w) -> {
                    if (verifyPin(pinInput.getText().toString().trim())) {
                        onSuccess.run();
                    } else {
                        setSettingsLockStatus("Incorrect PIN", getColor(R.color.status_err));
                        Toast.makeText(this, "Incorrect PIN", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptLocalFingerprint(String title, String subtitle, Runnable onSuccess, Runnable onFallbackPin) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                    .setTitle(title)
                    .setSubtitle(subtitle);
            if (hasPinConfigured()) {
                builder.setNegativeButton("Use PIN", getMainExecutor(), (d, w) -> onFallbackPin.run());
            } else {
                builder.setNegativeButton("Cancel", getMainExecutor(), (d, w) ->
                        setSettingsLockStatus("Fingerprint cancelled", getColor(R.color.text_secondary)));
            }
            CancellationSignal cs = new CancellationSignal();
            builder.build().authenticate(cs, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    onSuccess.run();
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    if (hasPinConfigured() && errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                        onFallbackPin.run();
                    } else {
                        setSettingsLockStatus(errString != null ? errString.toString() : "Auth failed", getColor(R.color.status_err));
                    }
                }
            });
        } else if (hasPinConfigured()) {
            onFallbackPin.run();
        } else {
            onSuccess.run();
        }
    }

    private void setAppLockStatus(String msg, int color) {
        runOnUiThread(() -> {
            if (appLockStatus != null) {
                appLockStatus.setText(msg);
                appLockStatus.setTextColor(color);
            }
        });
    }

    private boolean isAppLockConfigured() {
        return hasPinConfigured() || prefs.getBoolean(KEY_LOCK_FP_ENABLED, false);
    }

    private void maybeShowAppLockOnLaunch() {
        if (isAppLockConfigured() && !hasSavedSession()) {
            showAppLockOverlay(true);
        }
    }

    private void showAppLockOverlay(boolean autoPromptFp) {
        if (overlayAppLock == null) return;
        boolean fpEnabled = prefs.getBoolean(KEY_LOCK_FP_ENABLED, false);
        boolean pinSet = hasPinConfigured();
        if (btnAppUnlockFp != null) {
            btnAppUnlockFp.setVisibility(fpEnabled ? View.VISIBLE : View.GONE);
        }
        if (btnAppUnlockPin != null) {
            btnAppUnlockPin.setVisibility(pinSet ? View.VISIBLE : View.GONE);
        }
        setAppLockStatus("Verify with Fingerprint or PIN to continue", getColor(R.color.text_secondary));
        overlayAppLock.setVisibility(View.VISIBLE);
        if (autoPromptFp && fpEnabled) {
            promptLocalFingerprint(
                    "Unlock De Librarian",
                    "Verify fingerprint to open the app",
                    this::unlockAppAndSaveSession,
                    () -> {
                        if (pinSet) {
                            showVerifyPinDialog("Unlock App with PIN", this::unlockAppAndSaveSession);
                        }
                    }
            );
        }
    }

    private void unlockAppAndSaveSession() {
        saveSevenDaySession();
        if (overlayAppLock != null) {
            overlayAppLock.setVisibility(View.GONE);
        }
        setSettingsLockStatus("App unlocked & session saved for 7 days", getColor(R.color.status_ok));
    }

    private void lockAppNow() {
        if (!isAppLockConfigured()) {
            setSettingsLockStatus("Set a PIN or enable Fingerprint first", getColor(R.color.status_warn));
            showSetPinDialog();
            return;
        }
        prefs.edit().remove(KEY_LOCK_SESSION_EXPIRES_MS).apply();
        refreshSettingsUi();
        vibrateShort();
        showAppLockOverlay(true);
    }

    private void startSettingsUnlockFlow() {
        if (!isAppLockConfigured()) {
            setSettingsLockStatus("Set a PIN or enable Fingerprint first", getColor(R.color.status_warn));
            showSetPinDialog();
            return;
        }
        boolean fpEnabled = prefs.getBoolean(KEY_LOCK_FP_ENABLED, false);
        Runnable doUnlockAndSave = () -> {
            saveSevenDaySession();
            setSettingsLockStatus("App unlocked & session saved for 7 days", getColor(R.color.status_ok));
        };
        if (fpEnabled) {
            promptLocalFingerprint(
                    "Test App Unlock",
                    "Verify fingerprint to refresh 7-day session",
                    doUnlockAndSave,
                    () -> showVerifyPinDialog("Unlock App with PIN", doUnlockAndSave)
            );
        } else {
            showVerifyPinDialog("Unlock App with PIN", doUnlockAndSave);
        }
    }

    private void authenticateForSessionSave() {
        boolean fpEnabled = prefs.getBoolean(KEY_LOCK_FP_ENABLED, false);
        Runnable doSave = () -> {
            saveSevenDaySession();
            setSettingsLockStatus("Session saved for 7 days", getColor(R.color.status_ok));
        };
        if (fpEnabled) {
            promptLocalFingerprint(
                    "Save 7-Day Session",
                    "Authenticate to keep app unlocked for 7 days",
                    doSave,
                    () -> showVerifyPinDialog("Enter PIN to Save Session", doSave)
            );
        } else if (hasPinConfigured()) {
            showVerifyPinDialog("Enter PIN to Save Session", doSave);
        } else {
            doSave.run();
        }
    }

    private boolean isNotificationListenerEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null || flat.isEmpty()) return false;
        ComponentName cn = new ComponentName(this, SmartNotificationListener.class);
        return flat.contains(cn.flattenToString()) || flat.contains(getPackageName() + "/");
    }

    private void updateNotifSyncButtons() {
        if (btnNotifSync != null) {
            btnNotifSync.setText(notifSyncEnabled ? "Notification & OTP Sync: ON" : "Notification & OTP Sync: OFF");
            btnNotifSync.setBackgroundResource(notifSyncEnabled ? R.drawable.btn_primary : R.drawable.btn_secondary);
            btnNotifSync.setTextColor(notifSyncEnabled ? 0xFFFFFFFF : getColor(R.color.text_primary));
        }
        if (btnNotifAccess != null) {
            boolean granted = isNotificationListenerEnabled();
            btnNotifAccess.setText(granted ? "Notification Access: Granted ✓" : "Grant Notification Access (Tap to Enable)");
            btnNotifAccess.setTextColor(granted ? 0xFF16A34A : getColor(R.color.accent_blue));
        }
        if (btnCallAutoPause != null) {
            btnCallAutoPause.setText(callAutoPauseEnabled ? "Auto-Pause PC Media on Call: ON" : "Auto-Pause PC Media on Call: OFF");
            btnCallAutoPause.setBackgroundResource(callAutoPauseEnabled ? R.drawable.btn_primary : R.drawable.btn_secondary);
            btnCallAutoPause.setTextColor(callAutoPauseEnabled ? 0xFFFFFFFF : getColor(R.color.text_primary));
        }
    }

    private void registerPhoneCallReceiver() {
        phoneStateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!callAutoPauseEnabled || intent == null) return;
                String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)
                        || TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
                    if (!inPhoneCall) {
                        inPhoneCall = true;
                        sendMediaAction("call_ringing", null);
                    }
                } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
                    if (inPhoneCall) {
                        inPhoneCall = false;
                        sendMediaAction("call_ended", null);
                    }
                }
            }
        };
        try {
            registerReceiver(phoneStateReceiver, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED));
        } catch (Exception ignored) {
        }
    }

    private void refreshMediaStatus() {
        String host = transport.getHost();
        if (!wifiReachable || host == null || host.isEmpty()) return;
        int port = transport.getPort();
        mediaExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + host + ":" + port + "/media");
                conn = (HttpURLConnection) url.openConnection();
                attachTokenHeader(conn);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                if (conn.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
                runOnUiThread(() -> updateMediaUi(obj));
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void sendMediaAction(String action, Double value) {
        String host = transport.getHost();
        if (!wifiReachable || host == null || host.isEmpty()) return;
        int port = transport.getPort();
        mediaExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                body.put("action", action);
                if (value != null) body.put("value", value);
                URL url = new URL("http://" + host + ":" + port + "/media");
                conn = (HttpURLConnection) url.openConnection();
                attachTokenHeader(conn);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                    os.flush();
                }
                if (conn.getResponseCode() == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                    org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
                    runOnUiThread(() -> updateMediaUi(obj));
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void updateMediaUi(org.json.JSONObject obj) {
        if (mediaTitle == null) return;
        String status = obj.optString("status", "Stopped");
        String title = obj.optString("title", "");
        String artist = obj.optString("artist", "");
        int vol = Math.max(0, Math.min(100, obj.optInt("volume", 50)));
        boolean muted = obj.optBoolean("muted", false);

        if (title.isEmpty()) {
            mediaTitle.setText("No active media player");
            mediaArtist.setText("Open YouTube, Spotify, or VLC on PC");
        } else {
            mediaTitle.setText(title);
            mediaArtist.setText(artist.isEmpty() ? status : artist + " • " + status);
        }
        btnMediaPlay.setText("Playing".equals(status) ? "⏸" : "▶");
        btnMediaMute.setText(muted ? "🔇" : "🔊");
        updatingSeekVol = true;
        seekMediaVol.setProgress(vol);
        mediaVolLabel.setText(vol + "%");
        updatingSeekVol = false;
    }

    private void updateClipSyncButton() {
        if (btnClipSync == null) return;
        btnClipSync.setText(clipSyncEnabled ? "Auto Clipboard Sync: ON" : "Auto Clipboard Sync: OFF");
        btnClipSync.setBackgroundResource(clipSyncEnabled ? R.drawable.btn_primary : R.drawable.btn_secondary);
        btnClipSync.setTextColor(clipSyncEnabled ? 0xFFFFFFFF : getColor(R.color.text_primary));
    }

    private final ClipboardManager.OnPrimaryClipChangedListener phoneClipListener = () -> {
        if (!clipSyncEnabled || (!wifiReachable && !transport.getBtClient().isConnected()) || clipboardManager == null) return;
        try {
            ClipData clip = clipboardManager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            if (cs == null) return;
            String text = cs.toString();
            if (text.isEmpty() || text.equals(lastSyncedClipText)) return;
            lastSyncedClipText = text;
            pushClipboardToPc(text);
        } catch (Exception ignored) {
        }
    };

    private void pollPcClipboard() {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String jsonResp;
                if (useBt) {
                    org.json.JSONObject req = new org.json.JSONObject();
                    req.put("cmd", "clip_get");
                    req.put("since", lastClipSeq);
                    jsonResp = transport.getBtClient().sendJsonLine(req.toString());
                    if (jsonResp == null || jsonResp.startsWith("ERR:")) return;
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/clipboard?since=" + lastClipSeq);
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(2000);
                    if (conn.getResponseCode() != 200) return;
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                    jsonResp = sb.toString();
                }
                org.json.JSONObject obj = new org.json.JSONObject(jsonResp);
                long seq = obj.optLong("seq", lastClipSeq);
                boolean changed = obj.optBoolean("changed", false);
                String origin = obj.optString("origin", "pc");
                if (seq > lastClipSeq) {
                    lastClipSeq = seq;
                }
                if (changed && !"phone".equals(origin)) {
                    String text = obj.optString("text", "");
                    if (!text.isEmpty() && !text.equals(lastSyncedClipText)) {
                        lastSyncedClipText = text;
                        runOnUiThread(() -> {
                            if (clipboardManager != null) {
                                clipboardManager.setPrimaryClip(ClipData.newPlainText("De Librarian", text));
                            }
                            if (clipSyncPreview != null) {
                                clipSyncPreview.setText("PC → Phone: " + text);
                            }
                        });
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void pushClipboardToPc(String text) {
        String host = transport.getHost();
        boolean useBt = !wifiReachable && transport.getBtClient().isConnected();
        if (!useBt && (host == null || host.isEmpty())) return;
        int port = transport.getPort();
        clipExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                body.put("text", text);
                body.put("source", "phone");
                String jsonResp = null;
                if (useBt) {
                    body.put("cmd", "clip_set");
                    jsonResp = transport.getBtClient().sendJsonLine(body.toString());
                    if (jsonResp == null || jsonResp.startsWith("ERR:")) jsonResp = null;
                } else {
                    URL url = new URL("http://" + host + ":" + port + "/clipboard");
                    conn = (HttpURLConnection) url.openConnection();
                    attachTokenHeader(conn);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(2000);
                    conn.setRequestProperty("Content-Type", "application/json");
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                        os.flush();
                    }
                    if (conn.getResponseCode() == 200) {
                        StringBuilder sb = new StringBuilder();
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = br.readLine()) != null) sb.append(line);
                        }
                        jsonResp = sb.toString();
                    }
                }
                if (jsonResp != null) {
                    org.json.JSONObject obj = new org.json.JSONObject(jsonResp);
                    long seq = obj.optLong("seq", lastClipSeq);
                    if (seq > lastClipSeq) lastClipSeq = seq;
                    runOnUiThread(() -> {
                        if (clipSyncPreview != null) {
                            clipSyncPreview.setText("Phone → PC: " + text);
                        }
                    });
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void setBioStatus(String msg, int color) {
        runOnUiThread(() -> {
            if (bioUnlockStatus != null) {
                bioUnlockStatus.setText(msg);
                bioUnlockStatus.setTextColor(color);
            }
        });
    }

    private void closeBioActive() {
        if (bioCloser != null) {
            try { bioCloser.run(); } catch (Exception ignored) {}
        }
        bioCloser = null;
        bioIn = null;
        bioOut = null;
    }

    private void startBioUnlockFlow() {
        closeBioActive();
        bioNonce = null;
        bioError = null;
        bioTransportLabel = null;
        bioHttpHost = null;
        bioChallengeLatch = new CountDownLatch(1);
        setBioStatus("Connecting & waiting for fingerprint...", getColor(R.color.accent_blue));
        new Thread(this::connectBioAndReadChallenge).start();
        promptBioFingerprint();
    }

    private boolean tryBioTcp(String host, int timeoutMs, String label) {
        if (host == null || host.isEmpty()) return false;
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, BIO_TCP_PORT), timeoutMs);
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line = reader.readLine();
            if (line != null && line.startsWith("CHALLENGE:")) {
                bioNonce = line.substring("CHALLENGE:".length()).trim();
                bioIn = in;
                bioOut = out;
                Socket finalSock = s;
                bioCloser = () -> { try { finalSock.close(); } catch (Exception ignored) {} };
                bioTransportLabel = label;
                return true;
            }
            s.close();
        } catch (Exception e) {
            bioError = label + " failed";
            if (s != null) { try { s.close(); } catch (Exception ignored) {} }
        }
        return false;
    }

    private String discoverBioLanIp() {
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setBroadcast(true);
            ds.setSoTimeout(500);
            byte[] req = "PCGDM_DISCOVER".getBytes(StandardCharsets.US_ASCII);
            ds.send(new DatagramPacket(req, req.length, InetAddress.getByName("255.255.255.255"), BIO_UDP_PORT));
            byte[] buf = new byte[128];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            ds.receive(resp);
            String msg = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.US_ASCII).trim();
            if (msg.startsWith("PCGDM_HERE:")) {
                return resp.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @SuppressLint("MissingPermission")
    private boolean tryBioBluetooth() {
        try {
            if (Build.VERSION.SDK_INT >= 31 &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return false;
            String mac = prefs.getString(KEY_BT_MAC, BIO_PC_MAC);
            if (mac == null || mac.isEmpty()) mac = BIO_PC_MAC;
            BluetoothDevice dev = adapter.getRemoteDevice(mac);
            Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
            BluetoothSocket sock = (BluetoothSocket) m.invoke(dev, BIO_RFCOMM_CH);
            sock.connect();

            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line = reader.readLine();
            if (line != null && line.startsWith("CHALLENGE:")) {
                bioNonce = line.substring("CHALLENGE:".length()).trim();
                bioIn = in;
                bioOut = out;
                bioCloser = () -> { try { sock.close(); } catch (Exception ignored) {} };
                bioTransportLabel = "Bluetooth";
                return true;
            }
            sock.close();
        } catch (Exception e) {
            bioError = "BT failed";
        }
        return false;
    }

    private boolean tryBioHttp(String host, int port, String label) {
        if (host == null || host.isEmpty()) return false;
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + port + "/bio/challenge");
            conn = (HttpURLConnection) url.openConnection();
            attachTokenHeader(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(1200);
            conn.setReadTimeout(2500);
            int code = conn.getResponseCode();
            if (code != 200) {
                bioError = label + " HTTP " + code;
                return false;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
            if (obj.optBoolean("ok", false)) {
                String nonce = obj.optString("nonce", "");
                if (!nonce.isEmpty()) {
                    bioNonce = nonce;
                    bioHttpHost = host;
                    bioHttpPort = port;
                    bioTransportLabel = label;
                    return true;
                }
            }
        } catch (Exception e) {
            if (!"127.0.0.1".equals(host)) {
                bioError = label + " failed";
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
        return false;
    }

    private void connectBioAndReadChallenge() {
        try {
            Set<String> hosts = new LinkedHashSet<>();
            String currentHost = transport.getHost();
            if (currentHost != null && !currentHost.isEmpty()) {
                hosts.add(currentHost);
            }
            String savedLan = extractHostOnly(prefs.getString(KEY_HOST, ""));
            if (!savedLan.isEmpty()) hosts.add(savedLan);
            String ts = extractHostOnly(tailscaleHost);
            if (!ts.isEmpty()) hosts.add(ts);

            // 1. If De Librarian Wi-Fi/Tailscale is already reachable on 8787, try HTTP proxy first (avoids UFW blocking 29422)
            if (wifiReachable) {
                for (String h : hosts) {
                    String lbl = h.startsWith("100.") ? "Tailscale" : "Wi-Fi (" + h + ")";
                    if (tryBioHttp(h, transport.getPort(), lbl)) {
                        setBioStatus("Connected via " + bioTransportLabel + " — scan finger!", getColor(R.color.status_ok));
                        return;
                    }
                }
            }

            // 2. Try direct Bio-Unlock TCP port 29422 on LAN / Tailscale
            for (String h : hosts) {
                String lbl = h.startsWith("100.") ? "Tailscale" : "Wi-Fi (" + h + ")";
                if (tryBioTcp(h, 550, lbl)) {
                    setBioStatus("Connected via " + bioTransportLabel + " — scan finger!", getColor(R.color.status_ok));
                    return;
                }
            }

            // 3. Fallback HTTP proxy even if wifiReachable flag wasn't set yet
            if (!wifiReachable) {
                for (String h : hosts) {
                    String lbl = h.startsWith("100.") ? "Tailscale" : "Wi-Fi (" + h + ")";
                    if (tryBioHttp(h, transport.getPort(), lbl)) {
                        setBioStatus("Connected via " + bioTransportLabel + " — scan finger!", getColor(R.color.status_ok));
                        return;
                    }
                }
            }

            // 4. UDP discovery on LAN
            String discovered = discoverBioLanIp();
            if (discovered != null && tryBioTcp(discovered, 600, "Wi-Fi (" + discovered + ")")) {
                setBioStatus("Connected via " + bioTransportLabel + " — scan finger!", getColor(R.color.status_ok));
                return;
            }

            // 5. USB adb reverse (127.0.0.1) — don't overwrite a Wi-Fi/Tailscale error with "USB failed"
            String prevErr = bioError;
            if (tryBioTcp("127.0.0.1", 200, "USB")) {
                setBioStatus("Connected via USB — scan finger!", getColor(R.color.status_ok));
                return;
            }
            if (prevErr != null) bioError = prevErr;

            // 6. Bluetooth RFCOMM channel 22
            if (tryBioBluetooth()) {
                setBioStatus("Connected via Bluetooth — scan finger!", getColor(R.color.status_ok));
                return;
            }
            if (prevErr != null) bioError = prevErr;

            setBioStatus(bioError != null ? bioError : "PC Bio-Unlock not reachable", getColor(R.color.status_err));
        } finally {
            bioChallengeLatch.countDown();
        }
    }

    private void promptBioFingerprint() {
        if (bioCancelSignal != null) bioCancelSignal.cancel();
        bioCancelSignal = new CancellationSignal();

        if (Build.VERSION.SDK_INT >= 28) {
            BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                    .setTitle("Unlock Librarianist PC")
                    .setSubtitle("Touch fingerprint sensor")
                    .setNegativeButton("Cancel", getMainExecutor(), (d, w) -> setBioStatus("Cancelled", getColor(R.color.text_secondary)))
                    .build();
            prompt.authenticate(bioCancelSignal, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    onBioFingerprintVerified();
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    setBioStatus("Auth: " + errString, getColor(R.color.text_secondary));
                }
            });
        } else {
            @SuppressWarnings("deprecation")
            FingerprintManager fm = (FingerprintManager) getSystemService(FINGERPRINT_SERVICE);
            if (fm == null || !fm.isHardwareDetected() || !fm.hasEnrolledFingerprints()) {
                setBioStatus("No fingerprint enrolled", getColor(R.color.status_err));
                return;
            }
            fm.authenticate(null, bioCancelSignal, 0, new FingerprintManager.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult result) {
                    onBioFingerprintVerified();
                }

                @Override
                public void onAuthenticationError(int errMsgId, CharSequence errString) {
                    setBioStatus("Auth: " + errString, getColor(R.color.text_secondary));
                }
            }, null);
        }
    }

    private void onBioFingerprintVerified() {
        setBioStatus("Fingerprint matched! Unlocking PC...", getColor(R.color.status_warn));
        vibrateShort();
        new Thread(() -> {
            try {
                bioChallengeLatch.await(8, TimeUnit.SECONDS);
                if (bioNonce == null) {
                    setBioStatus(bioError != null ? bioError : "Not connected to PC", getColor(R.color.status_err));
                    return;
                }
                String sig = hmacSha256(hexToBytes(BIO_SECRET_HEX), bioNonce);

                if (bioHttpHost != null) {
                    HttpURLConnection conn = null;
                    try {
                        URL url = new URL("http://" + bioHttpHost + ":" + bioHttpPort + "/bio/auth");
                        conn = (HttpURLConnection) url.openConnection();
                        attachTokenHeader(conn);
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setConnectTimeout(2000);
                        conn.setReadTimeout(4000);
                        conn.setRequestProperty("Content-Type", "application/json");
                        org.json.JSONObject body = new org.json.JSONObject();
                        body.put("nonce", bioNonce);
                        body.put("auth", sig);
                        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                        conn.setFixedLengthStreamingMode(bytes.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(bytes);
                            os.flush();
                        }
                        if (conn.getResponseCode() == 200) {
                            vibrateShort();
                            setBioStatus("PC UNLOCKED! (" + bioTransportLabel + ")", getColor(R.color.status_ok));
                        } else {
                            setBioStatus("PC rejected auth", getColor(R.color.status_err));
                        }
                    } finally {
                        if (conn != null) conn.disconnect();
                    }
                    return;
                }

                if (bioOut == null || bioIn == null) {
                    setBioStatus(bioError != null ? bioError : "Not connected to PC", getColor(R.color.status_err));
                    return;
                }
                bioOut.write(("AUTH:" + sig + "\n").getBytes(StandardCharsets.US_ASCII));
                bioOut.flush();

                BufferedReader reader = new BufferedReader(new InputStreamReader(bioIn, StandardCharsets.US_ASCII));
                String reply = reader.readLine();
                if ("OK".equals(reply)) {
                    vibrateShort();
                    setBioStatus("PC UNLOCKED! (" + bioTransportLabel + ")", getColor(R.color.status_ok));
                } else {
                    setBioStatus("PC rejected auth: " + reply, getColor(R.color.status_err));
                }
            } catch (Exception e) {
                setBioStatus("Unlock error: " + e.getMessage(), getColor(R.color.status_err));
            } finally {
                closeBioActive();
            }
        }).start();
    }

    private static String hmacSha256(byte[] key, String msg) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] raw = mac.doFinal(msg.getBytes(StandardCharsets.US_ASCII));
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Override
    protected void onDestroy() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        if (phoneStateReceiver != null) {
            try {
                unregisterReceiver(phoneStateReceiver);
            } catch (Exception ignored) {
            }
        }
        if (clipboardManager != null) {
            clipboardManager.removePrimaryClipChangedListener(phoneClipListener);
        }
        stopSseStream();
        stopScreenStream();
        closeCamera();
        stopCameraThread();
        transport.getBtClient().close();
        autoPairScheduler.shutdownNow();
        uploadPool.shutdownNow();
        screenExecutor.shutdownNow();
        mjpegExecutor.shutdownNow();
        mouseExecutor.shutdownNow();
        mediaExecutor.shutdownNow();
        inboxExecutor.shutdownNow();
        sseExecutor.shutdownNow();
        clipExecutor.shutdownNow();
        netExecutor.shutdownNow();
        super.onDestroy();
    }
}
