package com.omniplayer.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-Featured IPTV / Live Broadcast M3U & M3U8 Playlist Parser and Persistence Engine.
 * Supports:
 * - #EXTM3U / #EXTINF attributes: tvg-id, tvg-name, tvg-logo, group-title
 * - #EXTGRP group tags
 * - #EXTVLCOPT:http-user-agent=... and http-referrer=...
 * - Live HTTP/HTTPS/RTSP/RTMP streams (HLS .m3u8, MPEG-TS, DASH .mpd) and local entries
 */
public final class M3uParser {
    private static final Pattern ATTR_PATTERN = Pattern.compile("([a-zA-Z0-9_-]+)=\"([^\"]*)\"");

    public static final class Channel {
        public String url;
        public String name;
        public String group;
        public String logo;
        public String userAgent;
        public String referrer;
        public boolean isLive;

        public Channel(String url, String name, String group, String logo, String userAgent, String referrer, boolean isLive) {
            this.url = url;
            this.name = name;
            this.group = group == null ? "" : group;
            this.logo = logo == null ? "" : logo;
            this.userAgent = userAgent == null ? "" : userAgent;
            this.referrer = referrer == null ? "" : referrer;
            this.isLive = isLive;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("uri", url)
                        .put("title", name)
                        .put("group", group)
                        .put("logo", logo)
                        .put("userAgent", userAgent)
                        .put("referrer", referrer)
                        .put("kind", "video")
                        .put("live", isLive)
                        .put("badge", isLive ? "LIVE" : MediaFormats.badgeFor(url, "video"));
            } catch (Exception ignored) {}
            return o;
        }
    }

    private M3uParser() {}

    public static boolean isNetworkStream(String uri) {
        if (uri == null) return false;
        String l = uri.trim().toLowerCase(Locale.US);
        return l.startsWith("http://") || l.startsWith("https://")
                || l.startsWith("rtsp://") || l.startsWith("rtmp://")
                || l.startsWith("mms://") || l.startsWith("udp://");
    }

    public static List<Channel> parse(String content) {
        List<Channel> out = new ArrayList<>();
        if (content == null || content.trim().isEmpty()) return out;

        String pendingName = null;
        String pendingGroup = "";
        String pendingLogo = "";
        String pendingUa = "";
        String pendingRef = "";

        try (BufferedReader br = new BufferedReader(new StringReader(content))) {
            String raw;
            while ((raw = br.readLine()) != null) {
                String line = raw.replace("\uFEFF", "").trim();
                if (line.isEmpty()) continue;

                if (line.startsWith("#EXTINF")) {
                    // Extract quoted attributes before the display name comma
                    int commaIdx = findUnquotedComma(line);
                    String metaPart = commaIdx >= 0 ? line.substring(0, commaIdx) : line;
                    String titlePart = commaIdx >= 0 ? line.substring(commaIdx + 1).trim() : "";

                    String tvgName = "";
                    Matcher m = ATTR_PATTERN.matcher(metaPart);
                    while (m.find()) {
                        String key = m.group(1).toLowerCase(Locale.US);
                        String val = m.group(2).trim();
                        if ("group-title".equals(key) && !val.isEmpty()) pendingGroup = val;
                        else if ("tvg-logo".equals(key)) pendingLogo = val;
                        else if ("tvg-name".equals(key) && !val.isEmpty()) tvgName = val;
                    }
                    pendingName = !titlePart.isEmpty() ? titlePart : (!tvgName.isEmpty() ? tvgName : null);
                    continue;
                }

                if (line.startsWith("#EXTGRP:")) {
                    String g = line.substring("#EXTGRP:".length()).trim();
                    if (!g.isEmpty()) pendingGroup = g;
                    continue;
                }

                if (line.startsWith("#EXTVLCOPT:")) {
                    String opt = line.substring("#EXTVLCOPT:".length()).trim();
                    String low = opt.toLowerCase(Locale.US);
                    if (low.startsWith("http-user-agent=")) {
                        pendingUa = opt.substring("http-user-agent=".length()).trim();
                    } else if (low.startsWith("http-referrer=")) {
                        pendingRef = opt.substring("http-referrer=".length()).trim();
                    }
                    continue;
                }

                if (line.startsWith("#")) continue;

                // Support pipe-separated headers used in many IPTV M3U playlists: url|User-Agent=...&Referer=...
                String streamUrl = line;
                String ua = pendingUa;
                String ref = pendingRef;
                int pipeIdx = line.indexOf('|');
                if (pipeIdx > 0 && isNetworkStream(line.substring(0, pipeIdx))) {
                    streamUrl = line.substring(0, pipeIdx).trim();
                    String headerTail = line.substring(pipeIdx + 1);
                    for (String kv : headerTail.split("&")) {
                        int eq = kv.indexOf('=');
                        if (eq <= 0) continue;
                        String k = kv.substring(0, eq).trim().toLowerCase(Locale.US);
                        String v = kv.substring(eq + 1).trim();
                        if ("user-agent".equals(k)) ua = v;
                        else if ("referer".equals(k) || "referrer".equals(k)) ref = v;
                    }
                }

                boolean net = isNetworkStream(streamUrl);
                if (!net && !streamUrl.startsWith("content://") && !streamUrl.startsWith("file://") && !streamUrl.startsWith("/")) {
                    // Skip non-playable relative computer paths
                    pendingName = null; pendingGroup = ""; pendingLogo = ""; pendingUa = ""; pendingRef = "";
                    continue;
                }
                if (streamUrl.startsWith("/")) {
                    streamUrl = "file://" + streamUrl;
                }

                String displayTitle = (pendingName != null && !pendingName.isEmpty())
                        ? pendingName
                        : deriveTitleFromUrl(streamUrl, out.size() + 1);

                out.add(new Channel(streamUrl, displayTitle, pendingGroup, pendingLogo, ua, ref, net));
                pendingName = null;
                pendingGroup = "";
                pendingLogo = "";
                pendingUa = "";
                pendingRef = "";
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static int findUnquotedComma(String s) {
        boolean inQuotes = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            else if (c == ',' && !inQuotes) return i;
        }
        return -1;
    }

    private static String deriveTitleFromUrl(String url, int num) {
        int q = url.indexOf('?');
        String clean = q > 0 ? url.substring(0, q) : url;
        int slash = clean.lastIndexOf('/');
        String seg = (slash >= 0 && slash < clean.length() - 1) ? clean.substring(slash + 1) : "";
        String stripped = MediaFormats.stripExt(seg);
        return stripped.isEmpty() ? ("Channel " + num) : stripped;
    }

    public static JSONArray toJsonArray(List<Channel> channels) {
        JSONArray arr = new JSONArray();
        if (channels != null) {
            for (Channel c : channels) arr.put(c.toJson());
        }
        return arr;
    }

    public static void saveChannels(File storeFile, List<Channel> channels) throws Exception {
        byte[] data = toJsonArray(channels).toString().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(storeFile)) {
            fos.write(data);
            fos.flush();
        }
    }

    public static JSONArray loadSavedChannels(File storeFile) {
        if (storeFile == null || !storeFile.exists() || storeFile.length() == 0) return new JSONArray();
        try (FileInputStream fis = new FileInputStream(storeFile);
             BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return new JSONArray(sb.toString());
        } catch (Exception e) {
            return new JSONArray();
        }
    }
}
