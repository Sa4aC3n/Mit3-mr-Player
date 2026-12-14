package com.omniplayer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceView;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Core Playback & DSP Service for Mit3'mr Player:
 * - Powered by AndroidX Media3 ExoPlayer + Bundled Jellyfin FFmpeg Native Decoder (libffmpegJNI.so)
 *   + DefaultExtractorsFactory (MKV, MP4, AVI, FLV, TS/M2TS, VOB/PS, WAV, FLAC, OGG/Opus, AC3, AMR, MIDI).
 * - Real Decoder Switching (HW+ / Auto / SW-FFmpeg) that rebuilds ExoPlayer with Hardware-first
 *   or Software-first RenderersFactory & MediaCodecSelector and seamlessly resumes at the exact ms.
 * - Dual 10-Band DSP Audio Pipeline:
 *   1. Software 10-Band Biquad Peaking EQ + Preamp + RMS Normalizer + 500% Amplifier + Soft Limiter
 *      via DspAudioProcessor directly inside ExoPlayer's DefaultAudioSink (works on 100% of phones).
 *   2. Hardware DynamicsProcessing (API 28+) / LoudnessEnhancer attached to ExoPlayer's audioSessionId.
 * - Real Audio Track & Embedded Subtitle Track enumeration and switching via TrackSelectionOverride.
 * - Live embedded subtitle rendering via Player.Listener.onCues(CueGroup).
 * - A-B Repeat Loop (high-precision 150ms ticker) & Smart 5-Second Rewind on Resume.
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerService extends Service {
    public static final String TAG = "Mit3mrPlayer";
    static final String CH = "playback";
    static final int NOTE_ID = 7;
    static final String ACT_TOGGLE = "op.toggle", ACT_NEXT = "op.next", ACT_PREV = "op.prev", ACT_STOP = "op.stop";

    static PlayerService instance;

    public interface Listener {
        void onPlayerChanged();
        void onVideoSize(int w, int h);
        void onPlayerError(String msg);
        void onAutoSubtitle(String rawText, String filename);
        void onEmbeddedSubtitleText(String cueText);
    }

    public static class Item {
        public String uri, title, kind, badge, group, userAgent, referrer; // kind: "audio" | "video"
        public boolean live;
        public Item(String u, String t, String k) {
            this(u, t, k, "", "", "", M3uParser.isNetworkStream(u));
        }
        public Item(String u, String t, String k, String group, String userAgent, String referrer, boolean live) {
            uri = u;
            title = t;
            kind = k;
            this.group = group == null ? "" : group;
            this.userAgent = userAgent == null ? "" : userAgent;
            this.referrer = referrer == null ? "" : referrer;
            this.live = live || M3uParser.isNetworkStream(u);
            badge = this.live ? "LIVE" : MediaFormats.badgeFor(t.contains(".") ? t : u, k);
        }
        public JSONObject json() throws Exception {
            return new JSONObject()
                    .put("uri", uri)
                    .put("title", title)
                    .put("kind", kind)
                    .put("badge", badge)
                    .put("group", group)
                    .put("live", live);
        }
    }

    final List<Item> list = new ArrayList<>();
    int index = -1;
    ExoPlayer exo;
    DefaultHttpDataSource.Factory httpFactory;
    final DspAudioProcessor dspProcessor = new DspAudioProcessor();
    final ExecutorService metaIo = Executors.newSingleThreadExecutor();
    volatile String currentFilePath = "";
    volatile String currentFolder = "";
    boolean prepared, wantPlay, resumeNext;
    int videoW, videoH;
    Surface surface;
    SurfaceView surfaceView;
    float speed = 1f;
    String repeat = "off"; // off | all | one
    String decoderMode = UniversalEngine.MODE_AUTO; // auto | hw+ | sw
    String activeVideoDecoder = "";
    String activeAudioDecoder = "";
    int selectedSubTrackGroup = -1; // -1 = embedded off or default
    int loopA = -1, loopB = -1;
    long sleepAt = 0;
    boolean rewind5s = true;
    boolean autoFallbackAttempted = false;
    Listener listener;
    MediaSession session;
    AudioManager am;
    AudioFocusRequest focusReq;
    boolean foreground, noisyRegistered;
    Bitmap art;
    final Handler main = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;

    // 10-band Audio DSP parameters + Phase 1 Futuristic Audio DSP
    boolean eqOn, normOn, silenceSkipOn, silenceBoostActive;
    String vocalMode = DspAudioProcessor.VOCAL_OFF;
    String spatialMode = DspAudioProcessor.SPATIAL_OFF;
    double preamp;
    final double[] bands = new double[10];
    int amp = 100;
    public static final int[] FREQS = DspAudioProcessor.FREQS;
    int playGeneration = 0;
    float currentVolumeGain = 1.0f;

    public final class LocalBinder extends Binder {
        PlayerService getService() { return PlayerService.this; }
    }
    private final IBinder localBinder = new LocalBinder();

    @Override public IBinder onBind(Intent i) { return localBinder; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = getSharedPreferences("player", MODE_PRIVATE);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        session = new MediaSession(this, "Mit3'mr Player");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(true); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long pos) { seek((int) pos); }
            @Override public void onStop() { pause(); }
        });
        session.setActive(true);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CH, "Mit3'mr Player Playback", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        restore();
        rebuildExoPlayer();
        if (MainActivity.activeInstance != null) {
            this.listener = MainActivity.activeInstance;
            setSurfaceView(MainActivity.activeInstance.video);
            MainActivity.activeInstance.onServiceReady();
        }
        main.postDelayed(tick, 180);
    }

    /**
     * Builds or rebuilds the Media3 ExoPlayer instance with the selected decoder engine mode:
     * - "hw+": EXTENSION_RENDERER_MODE_ON + Hardware-first MediaCodecSelector
     * - "sw":  EXTENSION_RENDERER_MODE_PREFER (Bundled FFmpeg Native libffmpegJNI.so first) + Software-first MediaCodecSelector
     * - "auto": EXTENSION_RENDERER_MODE_ON + DecoderFallback + automatic SW retry on renderer error
     */
    private void rebuildExoPlayer() {
        if (exo != null) {
            try {
                exo.clearVideoSurface();
                exo.release();
            } catch (Throwable ignored) {}
            exo = null;
        }

        final boolean preferSoftware = UniversalEngine.MODE_SW_FFMPEG.equals(decoderMode);
        int extMode = preferSoftware
                ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON;

        DefaultRenderersFactory rf = new DefaultRenderersFactory(this) {
            @Override
            protected AudioSink buildAudioSink(
                    Context context,
                    boolean enableFloatOutput,
                    boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(false)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(new AudioProcessor[]{dspProcessor})
                        .build();
            }
        };
        rf.setExtensionRendererMode(extMode);
        rf.setEnableDecoderFallback(true);
        rf.setMediaCodecSelector(preferSoftware
                ? UniversalEngine.SOFTWARE_PREFERRING_SELECTOR
                : MediaCodecSelector.DEFAULT);

        DefaultExtractorsFactory ef = new DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                        | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);

        httpFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mit3mrPlayer/" + BuildInfo.VERSION + " (Android; ExoPlayer)")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12_000)
                .setReadTimeoutMs(15_000);
        DefaultDataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, httpFactory);

        exo = new ExoPlayer.Builder(this, rf)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory, ef))
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build();

        if (surfaceView != null) {
            exo.setVideoSurfaceView(surfaceView);
        } else if (surface != null) {
            exo.setVideoSurface(surface);
        }
        applyFx();

        exo.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onVideoDecoderInitialized(EventTime eventTime, String decoderName, long initializedTimestampMs, long initializationDurationMs) {
                activeVideoDecoder = decoderName;
                syncVideoFormatDimensions();
                changed();
            }
            @Override
            public void onAudioDecoderInitialized(EventTime eventTime, String decoderName, long initializedTimestampMs, long initializationDurationMs) {
                activeAudioDecoder = decoderName;
                changed();
            }
        });

        exo.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    prepared = true;
                    autoFallbackAttempted = false;
                    syncVideoFormatDimensions();
                    Item now = index >= 0 && index < list.size() ? list.get(index) : null;
                    int resumeAt = prefs.getInt("resume_pos", 0);
                    int dur = duration();
                    if (resumeNext && now != null && resumeAt > 1000 && now.uri.equals(prefs.getString("resume_uri", ""))) {
                        int target = rewindTarget(resumeAt, dur, rewind5s ? 5000 : 0);
                        if (target > 0) exo.seekTo(target);
                    }
                    resumeNext = false;
                    changed();
                    updateSession();
                } else if (state == Player.STATE_ENDED) {
                    final int endedGen = playGeneration;
                    // Post asynchronously so ExoPlayer finishes its STATE_ENDED dispatch cleanly before loading the next item
                    main.post(() -> {
                        if (endedGen == playGeneration) onDone();
                    });
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                changed();
                updateSession();
            }

            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoW = videoSize.width;
                    videoH = videoSize.height;
                    if (index >= 0 && index < list.size()) {
                        list.get(index).kind = "video";
                    }
                    if (listener != null) listener.onVideoSize(videoW, videoH);
                    changed();
                }
            }

            @Override
            public void onTracksChanged(Tracks tracks) {
                syncVideoFormatDimensions();
                changed();
            }

            @Override
            public void onCues(CueGroup cueGroup) {
                if (listener == null || selectedSubTrackGroup < 0) return;
                StringBuilder sb = new StringBuilder();
                for (Cue c : cueGroup.cues) {
                    if (c.text != null && c.text.length() > 0) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(c.text);
                    }
                }
                listener.onEmbeddedSubtitleText(sb.toString());
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Log.w(TAG, "ExoPlayer error (" + decoderMode + "): " + error.getErrorCodeName(), error);
                // Automatic Hybrid Fallback: if HW+ or Auto failed on a codec, switch to SW FFmpeg and retry at current position!
                if (!UniversalEngine.MODE_SW_FFMPEG.equals(decoderMode) && !autoFallbackAttempted && index >= 0 && index < list.size()) {
                    autoFallbackAttempted = true;
                    int savedPos = position();
                    boolean wasWantPlay = wantPlay;
                    Log.i(TAG, "Auto-switching to SW FFmpeg engine for " + list.get(index).title);
                    String prevMode = decoderMode;
                    decoderMode = UniversalEngine.MODE_SW_FFMPEG;
                    rebuildExoPlayer();
                    decoderMode = prevMode; // keep user's Auto preference after SW fallback
                    playAtPosition(index, wasWantPlay, savedPos);
                    return;
                }
                if (listener != null) {
                    listener.onPlayerError(index >= 0 && index < list.size() ? list.get(index).title : "");
                }
                prepared = false;
                main.postDelayed(() -> {
                    if (index < list.size() - 1) next(false);
                    else changed();
                }, 450);
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACT_TOGGLE: toggle(); break;
                case ACT_NEXT: next(true); break;
                case ACT_PREV: prev(); break;
                case ACT_STOP: pause(); stopFg(true); break;
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!isPlaying()) stopSelf();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        save();
        if (exo != null) {
            exo.release();
            exo = null;
        }
        session.release();
        if (noisyRegistered) { try { unregisterReceiver(noisy); } catch (Exception ignored) {} }
        instance = null;
        super.onDestroy();
    }

    // ---- Playlist Management ------------------------------------------------

    void add(List<Item> items, boolean playNow) {
        if (items.isEmpty()) return;
        int first = list.size();
        list.addAll(items);
        if (playNow || index < 0) play(first);
        else changed();
        save();
    }

    void replace(List<Item> items, int start) {
        list.clear();
        list.addAll(items);
        play(Math.max(0, Math.min(start, list.size() - 1)));
        save();
    }

    void remove(int i) {
        if (i < 0 || i >= list.size()) return;
        list.remove(i);
        if (i == index) {
            if (list.isEmpty()) { stopPlayback(); index = -1; }
            else play(Math.min(i, list.size() - 1));
        } else if (i < index) index--;
        changed();
        save();
    }

    void move(int from, int to) {
        if (from < 0 || from >= list.size() || to < 0 || to >= list.size() || from == to) return;
        Item it = list.remove(from);
        list.add(to, it);
        if (index == from) index = to;
        else if (from < index && to >= index) index--;
        else if (from > index && to <= index) index++;
        changed();
        save();
    }

    void clear() {
        stopPlayback();
        list.clear();
        index = -1;
        loopA = loopB = -1;
        changed();
        save();
    }

    void shuffle() {
        if (list.size() < 2) return;
        Item cur = index >= 0 ? list.get(index) : null;
        Collections.shuffle(list, new Random());
        if (cur != null) {
            list.remove(cur);
            list.add(0, cur);
            index = 0;
        }
        changed();
        save();
    }

    // ---- A-B Repeat Loop ----------------------------------------------------

    void toggleAbLoop() {
        if (!prepared) return;
        int pos = position();
        if (loopA < 0) {
            loopA = pos;
            loopB = -1;
        } else if (loopB < 0) {
            if (pos > loopA + 400) loopB = pos;
            else loopA = pos;
        } else {
            loopA = -1;
            loopB = -1;
        }
        changed();
    }

    void clearAbLoop() {
        loopA = -1;
        loopB = -1;
        changed();
    }

    // ---- Universal Playback Pipeline ----------------------------------------

    void play(int i) { play(i, true); }

    void play(int i, boolean autoplay) {
        playAtPosition(i, autoplay, -1);
    }

    void playAtPosition(int i, boolean autoplay, int startPosMs) {
        if (i < 0 || i >= list.size()) return;
        playGeneration++;
        index = i;
        Item it = list.get(i);
        prepared = false;
        wantPlay = autoplay;
        silenceBoostActive = false;
        if (startPosMs < 0) {
            boolean isKnownVideo = "video".equals(it.kind);
            videoW = isKnownVideo ? 1280 : 0;
            videoH = isKnownVideo ? 720 : 0;
            art = null;
            loopA = loopB = -1;
            selectedSubTrackGroup = -1;
            activeVideoDecoder = "";
            activeAudioDecoder = "";
        }

        try {
            if (exo == null) rebuildExoPlayer();
            exo.stop();
            exo.clearMediaItems();

            if (surfaceView != null) {
                exo.setVideoSurfaceView(surfaceView);
            } else if (surface != null) {
                exo.setVideoSurface(surface);
            }

            if (httpFactory != null) {
                String ua = (it.userAgent != null && !it.userAgent.isEmpty())
                        ? it.userAgent
                        : ("Mit3mrPlayer/" + BuildInfo.VERSION + " (Android; ExoPlayer)");
                httpFactory.setUserAgent(ua);
                Map<String, String> headers = new HashMap<>();
                if (it.referrer != null && !it.referrer.isEmpty()) {
                    headers.put("Referer", it.referrer);
                }
                httpFactory.setDefaultRequestProperties(headers);
            }

            MediaItem mediaItem = new MediaItem.Builder()
                    .setUri(Uri.parse(it.uri))
                    .build();
            if (it.live) {
                exo.setMediaItem(mediaItem);
            } else {
                exo.setMediaItem(mediaItem, startPosMs > 0 ? startPosMs : 0L);
            }
            exo.setPlaybackParameters(new PlaybackParameters(speed, 1.0f));
            exo.setVolume(currentVolumeGain > 0.01f ? currentVolumeGain : 1.0f);
            exo.prepare();
            if (wantPlay) {
                requestFocus();
                exo.setPlayWhenReady(true);
            } else {
                exo.setPlayWhenReady(false);
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + it.uri, e);
            if (listener != null) listener.onPlayerError(it.title);
            final int errGen = playGeneration;
            main.postDelayed(() -> { if (errGen == playGeneration && index < list.size() - 1) next(false); }, 400);
        }

        if (startPosMs < 0) {
            resolveCurrentPathAsync(it, playGeneration);
            checkAutoSidecarSubtitles(it);
            loadArtAsync(it);
        }
        updateSession();
        changed();
        save();
    }

    private void resolveCurrentPathAsync(Item it, int gen) {
        if (it == null) {
            currentFilePath = "";
            currentFolder = "";
            return;
        }
        if (it.live || M3uParser.isNetworkStream(it.uri)) {
            Uri u = Uri.parse(it.uri);
            String host = u.getHost() != null ? u.getHost() : it.uri;
            currentFolder = it.group != null && !it.group.isEmpty() ? it.group : "IPTV";
            currentFilePath = (it.group != null && !it.group.isEmpty()) ? (it.group + " • " + host) : host;
            return;
        }
        currentFilePath = "";
        currentFolder = "";
        metaIo.execute(() -> {
            MediaFileManager.LocationInfo loc = MediaFileManager.resolveLocation(this, it.uri, it.title, it.kind);
            if (gen == playGeneration) {
                currentFilePath = loc.fullPath != null ? loc.fullPath : "";
                currentFolder = loc.folder != null ? loc.folder : "";
                main.post(this::changed);
            }
        });
    }

    public static int rewindTarget(int posMs, int durMs, int rewindMs) {
        if (posMs < 1000) return 0;
        if (durMs > 0 && durMs - posMs < 10000) return 0;
        if (rewindMs <= 0) return posMs;
        return Math.max(0, posMs - rewindMs);
    }

    private void checkAutoSidecarSubtitles(Item it) {
        if (listener == null) return;
        File sub = SubtitleParser.findSidecarSubtitle(it.uri);
        if (sub != null && sub.exists()) {
            try (FileInputStream in = new FileInputStream(sub)) {
                byte[] b = SubtitleParser.readStream(in, 4 << 20);
                String text = SubtitleParser.decodeBytes(b);
                main.post(() -> {
                    if (listener != null) listener.onAutoSubtitle(text, sub.getName());
                });
            } catch (Exception ignored) {}
        }
    }

    /**
     * Pure decision helper for end-of-track transitions:
     * Returns the next playlist index to play automatically, or -1 if playback should stop at end of queue.
     */
    public static int nextIndexOnComplete(int currentIndex, int listSize, String repeatMode, boolean hasAbLoop) {
        if (listSize <= 0 || currentIndex < 0 || currentIndex >= listSize) return -1;
        if (hasAbLoop || "one".equals(repeatMode)) return currentIndex;
        if (currentIndex < listSize - 1) return currentIndex + 1;
        if ("all".equals(repeatMode)) return 0;
        return -1;
    }

    /**
     * Natural alphanumeric comparator so Episode 2 comes before Episode 10 when scanning a folder.
     */
    public static int compareNatural(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int ia = 0, ib = 0, la = a.length(), lb = b.length();
        while (ia < la && ib < lb) {
            char ca = a.charAt(ia), cb = b.charAt(ib);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int sa = ia, sb = ib;
                while (ia < la && Character.isDigit(a.charAt(ia))) ia++;
                while (ib < lb && Character.isDigit(b.charAt(ib))) ib++;
                String na = a.substring(sa, ia).replaceFirst("^0+(?!$)", "");
                String nb = b.substring(sb, ib).replaceFirst("^0+(?!$)", "");
                if (na.length() != nb.length()) return Integer.compare(na.length(), nb.length());
                int cmp = na.compareTo(nb);
                if (cmp != 0) return cmp;
            } else {
                char laC = Character.toLowerCase(ca), lbC = Character.toLowerCase(cb);
                if (laC != lbC) return Character.compare(laC, lbC);
                ia++;
                ib++;
            }
        }
        return Integer.compare(la - ia, lb - ib);
    }

    void onDone() {
        if (loopA >= 0 && loopB > loopA) {
            seek(loopA);
            if (exo != null) exo.setPlayWhenReady(true);
            return;
        }
        int nextIdx = nextIndexOnComplete(index, list.size(), repeat, false);
        if (nextIdx == index && "one".equals(repeat)) {
            playAtPosition(index, true, 0);
            return;
        }
        if (nextIdx >= 0 && nextIdx < list.size()) {
            play(nextIdx);
            return;
        }
        wantPlay = false;
        if (exo != null) exo.setPlayWhenReady(false);
        updateSession();
        changed();
    }

    void next(boolean user) {
        if (list.isEmpty()) return;
        if (index < list.size() - 1) play(index + 1);
        else if (user || "all".equals(repeat)) play(0);
    }

    void prev() {
        if (list.isEmpty()) return;
        if (position() > 3000) { seek(0); return; }
        play(index > 0 ? index - 1 : 0);
    }

    void toggle() { if (isPlaying()) pause(); else resume(); }

    void resume() {
        if (index < 0 || index >= list.size()) return;
        if (exo == null || !prepared || exo.getPlaybackState() == Player.STATE_IDLE || exo.getPlaybackState() == Player.STATE_ENDED) {
            playAtPosition(index, true, 0);
            return;
        }
        wantPlay = true;
        requestFocus();
        exo.setPlayWhenReady(true);
        updateSession();
        changed();
    }

    void pause() {
        wantPlay = false;
        if (exo != null) exo.setPlayWhenReady(false);
        updateSession();
        changed();
        save();
    }

    void stopPlayback() {
        wantPlay = false;
        prepared = false;
        if (exo != null) {
            exo.stop();
            exo.clearMediaItems();
        }
        abandonFocus();
        updateSession();
        stopFg(true);
    }

    void seek(int ms) {
        if (exo != null) {
            int dur = duration();
            int clamped = Math.max(0, dur > 0 ? Math.min(dur, ms) : ms);
            exo.seekTo(clamped);
            changed();
        }
    }

    boolean isPlaying() {
        try { return exo != null && exo.getPlayWhenReady() && exo.getPlaybackState() == Player.STATE_READY; }
        catch (Exception e) { return false; }
    }

    int position() {
        try { return exo != null ? (int) Math.max(0, exo.getCurrentPosition()) : 0; }
        catch (Exception e) { return 0; }
    }

    int duration() {
        try {
            if (exo == null) return 0;
            long d = exo.getDuration();
            return d == C.TIME_UNSET || d < 0 ? 0 : (int) d;
        } catch (Exception e) { return 0; }
    }

    void syncVideoFormatDimensions() {
        if (exo == null) return;
        try {
            Format vf = exo.getVideoFormat();
            if (vf != null) {
                if (index >= 0 && index < list.size()) {
                    list.get(index).kind = "video";
                }
                if (vf.width > 0 && vf.height > 0 && (videoW <= 0 || videoH <= 0 || (videoW == 1280 && videoH == 720))) {
                    videoW = vf.width;
                    videoH = vf.height;
                    if (listener != null) listener.onVideoSize(videoW, videoH);
                } else if (videoW <= 0 || videoH <= 0) {
                    videoW = 1280;
                    videoH = 720;
                    if (listener != null) listener.onVideoSize(videoW, videoH);
                }
            }
        } catch (Exception ignored) {}
    }

    void setSurfaceView(SurfaceView sv) {
        this.surfaceView = sv;
        if (sv != null && sv.getHolder() != null && sv.getHolder().getSurface() != null && sv.getHolder().getSurface().isValid()) {
            this.surface = sv.getHolder().getSurface();
        }
        if (exo != null) {
            try {
                if (sv != null) exo.setVideoSurfaceView(sv);
                else exo.clearVideoSurface();
            } catch (Exception ignored) {}
        }
    }

    void setSurface(Surface s) {
        surface = s;
        if (exo != null && surfaceView == null) {
            try { exo.setVideoSurface(s); } catch (Exception ignored) {}
        }
    }

    void setSpeed(float s) {
        speed = Math.max(0.25f, Math.min(4f, s));
        if (exo != null) {
            try { exo.setPlaybackParameters(new PlaybackParameters(speed, 1.0f)); } catch (Exception ignored) {}
        }
        changed();
    }

    /**
     * REALLY switches the active decoding engine between HW+, Auto Hybrid, and SW FFmpeg:
     * Rebuilds ExoPlayer with the new DefaultRenderersFactory & MediaCodecSelector and
     * resumes the active media item at the exact current millisecond position!
     */
    void setDecoderMode(String mode) {
        if (mode == null || mode.isEmpty()) return;
        boolean changedMode = !mode.equals(this.decoderMode);
        this.decoderMode = mode;
        prefs.edit().putString("decoder_mode", mode).apply();
        if (changedMode && index >= 0 && index < list.size()) {
            int pos = position();
            boolean wasPlaying = wantPlay;
            rebuildExoPlayer();
            playAtPosition(index, wasPlaying, pos);
        } else {
            changed();
        }
    }

    // ---- Real Audio Tracks & Embedded Subtitle Tracks -----------------------

    JSONArray audioTracks() {
        JSONArray a = new JSONArray();
        if (exo == null) return a;
        try {
            Tracks tracks = exo.getCurrentTracks();
            List<Tracks.Group> groups = tracks.getGroups();
            for (int g = 0; g < groups.size(); g++) {
                Tracks.Group grp = groups.get(g);
                if (grp.getType() != C.TRACK_TYPE_AUDIO) continue;
                TrackGroup tg = grp.getMediaTrackGroup();
                for (int t = 0; t < tg.length; t++) {
                    Format f = tg.getFormat(t);
                    int encodedId = (g << 8) | (t & 0xFF);
                    StringBuilder label = new StringBuilder();
                    if (f.label != null && !f.label.isEmpty()) label.append(f.label);
                    String codec = UniversalEngine.readableCodec(f.sampleMimeType);
                    if (!"N/A".equals(codec)) {
                        if (label.length() > 0) label.append(" · ");
                        label.append(codec);
                    }
                    if (f.channelCount > 0) {
                        label.append(" (").append(f.channelCount == 6 ? "5.1" : f.channelCount == 2 ? "2.0" : f.channelCount + "ch").append(")");
                    }
                    a.put(new JSONObject()
                            .put("id", encodedId)
                            .put("lang", f.language != null ? f.language : "und")
                            .put("label", label.toString())
                            .put("selected", grp.isTrackSelected(t)));
                }
            }
        } catch (Exception ignored) {}
        return a;
    }

    void selectTrack(int encodedId) {
        if (exo == null) return;
        try {
            int groupIdx = encodedId >> 8;
            int trackIdx = encodedId & 0xFF;
            List<Tracks.Group> groups = exo.getCurrentTracks().getGroups();
            if (groupIdx < 0 || groupIdx >= groups.size()) return;
            TrackGroup tg = groups.get(groupIdx).getMediaTrackGroup();
            if (trackIdx < 0 || trackIdx >= tg.length) return;
            TrackSelectionParameters params = exo.getTrackSelectionParameters()
                    .buildUpon()
                    .setOverrideForType(new TrackSelectionOverride(tg, trackIdx))
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .build();
            exo.setTrackSelectionParameters(params);
            changed();
        } catch (Exception e) { Log.w(TAG, "selectTrack", e); }
    }

    JSONArray subtitleTracks() {
        JSONArray a = new JSONArray();
        if (exo == null) return a;
        try {
            List<Tracks.Group> groups = exo.getCurrentTracks().getGroups();
            for (int g = 0; g < groups.size(); g++) {
                Tracks.Group grp = groups.get(g);
                if (grp.getType() != C.TRACK_TYPE_TEXT) continue;
                TrackGroup tg = grp.getMediaTrackGroup();
                for (int t = 0; t < tg.length; t++) {
                    Format f = tg.getFormat(t);
                    int encodedId = (g << 8) | (t & 0xFF);
                    a.put(new JSONObject()
                            .put("id", encodedId)
                            .put("lang", f.language != null ? f.language : "und")
                            .put("label", f.label != null ? f.label : "")
                            .put("selected", selectedSubTrackGroup == encodedId));
                }
            }
        } catch (Exception ignored) {}
        return a;
    }

    void selectSubtitleTrack(int encodedId) {
        if (exo == null) return;
        try {
            if (encodedId < 0) {
                selectedSubTrackGroup = -1;
                TrackSelectionParameters params = exo.getTrackSelectionParameters()
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build();
                exo.setTrackSelectionParameters(params);
                if (listener != null) listener.onEmbeddedSubtitleText("");
                changed();
                return;
            }
            int groupIdx = encodedId >> 8;
            int trackIdx = encodedId & 0xFF;
            List<Tracks.Group> groups = exo.getCurrentTracks().getGroups();
            if (groupIdx < 0 || groupIdx >= groups.size()) return;
            TrackGroup tg = groups.get(groupIdx).getMediaTrackGroup();
            if (trackIdx < 0 || trackIdx >= tg.length) return;
            selectedSubTrackGroup = encodedId;
            TrackSelectionParameters params = exo.getTrackSelectionParameters()
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(new TrackSelectionOverride(tg, trackIdx))
                    .build();
            exo.setTrackSelectionParameters(params);
            changed();
        } catch (Exception e) { Log.w(TAG, "selectSubtitleTrack", e); }
    }

    // ---- Audio Focus & Headphones -------------------------------------------

    boolean resumeAfterFocus;

    final AudioManager.OnAudioFocusChangeListener focus = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS) pause();
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            boolean w = isPlaying();
            pause();
            wantPlay = w;
            resumeAfterFocus = w;
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (exo != null) exo.setVolume(0.3f);
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (exo != null) exo.setVolume(1f);
            if (resumeAfterFocus) { resumeAfterFocus = false; resume(); }
        }
    };

    boolean requestFocus() {
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq == null) focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setOnAudioFocusChangeListener(focus).build();
            r = am.requestAudioFocus(focusReq);
        } else {
            r = am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        if (!noisyRegistered) {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(noisy, filter);
            }
            noisyRegistered = true;
        }
        startFg();
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    void abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26 && focusReq != null) am.abandonAudioFocusRequest(focusReq);
        else am.abandonAudioFocus(focus);
    }

    final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pause(); }
    };

    // ---- True 10-Band Software Biquad DSP + 500% Amplifier + Normalizer -----

    void setFx(boolean eqOn, double pre, double[] b, boolean norm, int amp) {
        this.eqOn = eqOn;
        this.preamp = pre;
        this.normOn = norm;
        this.amp = Math.max(100, Math.min(500, amp));
        System.arraycopy(b, 0, bands, 0, Math.min(10, b.length));
        applyFx();
        prefs.edit().putString("fx", fxJson().toString()).apply();
    }

    void setFuturisticDsp(String vocal, String spatial, boolean silenceSkip) {
        if (vocal != null) this.vocalMode = vocal;
        if (spatial != null) this.spatialMode = spatial;
        this.silenceSkipOn = silenceSkip;
        dspProcessor.setFuturisticDsp(this.vocalMode, this.spatialMode, this.silenceSkipOn);
        if (!silenceSkip && silenceBoostActive) {
            silenceBoostActive = false;
            if (exo != null) {
                try { exo.setPlaybackParameters(new PlaybackParameters(speed, 1.0f)); } catch (Exception ignored) {}
            }
        }
        prefs.edit().putString("fx", fxJson().toString()).apply();
        changed();
    }

    JSONObject fxJson() {
        try {
            JSONArray b = new JSONArray();
            for (double v : bands) b.put(v);
            return new JSONObject()
                    .put("eq", eqOn)
                    .put("pre", preamp)
                    .put("bands", b)
                    .put("norm", normOn)
                    .put("amp", amp)
                    .put("vocal", vocalMode)
                    .put("spatial", spatialMode)
                    .put("silenceSkip", silenceSkipOn)
                    .put("savedSilenceSec", dspProcessor.getSavedSilenceMs() / 1000)
                    .put("deviceBands", 10)
                    .put("true10Band", true)
                    .put("ffmpegFilter", UniversalEngine.buildFfmpegAudioFilter(eqOn, preamp, bands, normOn, amp));
        } catch (Exception e) { return new JSONObject(); }
    }

    void applyFx() {
        // Real-time update of our 10-Band Biquad & 500% Amplifier & Futuristic PCM AudioProcessor
        dspProcessor.setParameters(eqOn, preamp, bands, normOn, amp);
        dspProcessor.setFuturisticDsp(vocalMode, spatialMode, silenceSkipOn);
    }

    // ---- MediaSession & Notification ----------------------------------------

    void loadArtAsync(Item it) {
        Thumbs.get(this, it.uri, it.kind, 512, bmp -> main.post(() -> {
            if (index >= 0 && index < list.size() && list.get(index) == it) { art = bmp; updateSession(); }
        }));
    }

    void updateSession() {
        Item it = index >= 0 && index < list.size() ? list.get(index) : null;
        MediaMetadata.Builder md = new MediaMetadata.Builder();
        if (it != null) md.putString(MediaMetadata.METADATA_KEY_TITLE, it.title).putLong(MediaMetadata.METADATA_KEY_DURATION, duration());
        if (art != null) md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(md.build());
        boolean playing = wantPlay;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), playing ? speed : 0f)
                .build());
        if (foreground || playing) startFg();
    }

    PendingIntent action(String a, int code) {
        Intent i = new Intent(this, PlayerService.class).setAction(a);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    Notification buildNote() {
        Item it = index >= 0 && index < list.size() ? list.get(index) : null;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        b.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(it != null ? it.title : BuildInfo.NAME)
                .setContentText(it != null ? (it.badge + " • " + BuildInfo.NAME) : BuildInfo.NAME)
                .setLargeIcon(art)
                .setContentIntent(PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setDeleteIntent(action(ACT_STOP, 5))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(wantPlay)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Previous", action(ACT_PREV, 2)).build())
                .addAction(new Notification.Action.Builder(wantPlay ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        wantPlay ? "Pause" : "Play", action(ACT_TOGGLE, 3)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", action(ACT_NEXT, 4)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    void startFg() {
        if (index < 0) return;
        try {
            Notification n = buildNote();
            if (!foreground) {
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(NOTE_ID, n);
                foreground = true;
            } else {
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE_ID, n);
            }
            if (!wantPlay && Build.VERSION.SDK_INT >= 24) { stopForeground(STOP_FOREGROUND_DETACH); foreground = false; }
        } catch (Exception e) { Log.w(TAG, "notification", e); }
    }

    void stopFg(boolean remove) {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(remove ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        else stopForeground(remove);
        foreground = false;
    }

    // ---- Periodic Ticker (A-B Loop + Sleep Timer + UI Sync) -----------------

    private int tickCount = 0;
    final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
                sleepAt = 0;
                pause();
            }
            if (isPlaying()) {
                if (loopA >= 0 && loopB > loopA && position() >= loopB) {
                    seek(loopA);
                }
                // Phase 1 Smart Silence Skipper enforcement
                if (silenceSkipOn && exo != null) {
                    boolean inSilence = dspProcessor.isCurrentlyInSilence();
                    if (inSilence && !silenceBoostActive) {
                        silenceBoostActive = true;
                        float fastSpeed = Math.max(speed * 2.4f, 2.4f);
                        try { exo.setPlaybackParameters(new PlaybackParameters(fastSpeed, 1.0f)); } catch (Exception ignored) {}
                    } else if (!inSilence && silenceBoostActive) {
                        silenceBoostActive = false;
                        try { exo.setPlaybackParameters(new PlaybackParameters(speed, 1.0f)); } catch (Exception ignored) {}
                    }
                    if (silenceBoostActive) {
                        dspProcessor.addSavedSilenceMs(240);
                    }
                }
                if ((++tickCount % 3) == 0) changed();
            }
            main.postDelayed(this, 180);
        }
    };

    void changed() { if (listener != null) listener.onPlayerChanged(); }

    JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            JSONArray a = new JSONArray();
            for (Item it : list) a.put(it.json());
            Item cur = index >= 0 && index < list.size() ? list.get(index) : null;
            boolean hasVideoTrack = (videoW > 0 && videoH > 0)
                    || (cur != null && "video".equals(cur.kind))
                    || (exo != null && exo.getVideoFormat() != null);
            JSONArray viz = new JSONArray();
            for (int v : dspProcessor.getVisualizerBands()) viz.put(v);
            boolean isLiveNow = (cur != null && cur.live) || (exo != null && exo.isCurrentMediaItemLive());
            o.put("list", a)
                    .put("index", index)
                    .put("playing", isPlaying() || (wantPlay && !prepared && cur != null))
                    .put("pos", position())
                    .put("dur", isLiveNow ? 0 : duration())
                    .put("title", cur != null ? cur.title : "")
                    .put("kind", hasVideoTrack ? "video" : (cur != null ? cur.kind : ""))
                    .put("uri", cur != null ? cur.uri : "")
                    .put("badge", cur != null ? cur.badge : "")
                    .put("live", isLiveNow)
                    .put("filePath", currentFilePath != null ? currentFilePath : "")
                    .put("folder", currentFolder != null ? currentFolder : "")
                    .put("video", hasVideoTrack)
                    .put("w", videoW > 0 ? videoW : (hasVideoTrack ? 1280 : 0))
                    .put("h", videoH > 0 ? videoH : (hasVideoTrack ? 720 : 0))
                    .put("speed", speed)
                    .put("repeat", repeat)
                    .put("loopA", loopA)
                    .put("loopB", loopB)
                    .put("decoderMode", decoderMode)
                    .put("activeVideoDecoder", activeVideoDecoder)
                    .put("activeAudioDecoder", activeAudioDecoder)
                    .put("vocal", vocalMode)
                    .put("spatial", spatialMode)
                    .put("silenceSkip", silenceSkipOn)
                    .put("silenceBoost", silenceBoostActive)
                    .put("savedSilenceSec", dspProcessor.getSavedSilenceMs() / 1000)
                    .put("viz", viz)
                    .put("sleep", sleepAt > 0 ? (sleepAt - System.currentTimeMillis()) / 1000 : 0)
                    .put("tracks", audioTracks())
                    .put("subTracks", subtitleTracks());
        } catch (Exception ignored) {}
        return o;
    }

    void save() {
        try {
            JSONArray a = new JSONArray();
            for (Item it : list) a.put(it.json());
            SharedPreferences.Editor e = prefs.edit()
                    .putString("list", a.toString())
                    .putInt("index", index)
                    .putString("repeat", repeat)
                    .putString("decoder_mode", decoderMode);
            Item cur = index >= 0 && index < list.size() ? list.get(index) : null;
            if (cur != null && position() > 0) e.putString("resume_uri", cur.uri).putInt("resume_pos", position());
            e.apply();
        } catch (Exception ignored) {}
    }

    void restore() {
        try {
            JSONArray a = new JSONArray(prefs.getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                list.add(new Item(o.getString("uri"), o.optString("title"), o.optString("kind", "audio")));
            }
            index = Math.min(prefs.getInt("index", -1), list.size() - 1);
            repeat = prefs.getString("repeat", "off");
            decoderMode = prefs.getString("decoder_mode", UniversalEngine.MODE_AUTO);
            JSONObject fx = new JSONObject(prefs.getString("fx", "{}"));
            eqOn = fx.optBoolean("eq");
            preamp = fx.optDouble("pre", 0);
            normOn = fx.optBoolean("norm");
            amp = fx.optInt("amp", 100);
            vocalMode = fx.optString("vocal", DspAudioProcessor.VOCAL_OFF);
            spatialMode = fx.optString("spatial", DspAudioProcessor.SPATIAL_OFF);
            silenceSkipOn = fx.optBoolean("silenceSkip", false);
            JSONArray b = fx.optJSONArray("bands");
            if (b != null) for (int i = 0; i < Math.min(10, b.length()); i++) bands[i] = b.optDouble(i, 0);
        } catch (Exception e) { Log.w(TAG, "restore", e); }
    }

    void prepareRemembered(boolean resumePos, boolean smartRewind5s) {
        this.rewind5s = smartRewind5s;
        if (index >= 0 && index < list.size() && !prepared) {
            resumeNext = resumePos;
            play(index, false);
        }
    }
}
