package com.omniplayer.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RecoverableSecurityException;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Main Screen for Mit3'mr Player:
 * - Official AndroidX ComponentActivity with EdgeToEdge.enable(), WindowInsetsCompat, and Predictive Back
 * - Flagship Picture-in-Picture (PiP) with Auto-Enter, Seamless Resize, SourceRectHint & RemoteActions
 * - Hardware-accelerated video SurfaceView + Glassmorphic WebView UI supporting 89+ offline formats & Live M3U IPTV
 */
public class MainActivity extends ComponentActivity implements PlayerService.Listener, SmartSensorManager.Listener {
    static final int REQ_FILES = 11, REQ_FOLDER = 12, REQ_SAVE_LIST = 13, REQ_LOAD_LIST = 14, REQ_SUBS = 15, REQ_VAULT = 16, REQ_RENAME_WRITE = 17, REQ_M3U_LIVE = 18, REQ_PERM = 20;
    static final String PIP_ACT_PREV = "com.omniplayer.app.PIP_PREV";
    static final String PIP_ACT_TOGGLE = "com.omniplayer.app.PIP_TOGGLE";
    static final String PIP_ACT_NEXT = "com.omniplayer.app.PIP_NEXT";
    static MainActivity activeInstance;
    boolean pipReceiverRegistered = false;

    // Pending Scoped Storage rename state (API 29 RecoverableSecurityException / API 30+ createWriteRequest)
    Uri pendingRenameMediaUri;
    String pendingRenameFullName;
    String pendingRenameOldUri;
    String pendingRenameKind;
    int pendingRenameIndex = -1;

    WebView web;
    SurfaceView video;
    FrameLayout root;
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    SharedPreferences prefs;
    AudioManager am;
    int maxMusicVolume = 15;
    volatile int lastVolumeStep = -1;
    volatile float pendingBrightness = 0.6f;
    volatile float pendingSubGain = 1.0f;
    final AtomicBoolean brightnessScheduled = new AtomicBoolean(false);
    final AtomicBoolean volumeScheduled = new AtomicBoolean(false);
    boolean pageReady, statePending;
    boolean serviceBound = false;
    final List<String> pendingCommands = new ArrayList<>();
    final List<Runnable> pendingServiceActions = new ArrayList<>();
    Intent pendingIntent;
    Runnable afterPermission;
    boolean pendingPlayNow = true;
    boolean pickerBusy = false;
    boolean studioBusy = false;
    boolean videoMirrored = false;
    boolean vaultUnlocked = false;
    SmartSensorManager sensorMgr;
    String zoom = "fit"; // fit | fill | stretch | 16:9 | 4:3

