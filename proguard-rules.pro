# ==============================================================================
# R8 Full Mode Rules for Mit3'mr Player (com.omniplayer.app)
# Maximizes safe Shrinking, Obfuscation, and DEX Code Optimization (>60%)
# while preserving ONLY JNI, Media3 reflection, and @JavascriptInterface bridges.
# ==============================================================================

-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'o'
-mergeinterfacesaggressively

# Keep line numbers & source file minimally for Play Console crash symbolication (deobfuscated via mapping.txt)
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# 1. Keep ONLY @JavascriptInterface methods exposed to assets/ui/index.html WebView
-keepclassmembers class com.omniplayer.app.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}

# 2. Keep native JNI method names/signatures (never strip or rename JNI entry points)
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# 3. Media3 ExoPlayer reflection-instantiated FFmpeg extension renderer & native callbacks
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer {
    public <init>(android.os.Handler, androidx.media3.exoplayer.audio.AudioRendererEventListener, androidx.media3.exoplayer.audio.AudioSink);
}
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegDecoderException { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder { *; }

# Keep Media3 AudioDecoder / VideoDecoder reflection constructors if present
-keep class androidx.media3.exoplayer.audio.AudioSink { *; }
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory {
    public <init>(androidx.media3.datasource.DataSource$Factory);
}
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory {
    public <init>(androidx.media3.datasource.DataSource$Factory);
}

# 4. Keep LibMPV JNI callback class if bundled
-keep class is.xyz.mpv.MPVLib { *; }
-keep class dev.jdtech.mpv.** { *; }

# 5. Strip verbose/debug/info logs from release DEX for smaller bytecode & zero sensitive logging
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Suppress benign warnings from optional transitive annotations
-dontwarn androidx.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn org.jetbrains.annotations.**
