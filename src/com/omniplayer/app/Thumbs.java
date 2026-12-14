package com.omniplayer.app;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Generates and caches cover art for songs and preview frames for videos as
 * compact JPEGs on disk so large playlists and libraries scroll smoothly.
 * Automatically adapts decode dimensions, JPEG quality, thread count, and disk cache cap
 * for low-RAM devices (ActivityManager.isLowRamDevice() / <= 2 GB RAM).
 */
final class Thumbs {
    interface Done { void got(Bitmap b); }
    interface DoneData { void got(String dataUrl); }

    private static volatile ExecutorService pool;
    private static volatile Boolean lowRamCached;
    private static volatile long lastTrimAt = 0L;

    private Thumbs() {}

    static boolean isLowRam(Context c) {
        if (lowRamCached != null) return lowRamCached;
        boolean low = false;
        if (c != null) {
            try {
                ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    low = am.isLowRamDevice();
                    if (!low) {
                        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                        am.getMemoryInfo(mi);
                        if (mi.totalMem > 0 && mi.totalMem <= 2_300_000_000L) low = true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        lowRamCached = low;
        return low;
    }

    private static synchronized ExecutorService executor(Context c) {
        if (pool == null) {
            int threads = isLowRam(c) ? 1 : 3;
            pool = Executors.newFixedThreadPool(threads);
        }
        return pool;
    }

    static int adaptSize(Context c, int requestedSize) {
        if (!isLowRam(c)) return requestedSize;
        return requestedSize > 320 ? 320 : Math.min(requestedSize, 120);
    }

    static File cacheFile(Context c, String uri, int size) {
        File dir = new File(c.getCacheDir(), "thumbs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, sha1(uri) + "_" + size + ".jpg");
    }

    static void get(Context c, String uri, String kind, int size, Done d) {
        if (M3uParser.isNetworkStream(uri)) { d.got(null); return; }
        int sz = adaptSize(c, size);
        executor(c).execute(() -> d.got(load(c, uri, kind, sz)));
    }

    static void getData(Context c, String uri, String kind, int size, DoneData d) {
        if (M3uParser.isNetworkStream(uri)) { d.got(""); return; }
        int sz = adaptSize(c, size);
        executor(c).execute(() -> {
            try {
                File f = cacheFile(c, uri, sz);
                if (!f.exists()) load(c, uri, kind, sz);
                if (f.exists() && f.length() > 0) {
                    d.got("data:image/jpeg;base64," + Base64.encodeToString(Files.readAllBytes(f.toPath()), Base64.NO_WRAP));
                    return;
                }
            } catch (Throwable ignored) {}
            d.got("");
        });
    }

    static Bitmap load(Context c, String uri, String kind, int size) {
        if (M3uParser.isNetworkStream(uri)) return null;
        File f = cacheFile(c, uri, size);
        if (f.exists()) {
            if (f.length() == 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            if (isLowRam(c)) opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
            if (b != null) return b;
        }
        Bitmap b = null;
        Uri u = Uri.parse(uri);
        if (Build.VERSION.SDK_INT >= 29 && "content".equals(u.getScheme())) {
            try { b = c.getContentResolver().loadThumbnail(u, new Size(size, size), null); } catch (Throwable ignored) {}
        }
        if (b == null) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(c, u);
                byte[] pic = r.getEmbeddedPicture();
                if (pic != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                    o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / Math.max(1, size));
                    o.inJustDecodeBounds = false;
                    if (isLowRam(c)) o.inPreferredConfig = Bitmap.Config.RGB_565;
                    b = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                } else if ("video".equals(kind)) {
                    b = r.getFrameAtTime(5_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (b == null) b = r.getFrameAtTime();
                }
            } catch (Throwable ignored) {
            } finally {
                try { r.release(); } catch (Throwable ignored) {}
            }
        }
        if (b != null) {
            float s = (float) size / Math.max(1, Math.max(b.getWidth(), b.getHeight()));
            if (s < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
                if (scaled != b) b.recycle();
                b = scaled;
            }
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            if (b != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, isLowRam(c) ? 70 : 82, bo);
                out.write(bo.toByteArray());
            }
        } catch (Throwable ignored) {}
        maybeTrimCache(c);
        return b;
    }

    private static void maybeTrimCache(Context c) {
        long now = System.currentTimeMillis();
        if (now - lastTrimAt < 30_000L) return;
        lastTrimAt = now;
        try {
            File dir = new File(c.getCacheDir(), "thumbs");
            File[] files = dir.listFiles();
            if (files == null || files.length < 40) return;
            long maxBytes = isLowRam(c) ? (10L << 20) : (32L << 20);
            long total = 0;
            for (File f : files) total += f.length();
            if (total <= maxBytes) return;
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));
            for (File f : files) {
                total -= f.length();
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                if (total <= maxBytes * 3 / 4) break;
            }
        } catch (Throwable ignored) {}
    }

    static String sha1(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }
}