    final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            serviceBound = true;
            if (binder instanceof PlayerService.LocalBinder) {
                PlayerService s = ((PlayerService.LocalBinder) binder).getService();
                PlayerService.instance = s;
                onServiceReady();
            }
        }
        @Override
        public void onServiceDisconnected(ComponentName name) {
            serviceBound = false;
        }
    };

    void startAndBindService() {
        Intent svc = new Intent(this, PlayerService.class);
        try { startService(svc); } catch (Exception ignored) {}
        if (!serviceBound) {
            try { bindService(svc, serviceConnection, Context.BIND_AUTO_CREATE); } catch (Exception ignored) {}
        }
    }

    void runWithService(Runnable action) {
        PlayerService s = PlayerService.instance;
        if (s != null) {
            action.run();
        } else {
            pendingServiceActions.add(action);
            startAndBindService();
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        EdgeToEdge.enable(this);
        super.onCreate(b);
        activeInstance = this;
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 28) {
            w.getAttributes().layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            maxMusicVolume = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            lastVolumeStep = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new SurfaceView(this);
        root.addView(video, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, android.view.Gravity.CENTER));
        video.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                PlayerService s = PlayerService.instance;
                if (s != null) {
                    s.setSurfaceView(video);
                    s.setSurface(h.getSurface());
                }
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int wd, int ht) {}
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                PlayerService s = PlayerService.instance;
                if (s != null) s.setSurface(null);
            }
        });

        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setTextZoom(100);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "OPA");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("https".equals(u.getScheme())) { openLink(u.toString()); return true; }
                return !"file".equals(u.getScheme());
            }
            @Override public void onPageFinished(WebView v, String url) { onPage(); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d(PlayerService.TAG, "ui: " + m.message() + " @" + m.lineNumber());
                return true;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            pushInsetsCompat(insets);
            return insets;
        });

        // Register Predictive Back gesture handler (Android 13–16 OnBackPressedDispatcher)
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!pageReady) {
                    moveTaskToBack(true);
                    return;
                }
                web.evaluateJavascript("window.OP&&OP.back?OP.back():false", v -> {
                    if (!"true".equals(v)) moveTaskToBack(true);
                });
            }
        });

        registerPipReceiver();
        startAndBindService();
        sensorMgr = new SmartSensorManager(this, this);
        sensorMgr.configure(prefs.getBoolean("flip_pause", false), prefs.getBoolean("pocket_guard", false));
        pendingIntent = getIntent();
        web.loadUrl("file:///android_asset/ui/index.html");
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (pageReady) handleIntent(i); else pendingIntent = i;
    }

    void onServiceReady() {
        main.post(() -> {
            PlayerService s = PlayerService.instance;
            if (s != null) {
                s.listener = this;
                s.setSurfaceView(video);
                boolean hadPending = !pendingCommands.isEmpty() || !pendingServiceActions.isEmpty();
                if (!pendingServiceActions.isEmpty()) {
                    List<Runnable> actions = new ArrayList<>(pendingServiceActions);
                    pendingServiceActions.clear();
                    for (Runnable r : actions) r.run();
                }
                if (!pendingCommands.isEmpty()) {
                    List<String> cmds = new ArrayList<>(pendingCommands);
                    pendingCommands.clear();
                    for (String c : cmds) run(c);
                }
                if (pageReady) {
                    if (!hadPending) {
                        s.prepareRemembered(prefs.getBoolean("resume", true), prefs.getBoolean("rewind5s", true));
                    }
                    pushState();
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        pickerBusy = false;
        PlayerService s = PlayerService.instance;
        if (s == null || !serviceBound) {
            startAndBindService();
        }
        if (s != null) {
            s.listener = this;
            s.setSurfaceView(video);
        }
        pushState();
    }

    @Override
    protected void onPause() {
        PlayerService s = PlayerService.instance;
        boolean inPip = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode();
        if (s != null) {
            if (!inPip && s.isPlaying() && "video".equals(cur(s)) && !prefs.getBoolean("bgvideo", true)) s.pause();
            s.save();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        if (sensorMgr != null) sensorMgr.release();
        if (pipReceiverRegistered) {
            try { unregisterReceiver(pipReceiver); } catch (Exception ignored) {}
            pipReceiverRegistered = false;
        }
        PlayerService s = PlayerService.instance;
        if (s != null && s.listener == this) { s.listener = null; s.setSurfaceView(null); s.setSurface(null); }
        if (serviceBound) {
            try { unbindService(serviceConnection); } catch (Exception ignored) {}
            serviceBound = false;
        }
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onFlipToPauseTriggered() {
        main.post(() -> {
            PlayerService s = PlayerService.instance;
            if (s != null && s.isPlaying()) {
                s.pause();
                js("OP.toast('flip_paused')");
            }
        });
    }

    @Override
    public void onPocketGuardChanged(boolean covered) {
        main.post(() -> {
            PlayerService s = PlayerService.instance;
            if (s != null && s.isPlaying()) {
                js("OP.pocketGuard(" + covered + ")");
            }
        });
    }

    String cur(PlayerService s) { return s.index >= 0 && s.index < s.list.size() ? s.list.get(s.index).kind : ""; }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        PlayerService s = PlayerService.instance;
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            if (s != null) {
                s.currentVolumeGain = 1.0f;
                if (s.exo != null) s.exo.setVolume(1f);
            }
            lastVolumeStep = -1;
            main.postDelayed(() -> {
                if (am != null) {
                    float v = am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, maxMusicVolume);
                    js(String.format(Locale.US, "window.OP&&OP.syncVol&&OP.syncVol(%.3f)", v));
                }
            }, 30);
        }
        if (s != null) {
            switch (code) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: s.toggle(); return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT: s.next(true); return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: s.prev(); return true;
            }
        }
        return super.onKeyDown(code, e);
    }

    // ---- Flagship Picture-in-Picture (PiP) Support --------------------------

    final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            PlayerService s = PlayerService.instance;
            if (s == null) return;
            switch (intent.getAction()) {
                case PIP_ACT_PREV: s.prev(); break;
                case PIP_ACT_TOGGLE: s.toggle(); break;
                case PIP_ACT_NEXT: s.next(true); break;
            }
            updatePipParams();
        }
    };

    private void registerPipReceiver() {
        if (pipReceiverRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(PIP_ACT_PREV);
        f.addAction(PIP_ACT_TOGGLE);
        f.addAction(PIP_ACT_NEXT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipReceiver, f);
        }
        pipReceiverRegistered = true;
    }

    private PictureInPictureParams buildPipParams() {
        PlayerService s = PlayerService.instance;
        boolean playing = s != null && s.isPlaying();
        boolean videoActive = s != null && ("video".equals(cur(s)) || (s.videoW > 0 && s.videoH > 0));
        int w = (s != null && s.videoW > 0) ? s.videoW : 16;
        int h = (s != null && s.videoH > 0) ? s.videoH : 9;
        // Android requires PiP aspect ratio strictly inside [1/2.39 .. 2.39/1]
        float ratioF = (float) w / Math.max(1, h);
        Rational ratio;
        if (ratioF > 2.35f) ratio = new Rational(235, 100);
        else if (ratioF < 0.43f) ratio = new Rational(43, 100);
        else ratio = new Rational(Math.max(1, w), Math.max(1, h));

        List<RemoteAction> actions = new ArrayList<>();
        PendingIntent piPrev = PendingIntent.getBroadcast(this, 101, new Intent(PIP_ACT_PREV).setPackage(getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent piToggle = PendingIntent.getBroadcast(this, 102, new Intent(PIP_ACT_TOGGLE).setPackage(getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent piNext = PendingIntent.getBroadcast(this, 103, new Intent(PIP_ACT_NEXT).setPackage(getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", "Previous", piPrev));
        actions.add(new RemoteAction(
                Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                playing ? "Pause" : "Play", playing ? "Pause" : "Play", piToggle));
        actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", "Next", piNext));

        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                .setAspectRatio(ratio)
                .setActions(actions);
        Rect rect = new Rect();
        if (video != null && video.getGlobalVisibleRect(rect) && !rect.isEmpty()) {
            builder.setSourceRectHint(rect);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(videoActive && playing);
            builder.setSeamlessResizeEnabled(true);
        }
        return builder.build();
    }

    void updatePipParams() {
        if (Build.VERSION.SDK_INT < 26 || !getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
        try {
            setPictureInPictureParams(buildPipParams());
        } catch (Throwable ignored) {}
    }

    void enterPip() {
        if (Build.VERSION.SDK_INT < 26 || !getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            js("OP.toast('pip_unsupported')");
            return;
        }
        try {
            enterPictureInPictureMode(buildPipParams());
        } catch (Throwable t) {
            Log.w(PlayerService.TAG, "pip", t);
            js("OP.toast('pip_unsupported')");
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Auto-enter PiP on Android 8–11 when user presses Home while watching a playing video (API 31+ uses setAutoEnterEnabled)
        if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31 && !isInPictureInPictureMode() && !pickerBusy) {
            PlayerService s = PlayerService.instance;
            if (s != null && s.isPlaying() && "video".equals(cur(s))) {
                enterPip();
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        js("OP.pip(" + isInPip + ")");
        PlayerService s = PlayerService.instance;
        if (s != null) layoutVideo(s.videoW > 0 ? s.videoW : 1280, s.videoH > 0 ? s.videoH : 720);
    }

    // ---- WebView Bridge <-> App ---------------------------------------------

    void onPage() {
        pageReady = true;
        PlayerService s = PlayerService.instance;
        if (s != null) {
            s.listener = this;
            s.setSurfaceView(video);
            s.prepareRemembered(prefs.getBoolean("resume", true), prefs.getBoolean("rewind5s", true));
        }
        js("OP.boot(" + JSONObject.quote(bootJson().toString()) + ")");
        WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(root);
        if (rootInsets != null) pushInsetsCompat(rootInsets);
        pushState();
        if (pendingIntent != null) { handleIntent(pendingIntent); pendingIntent = null; }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("asked_notify", false)) {
            prefs.edit().putBoolean("asked_notify", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM + 1);
        }
    }

    JSONObject bootJson() {
        JSONObject o = new JSONObject();
        try {
            String lang = prefs.getString("lang", "");
            if (lang.isEmpty()) lang = Locale.getDefault().getLanguage().equals("ar") ? "ar" : "en";
            PlayerService s = PlayerService.instance;
            o.put("version", BuildInfo.VERSION)
                    .put("appName", BuildInfo.NAME)
                    .put("engineDesc", BuildInfo.ENGINE_DESC)
                    .put("lang", lang)
                    .put("theme", prefs.getString("theme", "pharaoh-gold"))
                    .put("prefs", new JSONObject(prefs.getString("uiprefs", "{}")))
                    .put("fx", s != null ? s.fxJson() : new JSONObject())
                    .put("formats", MediaFormats.catalogJson())
                    .put("deviceDecoders", UniversalEngine.countDeviceDecoders())
                    .put("hasAccel", sensorMgr != null && sensorMgr.hasAccelerometer())
                    .put("hasProximity", sensorMgr != null && sensorMgr.hasProximitySensor())
                    .put("vaultHasPin", VaultManager.hasPin(prefs))
                    .put("iptvChannels", M3uParser.loadSavedChannels(getIptvStoreFile()))
                    .put("lowRam", Thumbs.isLowRam(this))
                    .put("volume", am != null ? (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / Math.max(1, maxMusicVolume)) : 50)
                    .put("sdk", Build.VERSION.SDK_INT);
        } catch (Exception ignored) {}
        return o;
    }

    void js(String code) {
        main.post(() -> { if (pageReady) web.evaluateJavascript("try{" + code + "}catch(e){console.log(e)}", null); });
    }

    @Override
    public void onPlayerChanged() {
        if (statePending) return;
        statePending = true;
        main.postDelayed(() -> { statePending = false; pushState(); }, 60);
    }

    void pushState() {
        PlayerService s = PlayerService.instance;
        if (s == null || !pageReady) return;
        boolean videoOn = "video".equals(cur(s)) || (s.videoW > 0 && s.videoH > 0);
        // CRITICAL: Never set SurfaceView to View.INVISIBLE or View.GONE, because Android destroys its underlying Surface!
        video.setVisibility(View.VISIBLE);
        if (videoOn) {
            layoutVideo(s.videoW > 0 ? s.videoW : 1280, s.videoH > 0 ? s.videoH : 720);
        }
        if (s.isPlaying() && videoOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updatePipParams();
        js("OP.state(" + s.state() + ")");
    }

    @Override public void onVideoSize(int w, int h) { main.post(() -> { layoutVideo(w, h); pushState(); }); }
    @Override public void onPlayerError(String title) { js("OP.toast(" + JSONObject.quote("cannot_play|" + title) + ")"); }

    @Override
    public void onAutoSubtitle(String rawText, String filename) {
        JSONArray cues = SubtitleParser.parseToJson(rawText, filename);
        js("OP.subsCues(" + cues + "," + JSONObject.quote(filename) + ")");
    }

    @Override
    public void onEmbeddedSubtitleText(String cueText) {
        js("OP.embeddedSub(" + JSONObject.quote(cueText == null ? "" : cueText) + ")");
    }

    void layoutVideo(int vw, int vh) {
        if (vw <= 0 || vh <= 0) return;
        int W = root.getWidth(), H = root.getHeight();
        if (W == 0 || H == 0) { root.post(() -> layoutVideo(vw, vh)); return; }
        int w = W, h = H;
        float va = "16:9".equals(zoom) ? (16f / 9f) : "4:3".equals(zoom) ? (4f / 3f) : ((float) vw / vh);
        float sa = (float) W / H;
        if ("fit".equals(zoom) || "16:9".equals(zoom) || "4:3".equals(zoom)) {
            if (va > sa) h = Math.round(W / va); else w = Math.round(H * va);
        } else if ("fill".equals(zoom)) {
            if (va > sa) w = Math.round(H * va); else h = Math.round(W / va);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; video.setLayoutParams(lp); }
    }

    void pushInsetsCompat(WindowInsetsCompat in) {
        if (in == null || !pageReady) return;
        float d = getResources().getDisplayMetrics().density;
        Insets i = in.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
        js(String.format(Locale.US, "OP.insets(%.1f,%.1f,%.1f,%.1f)", i.top / d, i.right / d, i.bottom / d, i.left / d));
    }

    void immersive(boolean on) {
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (on) {
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsetsCompat.Type.systemBars());
        } else {
            c.show(WindowInsetsCompat.Type.systemBars());
        }
    }

    void lightBars(boolean light) {
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.setAppearanceLightStatusBars(light);
        c.setAppearanceLightNavigationBars(light);
    }

    // ---- Universal File & Folder Opening ------------------------------------

    void handleIntent(Intent i) {
        if (i == null) return;
        List<Uri> uris = new ArrayList<>();
        String a = i.getAction();
        if (Intent.ACTION_VIEW.equals(a) && i.getData() != null) uris.add(i.getData());
        else if (Intent.ACTION_SEND.equals(a)) { Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM); if (u != null) uris.add(u); }
        else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) { ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) uris.addAll(l); }
        if (uris.isEmpty()) return;
        i.setAction(Intent.ACTION_MAIN);
        openUris(uris, true, false);
    }

    static final class FolderQueue {
        final List<PlayerService.Item> items;
        final int startIndex;
        FolderQueue(List<PlayerService.Item> items, int startIndex) {
            this.items = items;
            this.startIndex = startIndex;
        }
    }

    /**
     * Scans a local directory for sibling media files of the same kind (video or audio),
     * sorted in natural alphanumeric order, and returns the queue + index of the clicked file.
     */
    static FolderQueue buildFileFolderQueue(File targetFile, String targetKind) {
        List<PlayerService.Item> out = new ArrayList<>();
        if (targetFile == null) return new FolderQueue(out, 0);
        File parent = targetFile.getParentFile();
        if (parent == null || !parent.isDirectory()) return new FolderQueue(out, 0);
        File[] files = parent.listFiles();
        if (files == null || files.length == 0) return new FolderQueue(out, 0);
        List<File> matching = new ArrayList<>();
        boolean wantVideo = "video".equals(targetKind);
        for (File f : files) {
            if (!f.isFile()) continue;
            String ext = MediaFormats.ext(f.getName());
            boolean isMatch = wantVideo ? MediaFormats.isVideoExt(ext) : MediaFormats.isAudioExt(ext);
            if (isMatch || f.getName().equals(targetFile.getName())) {
                matching.add(f);
            }
        }
        matching.sort((a, b) -> PlayerService.compareNatural(a.getName(), b.getName()));
        int startIdx = 0;
        for (int i = 0; i < matching.size(); i++) {
            File f = matching.get(i);
            if (f.getName().equals(targetFile.getName())) startIdx = i;
            out.add(new PlayerService.Item(f.toURI().toString(), MediaFormats.stripExt(f.getName()), targetKind));
        }
        return new FolderQueue(out, startIdx);
    }

    /**
     * Discovers sibling media files in the same folder when opening a single video or audio file,
     * so playback automatically continues to the next file in that folder when the current clip finishes.
     */
    FolderQueue resolveSameFolderQueue(Uri targetUri, String targetName, String targetKind) {
        if ("file".equals(targetUri.getScheme()) && targetUri.getPath() != null) {
            return buildFileFolderQueue(new File(targetUri.getPath()), targetKind);
        }
        boolean vid = "video".equals(targetKind);
        String perm = Build.VERSION.SDK_INT >= 33
                ? (vid ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_MEDIA_AUDIO)
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        Uri base = vid ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String folderCol = Build.VERSION.SDK_INT >= 29 ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
        String folderVal = null;

        // 1. Try direct MediaStore lookup if URI is already a MediaStore content URI
        if ("media".equals(targetUri.getAuthority())) {
            try (Cursor c = getContentResolver().query(targetUri, new String[]{folderCol}, null, null, null)) {
                if (c != null && c.moveToFirst()) folderVal = c.getString(0);
            } catch (Exception ignored) {}
        }

        // 2. Try decoding folder path from SAF ExternalStorage document ID (e.g. primary:Movies/Clips/ep1.mp4)
        if (folderVal == null && Build.VERSION.SDK_INT >= 29 && "com.android.externalstorage.documents".equals(targetUri.getAuthority())) {
            try {
                String docId = DocumentsContract.getDocumentId(targetUri);
                if (docId != null && docId.contains(":")) {
                    String rel = docId.substring(docId.indexOf(':') + 1);
                    int slash = rel.lastIndexOf('/');
                    folderVal = slash >= 0 ? rel.substring(0, slash + 1) : "";
                }
            } catch (Exception ignored) {}
        }

        // 3. Fallback: locate folder by matching DISPLAY_NAME in MediaStore
        if (folderVal == null && targetName != null && !targetName.isEmpty()) {
            try (Cursor c = getContentResolver().query(base, new String[]{folderCol},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{targetName}, null)) {
                if (c != null && c.moveToFirst()) folderVal = c.getString(0);
            } catch (Exception ignored) {}
        }

        if (folderVal == null) return null;
        if (Build.VERSION.SDK_INT < 29) {
            int k = folderVal.lastIndexOf('/');
            if (k <= 0) return null;
            folderVal = folderVal.substring(0, k + 1);
        }

        List<String[]> rows = new ArrayList<>();
        String sel = Build.VERSION.SDK_INT >= 29
                ? MediaStore.MediaColumns.RELATIVE_PATH + "=?"
                : MediaStore.MediaColumns.DATA + " LIKE ?";
        String[] selArgs = new String[]{ Build.VERSION.SDK_INT >= 29 ? folderVal : (folderVal + "%") };
        try (Cursor c = getContentResolver().query(base,
                new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.TITLE, folderCol},
                sel, selArgs, null)) {
            while (c != null && c.moveToNext()) {
                if (Build.VERSION.SDK_INT < 29) {
                    String dataPath = c.getString(3);
                    if (dataPath == null) continue;
                    int slash = dataPath.lastIndexOf('/');
                    if (slash <= 0 || !dataPath.substring(0, slash + 1).equals(folderVal)) continue;
                }
                long id = c.getLong(0);
                String dName = c.getString(1);
                String title = c.getString(2);
                if (dName == null) dName = title != null ? title : "";
                String uriStr = ContentUris.withAppendedId(base, id).toString();
                String cleanTitle = (title != null && !title.isEmpty()) ? title : MediaFormats.stripExt(dName);
                rows.add(new String[]{uriStr, dName, cleanTitle});
            }
        } catch (Exception e) {
            return null;
        }
        if (rows.size() <= 1) return null;
        rows.sort((a, b) -> PlayerService.compareNatural(a[1], b[1]));
        List<PlayerService.Item> items = new ArrayList<>();
        int startIdx = -1;
        String targetUriStr = targetUri.toString();
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            if (r[0].equals(targetUriStr) || (targetName != null && targetName.equalsIgnoreCase(r[1]))) {
                startIdx = i;
            }
            items.add(new PlayerService.Item(r[0], r[2], targetKind));
        }
        if (startIdx < 0) {
            // Keep the exact clicked URI included in the folder queue
            PlayerService.Item clicked = new PlayerService.Item(targetUriStr, MediaFormats.stripExt(targetName), targetKind);
            items.add(0, clicked);
            startIdx = 0;
        }
        return new FolderQueue(items, startIdx);
    }

    void openUris(List<Uri> uris, boolean playNow, boolean persist) {
        io.execute(() -> {
            List<PlayerService.Item> items = new ArrayList<>();
            int startIndex = 0;
            boolean replacedFolder = false;
            for (Uri u : uris) {
                if (persist) {
                    try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
                }
                String name = displayName(u);
                String ext = MediaFormats.ext(name);
                if ("m3u".equals(ext) || "m3u8".equals(ext) || "pls".equals(ext)) {
                    loadPlaylist(u);
                    return;
                }
                String kind = MediaFormats.detectKind(getContentResolver(), u, name);
                if (kind == null) kind = "video"; // Universal fallback: let the engine try to demux any selected file
                items.add(new PlayerService.Item(u.toString(), MediaFormats.stripExt(name), kind));
            }
            // When opening a single file to play now, auto-load sibling files from the same folder so auto-next works seamlessly
            if (playNow && uris.size() == 1 && items.size() == 1) {
                Uri singleUri = uris.get(0);
                String singleName = displayName(singleUri);
                FolderQueue fq = resolveSameFolderQueue(singleUri, singleName, items.get(0).kind);
                if (fq != null && fq.items.size() > 1) {
                    items = fq.items;
                    startIndex = fq.startIndex;
                    replacedFolder = true;
                }
            }
            final List<PlayerService.Item> finalItems = items;
            final int finalStart = startIndex;
            final boolean useReplace = playNow && (replacedFolder || finalItems.size() > 1);
            main.post(() -> {
                if (finalItems.isEmpty()) { js("OP.toast('nothing_to_play')"); return; }
                runWithService(() -> {
                    PlayerService s = PlayerService.instance;
                    if (s == null) return;
                    if (useReplace) s.replace(finalItems, finalStart);
                    else s.add(finalItems, playNow);
                    js("OP.added(" + finalItems.size() + ")");
                });
            });
        });
    }

    String displayName(Uri u) {
        if ("content".equals(u.getScheme())) {
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
            } catch (Exception ignored) {}
        }
        String p = u.getLastPathSegment();
        if (p == null) return u.toString();
        int k = p.lastIndexOf('/');
        return k >= 0 ? p.substring(k + 1) : p;
    }

    void pickFiles() {
        // Allow picking ANY file (*/*) so non-standard extensions (.mkv, .ape, .rmvb, .ac3, .dts, .dsf, .wv, .ts, .m2ts) are never grayed out!
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        start(i, REQ_FILES);
    }

    void pickFolder() { start(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER); }

    void start(Intent i, int code) {
        if (pickerBusy) return;
        pickerBusy = true;
        try {
            startActivityForResult(i, code);
        } catch (Exception e) {
            pickerBusy = false;
            js("OP.toast('no_picker')");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        pickerBusy = false;
        if (req == REQ_RENAME_WRITE) {
            if (res == RESULT_OK) {
                completePendingMediaStoreRename();
            } else {
                clearPendingRename();
                js("OP.toast('rename_cancelled')");
            }
            return;
        }
        if (res != RESULT_OK || data == null) return;
        switch (req) {
            case REQ_FILES: {
                List<Uri> l = new ArrayList<>();
                ClipData cd = data.getClipData();
                if (cd != null) for (int k = 0; k < cd.getItemCount(); k++) l.add(cd.getItemAt(k).getUri());
                else if (data.getData() != null) l.add(data.getData());
                openUris(l, pendingPlayNow, true);
                break;
            }
            case REQ_FOLDER: {
                Uri tree = data.getData();
                if (tree == null) return;
                try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
                io.execute(() -> {
                    List<Uri> l = new ArrayList<>();
                    walk(tree, DocumentsContract.getTreeDocumentId(tree), l, 0);
                    main.post(() -> { if (l.isEmpty()) js("OP.toast('nothing_to_play')"); else openUris(l, pendingPlayNow, false); });
                });
                break;
            }
            case REQ_SAVE_LIST: savePlaylist(data.getData()); break;
            case REQ_LOAD_LIST: loadPlaylist(data.getData()); break;
            case REQ_SUBS: loadSubs(data.getData()); break;
            case REQ_VAULT: importToVault(data.getData()); break;
            case REQ_M3U_LIVE: loadM3uLiveFile(data.getData()); break;
        }
    }

    // ---- Live IPTV M3U / M3U8 Channels Loader -------------------------------

    File getIptvStoreFile() {
        return new File(getFilesDir(), "iptv_channels.json");
    }

    boolean hasNetworkConnection() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    void loadM3uLiveFile(Uri from) {
        if (from == null) return;
        io.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(from)) {
                if (in == null) throw new Exception("no stream");
                byte[] bytes = SubtitleParser.readStream(in, 10 << 20);
                String text = new String(bytes, StandardCharsets.UTF_8);
                List<M3uParser.Channel> channels = M3uParser.parse(text);
                if (channels.isEmpty()) {
                    js("OP.toast('m3u_empty')");
                    return;
                }
                File store = getIptvStoreFile();
                M3uParser.saveChannels(store, channels);
                if (!store.exists() || store.length() == 0) throw new Exception("verify failed");
                js("OP.iptvChannels(" + M3uParser.toJsonArray(channels) + ")");
                js("OP.toast(" + JSONObject.quote("m3u_loaded|" + channels.size()) + ")");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "loadM3uLiveFile", e);
                js("OP.toast('m3u_failed')");
            }
        });
    }

    void loadM3uLiveUrl(String urlStr) {
        if (urlStr == null) return;
        final String clean = urlStr.trim();
        if (!clean.toLowerCase(Locale.US).startsWith("http://") && !clean.toLowerCase(Locale.US).startsWith("https://")) {
            js("OP.toast('m3u_url_invalid')");
            return;
        }
        if (!hasNetworkConnection()) {
            js("OP.toast('m3u_no_internet')");
            return;
        }
        js("OP.toast('m3u_loading')");
        io.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(clean);
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(12_000);
                conn.setReadTimeout(15_000);
                conn.setRequestProperty("User-Agent", "Mit3mrPlayer/" + BuildInfo.VERSION + " (Android)");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[16384];
                    int r, total = 0;
                    while ((r = in.read(buf)) > 0) {
                        total += r;
                        if (total > (10 << 20)) break; // 10 MB safety cap
                        bos.write(buf, 0, r);
                    }
                }
                String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                List<M3uParser.Channel> channels = M3uParser.parse(text);
                if (channels.isEmpty()) {
                    js("OP.toast('m3u_empty')");
                    return;
                }
                File store = getIptvStoreFile();
                M3uParser.saveChannels(store, channels);
                if (!store.exists() || store.length() == 0) throw new Exception("verify failed");
                js("OP.iptvChannels(" + M3uParser.toJsonArray(channels) + ")");
                js("OP.toast(" + JSONObject.quote("m3u_loaded|" + channels.size()) + ")");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "loadM3uLiveUrl", e);
                js("OP.toast('m3u_url_failed')");
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    void clearM3uLiveChannels() {
        File store = getIptvStoreFile();
        if (store.exists()) {
            //noinspection ResultOfMethodCallIgnored
            store.delete();
        }
        js("OP.iptvChannels([])");
        js("OP.toast('m3u_cleared')");
    }

    void walk(Uri tree, String docId, List<Uri> out, int depth) {
        if (depth > 8 || out.size() > 8000) return;
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        List<String[]> found = new ArrayList<>();
        try (Cursor c = getContentResolver().query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) found.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        } catch (Exception e) { return; }
        found.sort((x, y) -> String.CASE_INSENSITIVE_ORDER.compare(x[1] == null ? "" : x[1], y[1] == null ? "" : y[1]));
        for (String[] f : found) {
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(f[2])) {
                walk(tree, f[0], out, depth + 1);
            } else {
                String n = f[1] == null ? "" : f[1], t = f[2] == null ? "" : f[2], e = MediaFormats.ext(n);
                boolean media = t.startsWith("audio/") || t.startsWith("video/")
                        || MediaFormats.isAudioExt(e) || MediaFormats.isVideoExt(e);
                if (media) out.add(DocumentsContract.buildDocumentUriUsingTree(tree, f[0]));
            }
        }
    }

    // ---- Offline Media Library Scanner --------------------------------------

    void library(String kind) {
        String perm = Build.VERSION.SDK_INT >= 33
                ? ("video".equals(kind) ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_MEDIA_AUDIO)
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            afterPermission = () -> library(kind);
            String[] ask = Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO}
                    : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
            requestPermissions(ask, REQ_PERM);
            return;
        }
        io.execute(() -> {
            JSONArray a = new JSONArray();
            boolean vid = "video".equals(kind);
            Uri base = vid ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            List<String> cols = new ArrayList<>();
            cols.add(MediaStore.MediaColumns._ID);
            cols.add(MediaStore.MediaColumns.DISPLAY_NAME);
            cols.add(MediaStore.MediaColumns.TITLE);
            cols.add(MediaStore.MediaColumns.DURATION);
            cols.add(MediaStore.MediaColumns.DATE_ADDED);
            cols.add(MediaStore.MediaColumns.SIZE);
            if (!vid) {
                cols.add(MediaStore.Audio.AudioColumns.ARTIST);
                cols.add(MediaStore.Audio.AudioColumns.ALBUM);
            }
            cols.add(Build.VERSION.SDK_INT >= 29 ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA);
            // Include all audio files > 5 seconds so voice notes, FLAC, OPUS, WAV, etc. are never hidden
            String sel = vid ? null : MediaStore.Audio.AudioColumns.IS_MUSIC + "!=0 OR " + MediaStore.MediaColumns.DURATION + ">5000";
            try (Cursor c = getContentResolver().query(base, cols.toArray(new String[0]), sel, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                while (c != null && c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1), title = c.getString(2);
                    if (title == null || title.isEmpty()) title = MediaFormats.stripExt(name == null ? "?" : name);
                    String folder = c.getString(c.getColumnCount() - 1);
                    if (folder != null) {
                        if (Build.VERSION.SDK_INT < 29) { int k = folder.lastIndexOf('/'); folder = k > 0 ? folder.substring(0, k) : folder; }
                        folder = folder.replaceAll("/+$", "");
                        int k = folder.lastIndexOf('/');
                        folder = k >= 0 ? folder.substring(k + 1) : folder;
                    }
                    String badge = MediaFormats.badgeFor(name != null ? name : title, vid ? "video" : "audio");
                    JSONObject o = new JSONObject()
                            .put("uri", ContentUris.withAppendedId(base, id).toString())
                            .put("title", title)
                            .put("dur", c.getLong(3))
                            .put("added", c.getLong(4))
                            .put("size", c.getLong(5))
                            .put("kind", vid ? "video" : "audio")
                            .put("badge", badge)
                            .put("lossless", MediaFormats.isLossless(name != null ? name : ""))
                            .put("folder", folder == null ? "" : folder);
                    if (!vid) {
                        String ar = c.getString(6);
                        o.put("artist", ar == null || "<unknown>".equals(ar) ? "" : ar)
                         .put("album", c.getString(7) == null ? "" : c.getString(7));
                    }
                    a.put(o);
                }
            } catch (Exception e) { Log.w(PlayerService.TAG, "library", e); }
            js("OP.library(" + JSONObject.quote(kind) + "," + a + ")");
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req != REQ_PERM) return;
        boolean any = false;
        for (int x : r) any |= x == PackageManager.PERMISSION_GRANTED;
        Runnable next = afterPermission;
        afterPermission = null;
        if (any && next != null) next.run();
        else if (!any) js("OP.permissionDenied()");
    }

    // ---- Playlists (.m3u / .m3u8 / .pls) ------------------------------------

    void savePlaylist(Uri to) {
        PlayerService s = PlayerService.instance;
        if (to == null || s == null || s.list.isEmpty()) {
            js("OP.toast('list_empty|0')");
            return;
        }
        final int count = s.list.size();
        StringBuilder sb = new StringBuilder("#EXTM3U\n");
        for (PlayerService.Item it : s.list) {
            sb.append("#EXTINF:-1,").append(it.title.replace('\n', ' ')).append('\n').append(it.uri).append('\n');
        }
        final byte[] payload = sb.toString().getBytes(StandardCharsets.UTF_8);
        io.execute(() -> {
            try (OutputStream os = getContentResolver().openOutputStream(to, "wt")) {
                if (os == null || payload.length < 8) throw new Exception("no stream");
                os.write(payload);
                os.flush();
                // Verify the saved file can be reopened and is non-empty before reporting success
                try (InputStream verifyIn = getContentResolver().openInputStream(to)) {
                    if (verifyIn == null || verifyIn.read() < 0) throw new Exception("verification failed");
                }
                js("OP.toast(" + JSONObject.quote("list_saved|" + count) + ")");
            } catch (Exception e) {
                js("OP.toast('list_save_failed')");
            }
        });
    }

    void loadPlaylist(Uri from) {
        if (from == null) return;
        io.execute(() -> {
            List<PlayerService.Item> items = new ArrayList<>();
            int skipped = 0;
            try (InputStream in = getContentResolver().openInputStream(from)) {
                if (in == null) throw new Exception("no stream");
                BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line, title = null;
                while ((line = br.readLine()) != null) {
                    line = line.replace("\uFEFF", "").trim();
                    if (line.isEmpty()) continue;
                    if (line.startsWith("#EXTINF")) {
                        int k = line.indexOf(',');
                        title = k >= 0 ? line.substring(k + 1).trim() : null;
                        continue;
                    }
                    if (line.startsWith("#") || line.startsWith("[playlist]")) continue;
                    if (line.toLowerCase(Locale.US).startsWith("file") && line.contains("=")) {
                        line = line.substring(line.indexOf('=') + 1).trim();
                    }
                    Uri u;
                    if (line.startsWith("content://") || line.startsWith("https://") || line.startsWith("http://") || line.startsWith("file://")) {
                        u = Uri.parse(line);
                    } else if (line.startsWith("/")) {
                        u = Uri.fromFile(new File(line));
                    } else {
                        skipped++;
                        title = null;
                        continue;
                    }
                    String disp = displayName(u);
                    String name = title != null && !title.isEmpty() ? title : MediaFormats.stripExt(disp);
                    String kind = MediaFormats.detectKind(getContentResolver(), u, disp);
                    items.add(new PlayerService.Item(u.toString(), name, kind == null ? "audio" : kind));
                    title = null;
                }
            } catch (Exception e) { js("OP.toast('list_load_failed')"); return; }
            final int sk = skipped;
            main.post(() -> {
                if (items.isEmpty()) { js("OP.toast('list_empty|" + sk + "')"); return; }
                runWithService(() -> {
                    PlayerService s = PlayerService.instance;
                    if (s == null) return;
                    s.replace(items, 0);
                    js("OP.toast(" + JSONObject.quote("list_loaded|" + items.size() + "|" + sk) + ")");
                });
            });
        });
    }

    // ---- Universal Subtitles & Lyrics Loader --------------------------------

    void loadSubs(Uri u) {
        if (u == null) return;
        io.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) throw new Exception("no stream");
                byte[] b = SubtitleParser.readStream(in, 8 << 20);
                String t = SubtitleParser.decodeBytes(b);
                String name = displayName(u);
                JSONArray cues = SubtitleParser.parseToJson(t, name);
                js("OP.subsCues(" + cues + "," + JSONObject.quote(name) + ")");
            } catch (Exception e) { js("OP.toast('subs_failed')"); }
        });
    }

    void inspectCurrentMedia() {
        inspectItemLocation(-1);
    }

    void inspectItemLocation(int itemIndex) {
        PlayerService s = PlayerService.instance;
        if (s == null || s.list.isEmpty()) return;
        int idx = (itemIndex >= 0 && itemIndex < s.list.size()) ? itemIndex : s.index;
        if (idx < 0 || idx >= s.list.size()) return;
        PlayerService.Item cur = s.list.get(idx);
        boolean isActive = (idx == s.index);
        final JSONObject baseInfo = UniversalEngine.inspectLiveMediaInfo(
                this, isActive ? s.exo : null, cur.uri, cur.title, cur.kind, s.decoderMode,
                isActive ? s.activeVideoDecoder : "", isActive ? s.activeAudioDecoder : "");
        io.execute(() -> {
            MediaFileManager.LocationInfo loc = MediaFileManager.resolveLocation(this, cur.uri, cur.title, cur.kind);
            try {
                baseInfo.put("itemIndex", idx);
                baseInfo.put("title", cur.title);
                baseInfo.put("kind", cur.kind);
                baseInfo.put("location", loc.toJson());
                if (!baseInfo.has("fileSize") && loc.sizeBytes > 0) {
                    baseInfo.put("fileSize", MediaFileManager.formatBytes(loc.sizeBytes));
                }
            } catch (Exception ignored) {}
            js("OP.mediaInfo(" + baseInfo + ")");
        });
    }

    void shareMedia(int itemIndex) {
        PlayerService s = PlayerService.instance;
        if (s == null || s.list.isEmpty()) { js("OP.toast('media_share_failed')"); return; }
        int idx = (itemIndex >= 0 && itemIndex < s.list.size()) ? itemIndex : s.index;
        if (idx < 0 || idx >= s.list.size()) { js("OP.toast('media_share_failed')"); return; }
        final PlayerService.Item item = s.list.get(idx);
        io.execute(() -> {
            try {
                Uri rawUri = Uri.parse(item.uri);
                Uri shareUri = rawUri;
                String name = displayName(rawUri);
                if ("file".equals(rawUri.getScheme()) && rawUri.getPath() != null) {
                    File f = new File(rawUri.getPath());
                    if (!f.exists() || !f.isFile()) throw new Exception("file missing");
                    shareUri = MediaFileProvider.registerFileForShare(f);
                    name = f.getName();
                } else {
                    // Verify stream is genuinely readable before opening Android share chooser
                    try (InputStream testIn = getContentResolver().openInputStream(rawUri)) {
                        if (testIn == null) throw new Exception("unreadable");
                    }
                }
                if (shareUri == null) throw new Exception("no share uri");
                final Uri finalShareUri = shareUri;
                final String mime = MediaFileManager.resolveMimeType(this, finalShareUri, name, item.kind);
                final String title = item.title != null && !item.title.isEmpty() ? item.title : name;
                main.post(() -> {
                    try {
                        Intent sendIntent = new Intent(Intent.ACTION_SEND);
                        sendIntent.setType(mime);
                        sendIntent.putExtra(Intent.EXTRA_STREAM, finalShareUri);
                        sendIntent.putExtra(Intent.EXTRA_SUBJECT, title);
                        sendIntent.setClipData(ClipData.newRawUri(title, finalShareUri));
                        sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(sendIntent, title));
                    } catch (Exception e) {
                        Log.w(PlayerService.TAG, "shareMedia chooser", e);
                        js("OP.toast('media_share_failed')");
                    }
                });
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "shareMedia", e);
                js("OP.toast('media_share_failed')");
            }
        });
    }

    void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Mit3'mr Player Path", text));
                js("OP.toast('path_copied')");
            }
        } catch (Exception ignored) {}
    }

    void clearPendingRename() {
        pendingRenameMediaUri = null;
        pendingRenameFullName = null;
        pendingRenameOldUri = null;
        pendingRenameKind = null;
        pendingRenameIndex = -1;
        studioBusy = false;
    }

    void renameMedia(int itemIndex, String requestedNewName) {
        if (studioBusy) return;
        PlayerService s = PlayerService.instance;
        if (s == null || s.list.isEmpty()) return;
        int idx = (itemIndex >= 0 && itemIndex < s.list.size()) ? itemIndex : s.index;
        if (idx < 0 || idx >= s.list.size()) return;
        final PlayerService.Item item = s.list.get(idx);
        final String oldUriStr = item.uri;
        final String kind = item.kind;
        studioBusy = true;

        io.execute(() -> {
            try {
                MediaFileManager.LocationInfo loc = MediaFileManager.resolveLocation(this, oldUriStr, item.title, kind);
                String newFullName = MediaFileManager.buildSanitizedFilename(loc.fileName, requestedNewName);
                if (newFullName == null) {
                    studioBusy = false;
                    js("OP.toast('rename_invalid')");
                    return;
                }
                if (newFullName.equals(loc.fileName)) {
                    studioBusy = false;
                    js("OP.toast(" + JSONObject.quote("rename_saved|" + newFullName) + ")");
                    return;
                }

                Uri rawUri = Uri.parse(oldUriStr);
                // Case 1: Direct local file:// rename on disk
                if ("file".equals(rawUri.getScheme()) && rawUri.getPath() != null) {
                    File oldFile = new File(rawUri.getPath());
                    File renamed = MediaFileManager.renameLocalFile(oldFile, newFullName);
                    MediaScannerConnection.scanFile(this,
                            new String[]{oldFile.getAbsolutePath(), renamed.getAbsolutePath()}, null, null);
                    finishRenameSuccess(idx, oldUriStr, renamed.toURI().toString(), newFullName, kind);
                    return;
                }

                // Case 2: MediaStore content:// URI (including SAF files matched in MediaStore)
                Uri msUri = !loc.mediaStoreUri.isEmpty() ? Uri.parse(loc.mediaStoreUri)
                        : ("media".equals(rawUri.getAuthority()) ? rawUri : null);
                if (msUri != null) {
                    attemptMediaStoreRename(idx, oldUriStr, msUri, newFullName, kind, true);
                    return;
                }

                // Case 3: SAF DocumentsContract rename (when file is outside MediaStore)
                if ("content".equals(rawUri.getScheme()) && DocumentsContract.isDocumentUri(this, rawUri)) {
                    Uri renamedUri = DocumentsContract.renameDocument(getContentResolver(), rawUri, newFullName);
                    if (renamedUri == null) throw new Exception("SAF rename returned null");
                    String verifiedName = displayName(renamedUri);
                    if (verifiedName == null || verifiedName.isEmpty()) throw new Exception("SAF verify failed");
                    finishRenameSuccess(idx, oldUriStr, renamedUri.toString(), verifiedName, kind);
                    return;
                }

                throw new Exception("Unsupported URI for rename");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "renameMedia", e);
                clearPendingRename();
                js("OP.toast('rename_failed')");
            }
        });
    }

    private void attemptMediaStoreRename(int idx, String oldUriStr, Uri msUri, String newFullName, String kind, boolean allowPrompt) {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, newFullName);
            cv.put(MediaStore.MediaColumns.TITLE, MediaFormats.stripExt(newFullName));
            int updated = getContentResolver().update(msUri, cv, null, null);
            if (updated <= 0) throw new Exception("MediaStore update returned 0 rows");
            // Verify the renamed DISPLAY_NAME actually persisted on disk/MediaStore
            String verifiedName = displayName(msUri);
            if (verifiedName == null || verifiedName.isEmpty()) throw new Exception("Verify failed");
            finishRenameSuccess(idx, oldUriStr, msUri.toString(), verifiedName, kind);
        } catch (SecurityException se) {
            if (!allowPrompt) {
                clearPendingRename();
                js("OP.toast('rename_permission_denied')");
                return;
            }
            // Android 11+ (API 30+): request system write approval for this exact file
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    PendingIntent pi = MediaStore.createWriteRequest(
                            getContentResolver(), java.util.Collections.singletonList(msUri));
                    pendingRenameMediaUri = msUri;
                    pendingRenameFullName = newFullName;
                    pendingRenameOldUri = oldUriStr;
                    pendingRenameKind = kind;
                    pendingRenameIndex = idx;
                    main.post(() -> {
                        try {
                            startIntentSenderForResult(pi.getIntentSender(), REQ_RENAME_WRITE, null, 0, 0, 0);
                        } catch (Exception ex) {
                            clearPendingRename();
                            js("OP.toast('rename_failed')");
                        }
                    });
                    return;
                } catch (Exception ex) {
                    Log.w(PlayerService.TAG, "createWriteRequest", ex);
                }
            }
            // Android 10 (API 29): RecoverableSecurityException approval dialog
            if (Build.VERSION.SDK_INT >= 29 && se instanceof RecoverableSecurityException) {
                RecoverableSecurityException rse = (RecoverableSecurityException) se;
                pendingRenameMediaUri = msUri;
                pendingRenameFullName = newFullName;
                pendingRenameOldUri = oldUriStr;
                pendingRenameKind = kind;
                pendingRenameIndex = idx;
                main.post(() -> {
                    try {
                        startIntentSenderForResult(
                                rse.getUserAction().getActionIntent().getIntentSender(),
                                REQ_RENAME_WRITE, null, 0, 0, 0);
                    } catch (Exception ex) {
                        clearPendingRename();
                        js("OP.toast('rename_failed')");
                    }
                });
                return;
            }
            clearPendingRename();
            js("OP.toast('rename_permission_denied')");
        } catch (Exception e) {
            Log.w(PlayerService.TAG, "attemptMediaStoreRename", e);
            clearPendingRename();
            js("OP.toast('rename_failed')");
        }
    }

    private void completePendingMediaStoreRename() {
        final Uri msUri = pendingRenameMediaUri;
        final String fullName = pendingRenameFullName;
        final String oldUri = pendingRenameOldUri;
        final String kind = pendingRenameKind;
        final int idx = pendingRenameIndex;
        if (msUri == null || fullName == null) {
            clearPendingRename();
            return;
        }
        io.execute(() -> attemptMediaStoreRename(idx, oldUri, msUri, fullName, kind, false));
    }

    private void finishRenameSuccess(int idx, String oldUriStr, String newUriStr, String newFullName, String kind) {
        final String newTitle = MediaFormats.stripExt(newFullName);
        main.post(() -> {
            clearPendingRename();
            PlayerService s = PlayerService.instance;
            if (s != null) {
                for (int k = 0; k < s.list.size(); k++) {
                    PlayerService.Item it = s.list.get(k);
                    if (k == idx || it.uri.equals(oldUriStr)) {
                        it.title = newTitle;
                        if (newUriStr != null && !newUriStr.isEmpty()) it.uri = newUriStr;
                        it.badge = MediaFormats.badgeFor(newFullName, it.kind);
                    }
                }
                s.updateSession();
                s.save();
                s.changed();
            }
            // Refresh library listing so the new filename appears immediately
            library("video".equals(kind) ? "video" : "audio");
            js("OP.toast(" + JSONObject.quote("rename_saved|" + newFullName) + ")");
        });
    }

    // ---- Phase 2: Video Studio (Snapshots & Lossless A-B Clip Exporter) -----

    void captureCurrentSnapshot() {
        if (studioBusy) return;
        PlayerService s = PlayerService.instance;
        if (s == null || s.index < 0 || s.index >= s.list.size()) return;
        final PlayerService.Item cur = s.list.get(s.index);
        final long posMs = s.position();
        studioBusy = true;
        io.execute(() -> {
            try {
                String savedPath = VideoStudio.captureSnapshot(this, cur.uri, cur.title, posMs);
                js("OP.toast(" + JSONObject.quote("snapshot_saved|" + savedPath) + ")");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "snapshot", e);
                js("OP.toast('snapshot_failed')");
            } finally {
                studioBusy = false;
            }
        });
    }

    void exportCurrentAbClip() {
        if (studioBusy) return;
        PlayerService s = PlayerService.instance;
        if (s == null || s.index < 0 || s.index >= s.list.size()) return;
        if (!VideoStudio.validateClipRange(s.loopA, s.loopB, s.duration())) {
            js("OP.toast('ab_required')");
            return;
        }
        final PlayerService.Item cur = s.list.get(s.index);
        final long startMs = s.loopA;
        final long endMs = s.loopB;
        studioBusy = true;
        js("OP.toast('clip_exporting')");
        io.execute(() -> {
            try {
                String savedPath = VideoStudio.exportAbClip(this, cur.uri, cur.title, cur.kind, startMs, endMs);
                js("OP.toast(" + JSONObject.quote("clip_saved|" + savedPath) + ")");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "exportClip", e);
                js("OP.toast('clip_failed')");
            } finally {
                studioBusy = false;
            }
        });
    }

    void toggleMirrorVideo() {
        videoMirrored = !videoMirrored;
        video.setScaleX(videoMirrored ? -1f : 1f);
        js("OP.toast(" + JSONObject.quote(videoMirrored ? "mirror_on" : "mirror_off") + ")");
    }

    // ---- Phase 4: Pharaonic Secret Media Vault ------------------------------

    void importToVault(Uri u) {
        if (u == null || !vaultUnlocked) return;
        io.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) throw new Exception("no stream");
                String name = displayName(u);
                String kind = MediaFormats.detectKind(getContentResolver(), u, name);
                if (kind == null) kind = "video";
                VaultManager.importStreamToVault(VaultManager.getVaultDir(this), in, name, kind);
                JSONArray items = VaultManager.listItems(VaultManager.getVaultDir(this));
                js("OP.vaultData(" + items + ",true)");
                js("OP.toast('vault_imported')");
            } catch (Exception e) {
                Log.w(PlayerService.TAG, "vaultImport", e);
                js("OP.toast('vault_failed')");
            }
        });
    }

    void openLink(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
    }

    void openPlayStoreApp() {
        String pkg = getPackageName();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            openLink("https://play.google.com/store/apps/details?id=" + pkg);
        }
    }

    void openDeveloperPage() {
        String devUrl = "https://play.google.com/store/apps/dev?id=6839550047456072292";
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(devUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {}
    }

    void shareApp() {
        String pkg = getPackageName();
        boolean isAr = "ar".equals(prefs.getString("lang", "ar"));
        String text = isAr
                ? "جرّب تطبيق " + BuildInfo.NAME + " — مشغل الصوت والفيديو الشامل بدون حدود وبدون إنترنت:\nhttps://play.google.com/store/apps/details?id=" + pkg
                : "Try " + BuildInfo.NAME + " — Universal offline audio & video player for Android:\nhttps://play.google.com/store/apps/details?id=" + pkg;
        try {
            Intent sendIntent = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, BuildInfo.NAME)
                    .putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(sendIntent, BuildInfo.NAME));
        } catch (Exception ignored) {}
    }

    // ---- Fast Zero-Latency Volume & Brightness Control ----------------------

    void applyBrightnessFast(float v) {
        pendingBrightness = v < 0f ? -1f : Math.max(0.01f, Math.min(1.0f, v));
        if (brightnessScheduled.compareAndSet(false, true)) {
            main.postAtFrontOfQueue(() -> {
                brightnessScheduled.set(false);
                float target = pendingBrightness;
                Window w = getWindow();
                if (w != null) {
                    WindowManager.LayoutParams lp = w.getAttributes();
                    float next = target < 0f ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : target;
                    if (Math.abs(lp.screenBrightness - next) > 0.002f) {
                        lp.screenBrightness = next;
                        w.setAttributes(lp);
                    }
                }
            });
        }
    }

    void applyVolumeFast(float v) {
        float clamped = Math.max(0f, Math.min(1f, v));
        if (am != null) {
            int targetStep = DspAudioProcessor.computeHardwareVolumeStep(clamped, maxMusicVolume);
            if (targetStep != lastVolumeStep) {
                lastVolumeStep = targetStep;
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0);
                } catch (Exception ignored) {}
            }
            pendingSubGain = DspAudioProcessor.computeSubStepAudioGain(clamped, maxMusicVolume);
            if (volumeScheduled.compareAndSet(false, true)) {
                main.postAtFrontOfQueue(() -> {
                    volumeScheduled.set(false);
                    PlayerService s = PlayerService.instance;
                    if (s != null) {
                        s.currentVolumeGain = pendingSubGain;
                        if (s.exo != null) s.exo.setVolume(pendingSubGain);
                    }
                });
            }
        }
    }

    // ---- JavascriptInterface Bridge -----------------------------------------

    final class Bridge {
        @JavascriptInterface public void cmd(String json) { main.post(() -> run(json)); }
        @JavascriptInterface public String version() { return BuildInfo.VERSION; }
        @JavascriptInterface public void setVolumeFast(float v) { applyVolumeFast(v); }
        @JavascriptInterface public void setBrightnessFast(float v) { applyBrightnessFast(v); }
        @JavascriptInterface public void thumb(String uri, String kind) {
            Thumbs.getData(MainActivity.this, uri, kind, 160, d -> js("OP.thumb(" + JSONObject.quote(uri) + "," + JSONObject.quote(d) + ")"));
        }
        @JavascriptInterface public void art(String uri, String kind) {
            Thumbs.getData(MainActivity.this, uri, kind, 640, d -> js("OP.art(" + JSONObject.quote(uri) + "," + JSONObject.quote(d) + ")"));
        }
        @JavascriptInterface public int volume() {
            if (am == null) am = (AudioManager) getSystemService(AUDIO_SERVICE);
            return am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / Math.max(1, maxMusicVolume);
        }
    }

    static boolean needsPlayerService(String action) {
        if (action == null) return false;
        switch (action) {
            case "play": case "toggle": case "next": case "prev":
            case "seek": case "seekBy": case "speed": case "repeat":
            case "abLoop": case "abClear": case "decoder": case "shuffle":
            case "remove": case "move": case "clear": case "sleep":
            case "track": case "subTrack": case "playList": case "fx":
            case "dspExtras": case "mediaInfo": case "snapshot": case "exportClip":
            case "shareMedia": case "renameMedia": case "fileLocation":
                return true;
            default:
                return false;
        }
    }

    void run(String json) {
        PlayerService s = PlayerService.instance;
        try {
            JSONObject o = new JSONObject(json);
            String a = o.optString("a");
            // If PlayerService was stopped by Android while idle, revive it automatically and replay this command!
            if (s == null && needsPlayerService(a)) {
                pendingCommands.add(json);
                startAndBindService();
                return;
            }
            switch (a) {
                case "play": if (s != null) s.play(o.optInt("i")); break;
                case "toggle": if (s != null) s.toggle(); break;
                case "next": if (s != null) s.next(true); break;
                case "prev": if (s != null) s.prev(); break;
                case "seek": if (s != null) s.seek(o.optInt("ms")); break;
                case "seekBy": if (s != null) s.seek(s.position() + o.optInt("ms")); break;
                case "speed": if (s != null) s.setSpeed((float) o.optDouble("v", 1)); break;
                case "repeat": if (s != null) { s.repeat = o.optString("v", "off"); s.save(); s.changed(); } break;
                case "abLoop": if (s != null) s.toggleAbLoop(); break;
                case "abClear": if (s != null) s.clearAbLoop(); break;
                case "decoder": if (s != null) s.setDecoderMode(o.optString("v", "auto")); break;
                case "pip": enterPip(); break;
                case "mediaInfo": inspectCurrentMedia(); break;
                case "fileLocation": inspectItemLocation(o.optInt("i", -1)); break;
                case "shareMedia": shareMedia(o.optInt("i", -1)); break;
                case "renameMedia": renameMedia(o.optInt("i", -1), o.optString("name", "")); break;
                case "copyText": copyToClipboard(o.optString("v", "")); break;
                case "shuffle": if (s != null) s.shuffle(); break;
                case "remove": if (s != null) s.remove(o.optInt("i")); break;
                case "move": if (s != null) s.move(o.optInt("from"), o.optInt("to")); break;
                case "clear": if (s != null) s.clear(); break;
                case "sleep": if (s != null) { int m = o.optInt("min"); s.sleepAt = m > 0 ? System.currentTimeMillis() + m * 60000L : 0; s.changed(); } break;
                case "track": if (s != null) s.selectTrack(o.optInt("id")); break;
                case "subTrack": if (s != null) s.selectSubtitleTrack(o.optInt("id", -1)); break;
                case "playList": {
                    if (s == null) break;
                    JSONArray l = o.optJSONArray("list");
                    List<PlayerService.Item> items = new ArrayList<>();
                    for (int k = 0; l != null && k < l.length(); k++) {
                        JSONObject it = l.getJSONObject(k);
                        items.add(new PlayerService.Item(
                                it.getString("uri"),
                                it.optString("title"),
                                it.optString("kind", "audio"),
                                it.optString("group", ""),
                                it.optString("userAgent", ""),
                                it.optString("referrer", ""),
                                it.optBoolean("live", false)));
                    }
                    if (o.optBoolean("append")) s.add(items, false); else s.replace(items, o.optInt("start"));
                    break;
                }
                case "loadM3uFile":
                    start(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_M3U_LIVE);
                    break;
                case "loadM3uUrl":
                    loadM3uLiveUrl(o.optString("url", ""));
                    break;
                case "clearM3u":
                    clearM3uLiveChannels();
                    break;
                case "fx": {
                    if (s == null) break;
                    JSONArray b = o.optJSONArray("bands");
                    double[] bands = new double[10];
                    for (int k = 0; b != null && k < 10 && k < b.length(); k++) bands[k] = b.optDouble(k, 0);
                    s.setFx(o.optBoolean("eq"), o.optDouble("pre", 0), bands, o.optBoolean("norm"), o.optInt("amp", 100));
                    if (o.has("vocal") || o.has("spatial") || o.has("silenceSkip")) {
                        s.setFuturisticDsp(o.optString("vocal", "off"), o.optString("spatial", "off"), o.optBoolean("silenceSkip", false));
                    }
                    break;
                }
                case "dspExtras": {
                    if (s != null) {
                        s.setFuturisticDsp(o.optString("vocal", "off"), o.optString("spatial", "off"), o.optBoolean("silenceSkip", false));
                    }
                    break;
                }
                case "snapshot": captureCurrentSnapshot(); break;
                case "exportClip": exportCurrentAbClip(); break;
                case "mirror": toggleMirrorVideo(); break;
                case "vaultOpen": {
                    String pin = o.optString("pin", "").trim();
                    if (!VaultManager.hasPin(prefs)) {
                        if (pin.length() < 4) { js("OP.toast('vault_pin_short')"); break; }
                        VaultManager.setPin(prefs, pin);
                        vaultUnlocked = true;
                    } else {
                        if (!VaultManager.verifyPin(prefs, pin)) { js("OP.toast('vault_wrong_pin')"); break; }
                        vaultUnlocked = true;
                    }
                    js("OP.vaultData(" + VaultManager.listItems(VaultManager.getVaultDir(this)) + ",true)");
                    break;
                }
                case "vaultImport":
                    if (vaultUnlocked) {
                        start(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_VAULT);
                    }
                    break;
                case "vaultDelete":
                    if (vaultUnlocked) {
                        VaultManager.deleteFromVault(VaultManager.getVaultDir(this), o.optString("id"));
                        js("OP.vaultData(" + VaultManager.listItems(VaultManager.getVaultDir(this)) + ",true)");
                    }
                    break;
                case "openFiles": pendingPlayNow = !o.optBoolean("append"); pickFiles(); break;
                case "openFolder": pendingPlayNow = !o.optBoolean("append"); pickFolder(); break;
                case "library": library(o.optString("kind", "audio")); break;
                case "saveList":
                    start(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/x-mpegurl")
                            .putExtra(Intent.EXTRA_TITLE, "Mit3mr-Player-Playlist.m3u8"), REQ_SAVE_LIST);
                    break;
                case "loadList":
                    start(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_LOAD_LIST);
                    break;
                case "subs":
                    start(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_SUBS);
                    break;
                case "pref": {
                    SharedPreferences.Editor e = prefs.edit();
                    if (o.has("lang")) e.putString("lang", o.getString("lang"));
                    if (o.has("theme")) e.putString("theme", o.getString("theme"));
                    if (o.has("uiprefs")) {
                        JSONObject up = o.getJSONObject("uiprefs");
                        e.putString("uiprefs", up.toString());
                        e.putBoolean("bgvideo", up.optBoolean("bgVideo", true));
                        e.putBoolean("resume", up.optBoolean("resume", true));
                        e.putBoolean("rewind5s", up.optBoolean("rewind5s", true));
                        e.putBoolean("flip_pause", up.optBoolean("flipPause", false));
                        e.putBoolean("pocket_guard", up.optBoolean("pocketGuard", false));
                        if (s != null) s.rewind5s = up.optBoolean("rewind5s", true);
                        if (sensorMgr != null) sensorMgr.configure(up.optBoolean("flipPause", false), up.optBoolean("pocketGuard", false));
                    }
                    e.apply();
                    break;
                }
                case "lightBars": lightBars(o.optBoolean("v")); break;
                case "immersive": immersive(o.optBoolean("v")); break;
                case "rotate": {
                    String v = o.optString("v");
                    setRequestedOrientation("landscape".equals(v) ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            : "portrait".equals(v) ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    break;
                }
                case "zoom": zoom = o.optString("v", "fit"); if (s != null) layoutVideo(s.videoW, s.videoH); break;
                case "brightness": {
                    applyBrightnessFast((float) o.optDouble("v", -1));
                    break;
                }
                case "volume": {
                    applyVolumeFast((float) o.optDouble("v", 0.5));
                    break;
                }
                case "toast": Toast.makeText(this, o.optString("v"), Toast.LENGTH_SHORT).show(); break;
                case "updateApp":
                case "rateApp": openPlayStoreApp(); break;
                case "moreApps": openDeveloperPage(); break;
                case "shareApp": shareApp(); break;
                case "quit": if (s != null) { s.pause(); s.stopFg(true); s.stopSelf(); } finishAndRemoveTask(); break;
                case "background": moveTaskToBack(true); break;
            }
        } catch (Exception e) { Log.w(PlayerService.TAG, "cmd " + json, e); }
    }
}
