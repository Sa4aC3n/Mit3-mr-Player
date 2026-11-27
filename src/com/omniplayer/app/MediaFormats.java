package com.omniplayer.app;

import android.content.ContentResolver;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Complete registry of all audio, video, subtitle, and playlist formats
 * supported by OpenPlayer (Windows libmpv/FFmpeg) + mobile-specific formats.
 * Includes extension matching, MIME analysis, and magic-byte header sniffing.
 */
public final class MediaFormats {

    // All 36 Video formats (OpenPlayer Windows extensions.txt + mobile/broadcast containers)
    public static final String[] VIDEO_EXT = {
        "3g2", "3gp", "3gp2", "3gpp", "asf", "avi", "divx", "dv", "evo", "f4v",
        "flv", "ifo", "m2ts", "m2v", "m4v", "mk3d", "mkv", "mov", "mp4", "mp4v",
        "mpe", "mpeg", "mpg", "mts", "mxf", "nsv", "ogm", "ogv", "qt", "rm",
        "rmvb", "tp", "trp", "ts", "vob", "webm", "wmv", "wtv", "y4m"
    };

    // All 38 Audio formats (OpenPlayer Windows extensions.txt + lossless/surround/mobile codecs)
    public static final String[] AUDIO_EXT = {
        "3ga", "aac", "ac3", "aif", "aiff", "alac", "amr", "ape", "au", "awb",
        "caf", "dff", "dsf", "dts", "dtshd", "eac3", "flac", "m4a", "m4b", "m4p",
        "mid", "midi", "mka", "mp1", "mp2", "mp3", "mpa", "mpc", "oga", "ogg",
        "opus", "pcm", "ra", "ram", "spx", "tak", "truehd", "tta", "wav", "weba",
        "wma", "wv"
    };

    // All 11 Subtitle & Synced Lyrics formats
    public static final String[] SUBTITLE_EXT = {
        "ass", "dfxp", "idx", "lrc", "sami", "smi", "srt", "ssa", "sub", "sup", "ttml", "vtt"
    };

    // Playlist formats
    public static final String[] PLAYLIST_EXT = {
        "m3u", "m3u8", "pls", "xspf"
    };

    private static final Set<String> VIDEO_SET = new HashSet<>(Arrays.asList(VIDEO_EXT));
    private static final Set<String> AUDIO_SET = new HashSet<>(Arrays.asList(AUDIO_EXT));
    private static final Set<String> SUB_SET = new HashSet<>(Arrays.asList(SUBTITLE_EXT));
    private static final Set<String> LOSSLESS_SET = new HashSet<>(Arrays.asList(
        "flac", "wav", "alac", "ape", "wv", "dsf", "dff", "aiff", "aif", "tak", "tta", "caf", "pcm", "truehd", "dtshd"
    ));

    private MediaFormats() {}

    public static String ext(String name) {
        if (name == null) return "";
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        int k = name.lastIndexOf('.');
        return k >= 0 ? name.substring(k + 1).toLowerCase(Locale.US).trim() : "";
    }

    public static String stripExt(String name) {
        if (name == null) return "";
        int k = name.lastIndexOf('.');
        return k > 0 ? name.substring(0, k) : name;
    }

    public static boolean isVideoExt(String e) {
        return VIDEO_SET.contains(e);
    }

    public static boolean isAudioExt(String e) {
        return AUDIO_SET.contains(e);
    }

    public static boolean isSubtitleExt(String e) {
        return SUB_SET.contains(e);
    }

    public static boolean isLossless(String nameOrUri) {
        return LOSSLESS_SET.contains(ext(nameOrUri));
    }

    /**
     * Determines whether a URI/filename is "video", "audio", or null.
     * Falls back to magic-byte header inspection if extension and MIME type are ambiguous.
     */
    public static String detectKind(ContentResolver cr, Uri u, String name) {
        String e = ext(name);
        if (e.isEmpty() && u != null) e = ext(u.getPath());
        if (VIDEO_SET.contains(e)) return "video";
        if (AUDIO_SET.contains(e)) return "audio";

        String mime = null;
        if (cr != null && u != null) {
            try { mime = cr.getType(u); } catch (Exception ignored) {}
        }
        if (mime != null) {
            mime = mime.toLowerCase(Locale.US);
            if (mime.startsWith("video/") || mime.contains("matroska") || mime.contains("mp2t") || mime.contains("webm")) return "video";
            if (mime.startsWith("audio/") || mime.equals("application/ogg") || mime.equals("application/x-ogg") || mime.equals("application/x-flac")) return "audio";
        }

        // Magic-byte sniffing for extensionless or raw content:// streams
        if (cr != null && u != null) {
            try (InputStream in = cr.openInputStream(u)) {
                if (in != null) {
                    byte[] h = new byte[16];
                    int n = in.read(h);
                    if (n >= 12) {
                        // ID3 / FLAC / OggS / RIFF WAVE / fLaC / DSD
                        if ((h[0] == 'I' && h[1] == 'D' && h[2] == '3') ||
                            (h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') ||
                            (h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S') ||
                            (h[0] == 'D' && h[1] == 'S' && h[2] == 'D' && h[3] == ' ') ||
                            (h[0] == 'M' && h[1] == 'A' && h[2] == 'C' && h[3] == ' ')) {
                            return "audio";
                        }
                        // EBML (MKV/WebM) -> 0x1A 0x45 0xDF 0xA3
                        if ((h[0] & 0xFF) == 0x1A && (h[1] & 0xFF) == 0x45 && (h[2] & 0xFF) == 0xDF && (h[3] & 0xFF) == 0xA3) {
                            return "video";
                        }
                        // ISO BMFF ftyp (MP4/M4A/MOV/3GP)
                        if (h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') {
                            String brand = new String(h, 8, 4);
                            if ("M4A ".equals(brand) || "M4B ".equals(brand)) return "audio";
                            return "video";
                        }
                        // RIFF (WAV vs AVI)
                        if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F') {
                            if (h[8] == 'A' && h[9] == 'V' && h[10] == 'I') return "video";
                            return "audio";
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    public static String badgeFor(String name, String kind) {
        String e = ext(name).toUpperCase(Locale.US);
        if (e.isEmpty()) return "video".equals(kind) ? "VIDEO" : "AUDIO";
        return e;
    }

    public static JSONObject catalogJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("video", new JSONArray(Arrays.asList(VIDEO_EXT)));
            o.put("audio", new JSONArray(Arrays.asList(AUDIO_EXT)));
            o.put("subtitle", new JSONArray(Arrays.asList(SUBTITLE_EXT)));
            o.put("playlist", new JSONArray(Arrays.asList(PLAYLIST_EXT)));
            o.put("totalCount", VIDEO_EXT.length + AUDIO_EXT.length + SUBTITLE_EXT.length + PLAYLIST_EXT.length);
        } catch (Exception ignored) {}
        return o;
    }
}
