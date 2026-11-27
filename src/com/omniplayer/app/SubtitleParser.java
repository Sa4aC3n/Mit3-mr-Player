package com.omniplayer.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Universal offline subtitle & lyrics parser supporting:
 * - SubRip (.srt)
 * - WebVTT (.vtt)
 * - Advanced SubStation Alpha (.ass / .ssa)
 * - SAMI (.smi / .sami)
 * - MicroDVD (.sub)
 * - Synced Audio Lyrics (.lrc)
 * Includes automatic charset detection (UTF-8, UTF-16LE/BE, Windows-1256 Arabic, ISO-8859-6).
 */
public final class SubtitleParser {

    public static final class Cue implements Comparable<Cue> {
        public final long startMs;
        public final long endMs;
        public final String text;

        public Cue(long s, long e, String t) {
            this.startMs = s;
            this.endMs = Math.max(s + 500, e);
            this.text = t;
        }

        @Override
        public int compareTo(Cue o) {
            return Long.compare(this.startMs, o.startMs);
        }
    }

    private SubtitleParser() {}

    public static String decodeBytes(byte[] b) {
        if (b == null || b.length == 0) return "";
        // Check BOM
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, StandardCharsets.UTF_8);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        }
        String utf8 = new String(b, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') >= 0) {
            try {
                return new String(b, Charset.forName("windows-1256")); // Arabic Windows-1256 fallback
            } catch (Exception ignored) {}
        }
        return utf8;
    }

    public static byte[] readStream(InputStream in, int maxBytes) throws Exception {
        try (InputStream s = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > maxBytes) break;
            }
            return bo.toByteArray();
        }
    }

    /**
     * Parses any subtitle or LRC format into a JSON array of cues [{s, e, t}]
     * so both the native layer and the WebView renderer can display them immediately.
     */
    public static JSONArray parseToJson(String rawText, String filename) {
        List<Cue> cues = parse(rawText, filename);
        JSONArray arr = new JSONArray();
        try {
            for (Cue c : cues) {
                arr.put(new JSONObject().put("s", c.startMs).put("e", c.endMs).put("t", c.text));
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public static List<Cue> parse(String rawText, String filename) {
        if (rawText == null || rawText.trim().isEmpty()) return Collections.emptyList();
        String ext = MediaFormats.ext(filename);
        String text = rawText.replace("\r\n", "\n").replace('\r', '\n');

        if ("ass".equals(ext) || "ssa".equals(ext) || text.contains("[Events]") || text.contains("Dialogue:")) {
            List<Cue> ass = parseAss(text);
            if (!ass.isEmpty()) return ass;
        }
        if ("lrc".equals(ext) || text.matches("(?s).*\\[\\d{2}:\\d{2}\\.\\d{2,3}\\].*")) {
            List<Cue> lrc = parseLrc(text);
            if (!lrc.isEmpty()) return lrc;
        }
        if ("smi".equals(ext) || "sami".equals(ext) || text.toLowerCase().contains("<sync ")) {
            List<Cue> smi = parseSmi(text);
            if (!smi.isEmpty()) return smi;
        }
        if ("sub".equals(ext) && text.matches("(?s).*\\{\\d+\\}\\{\\d+\\}.*")) {
            List<Cue> sub = parseMicroDvd(text, 23.976);
            if (!sub.isEmpty()) return sub;
        }
        return parseSrtOrVtt(text);
    }

    private static List<Cue> parseSrtOrVtt(String text) {
        List<Cue> out = new ArrayList<>();
        String[] blocks = text.split("\n\\s*\n");
        for (String b : blocks) {
            String[] lines = b.split("\n");
            int arrowLine = -1;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("-->")) {
                    arrowLine = i;
                    break;
                }
            }
            if (arrowLine < 0) continue;
            String[] parts = lines[arrowLine].split("-->");
            if (parts.length < 2) continue;
            long s = parseTimeMs(parts[0].trim());
            String endPart = parts[1].trim().split("\\s+")[0];
            long e = parseTimeMs(endPart);
            if (s < 0 || e < 0) continue;
            StringBuilder sb = new StringBuilder();
            for (int i = arrowLine + 1; i < lines.length; i++) {
                String cl = cleanTags(lines[i]);
                if (!cl.isEmpty()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(cl);
                }
            }
            if (sb.length() > 0) out.add(new Cue(s, e, sb.toString()));
        }
        Collections.sort(out);
        return out;
    }

    private static List<Cue> parseAss(String text) {
        List<Cue> out = new ArrayList<>();
        String[] lines = text.split("\n");
        int startIdx = 1, endIdx = 2, textIdx = 9;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("Format:") && t.contains("Start") && t.contains("Text")) {
                String[] cols = t.substring(7).split(",");
                for (int i = 0; i < cols.length; i++) {
                    String c = cols[i].trim().toLowerCase();
                    if ("start".equals(c)) startIdx = i;
                    else if ("end".equals(c)) endIdx = i;
                    else if ("text".equals(c)) textIdx = i;
                }
            } else if (t.startsWith("Dialogue:")) {
                String body = t.substring(9).trim();
                String[] cols = body.split(",", textIdx + 1);
                if (cols.length > textIdx) {
                    long s = parseTimeMs(cols[startIdx].trim());
                    long e = parseTimeMs(cols[endIdx].trim());
                    String content = cols[textIdx].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ");
                    content = cleanTags(content);
                    if (s >= 0 && e >= 0 && !content.isEmpty()) {
                        out.add(new Cue(s, e, content));
                    }
                }
            }
        }
        Collections.sort(out);
        return out;
    }

    private static List<Cue> parseLrc(String text) {
        List<Cue> temp = new ArrayList<>();
        Pattern p = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\](.*)");
        for (String line : text.split("\n")) {
            Matcher m = p.matcher(line.trim());
            if (m.matches()) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String frac = m.group(3) != null ? m.group(3) : "0";
                long ms = frac.length() == 1 ? Long.parseLong(frac) * 100
                        : frac.length() == 2 ? Long.parseLong(frac) * 10 : Long.parseLong(frac);
                long start = (min * 60 + sec) * 1000 + ms;
                String lyric = cleanTags(m.group(4));
                if (!lyric.isEmpty()) temp.add(new Cue(start, start + 4500, lyric));
            }
        }
        Collections.sort(temp);
        List<Cue> out = new ArrayList<>(temp.size());
        for (int i = 0; i < temp.size(); i++) {
            Cue cur = temp.get(i);
            long end = (i + 1 < temp.size()) ? Math.max(cur.startMs + 500, temp.get(i + 1).startMs - 50) : cur.endMs;
            out.add(new Cue(cur.startMs, end, cur.text));
        }
        return out;
    }

    private static List<Cue> parseSmi(String text) {
        List<Cue> temp = new ArrayList<>();
        Pattern p = Pattern.compile("(?i)<sync\\s+start=(\\d+)[^>]*>(.*?)(?=<sync|</body|$)", Pattern.DOTALL);
        Matcher m = p.matcher(text);
        while (m.find()) {
            long start = Long.parseLong(m.group(1));
            String raw = m.group(2).replaceAll("(?i)<br\\s*/?>", "\n").replace("&nbsp;", " ");
            String clean = cleanTags(raw);
            if (!clean.isEmpty()) temp.add(new Cue(start, start + 4000, clean));
        }
        Collections.sort(temp);
        List<Cue> out = new ArrayList<>(temp.size());
        for (int i = 0; i < temp.size(); i++) {
            Cue cur = temp.get(i);
            long end = (i + 1 < temp.size()) ? Math.max(cur.startMs + 400, temp.get(i + 1).startMs) : cur.endMs;
            out.add(new Cue(cur.startMs, end, cur.text));
        }
        return out;
    }

    private static List<Cue> parseMicroDvd(String text, double fps) {
        List<Cue> out = new ArrayList<>();
        Pattern p = Pattern.compile("\\{(\\d+)\\}\\{(\\d+)\\}(.*)");
        for (String line : text.split("\n")) {
            Matcher m = p.matcher(line.trim());
            if (m.matches()) {
                long f1 = Long.parseLong(m.group(1));
                long f2 = Long.parseLong(m.group(2));
                long s = Math.round((f1 / fps) * 1000);
                long e = Math.round((f2 / fps) * 1000);
                String txt = cleanTags(m.group(3).replace("|", "\n"));
                if (!txt.isEmpty()) out.add(new Cue(s, e, txt));
            }
        }
        Collections.sort(out);
        return out;
    }

    private static long parseTimeMs(String t) {
        Pattern p = Pattern.compile("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})(?:[.,](\\d{1,3}))?");
        Matcher m = p.matcher(t);
        if (!m.find()) return -1;
        long h = m.group(1) != null ? Long.parseLong(m.group(1)) : 0;
        long min = Long.parseLong(m.group(2));
        long s = Long.parseLong(m.group(3));
        String f = m.group(4) != null ? m.group(4) : "0";
        while (f.length() < 3) f += "0";
        long ms = Long.parseLong(f.substring(0, 3));
        return ((h * 3600) + (min * 60) + s) * 1000 + ms;
    }

    private static String cleanTags(String s) {
        if (s == null) return "";
        return s.replaceAll("\\{\\\\[^}]*\\}", "")
                .replaceAll("<[^>]+>", "")
                .trim();
    }

    /** Auto-discovers sidecar subtitle (.srt/.ass/.vtt/.lrc) for local file:// paths. */
    public static File findSidecarSubtitle(String uriStr) {
        try {
            Uri u = Uri.parse(uriStr);
            if (!"file".equals(u.getScheme()) || u.getPath() == null) return null;
            File mediaFile = new File(u.getPath());
            File dir = mediaFile.getParentFile();
            if (dir == null || !dir.exists()) return null;
            String base = MediaFormats.stripExt(mediaFile.getName());
            for (String ext : new String[]{"srt", "ass", "ssa", "vtt", "lrc", "smi", "sub"}) {
                File candidate = new File(dir, base + "." + ext);
                if (candidate.exists() && candidate.isFile()) return candidate;
                File arCandidate = new File(dir, base + ".ar." + ext);
                if (arCandidate.exists() && arCandidate.isFile()) return arCandidate;
            }
        } catch (Exception ignored) {}
        return null;
    }
}
