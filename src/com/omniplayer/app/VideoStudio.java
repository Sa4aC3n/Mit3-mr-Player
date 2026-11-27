package com.omniplayer.app;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 2: Cinematic Video & Audio Studio for Mit3'mr Player.
 * 1. Instant Frame Snapshot: Extracts the exact video frame at the current timestamp
 *    and saves a verified JPEG to Pictures/Mit3mrPlayer via MediaStore.
 * 2. Lossless A-B Clip Cutter & Exporter: Remuxes the active A-B loop range into a brand-new
 *    standalone media file (.mp4 / .m4a) using MediaExtractor + MediaMuxer without altering
 *    the user's original file, and verifies output integrity before reporting success.
 */
public final class VideoStudio {

    private VideoStudio() {}

    public static boolean validateClipRange(long startMs, long endMs, long durationMs) {
        if (startMs < 0 || endMs <= startMs + 400) return false;
        if (durationMs > 0 && startMs >= durationMs) return false;
        return true;
    }

    public static String cleanBaseName(String title) {
        if (title == null || title.trim().isEmpty()) return "Media";
        String s = title.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (s.length() > 36) s = s.substring(0, 36).trim();
        return s.isEmpty() ? "Media" : s;
    }

    public static String buildSnapshotFilename(String title, long posMs) {
        long sec = Math.max(0, posMs / 1000);
        return String.format(Locale.US, "Mit3mr_%s_%02dm%02ds.jpg", cleanBaseName(title), sec / 60, sec % 60);
    }

    public static String buildClipFilename(String title, long startMs, long endMs, String kind) {
        long s1 = Math.max(0, startMs / 1000);
        long s2 = Math.max(s1 + 1, endMs / 1000);
        String ext = "video".equals(kind) ? "mp4" : "m4a";
        return String.format(Locale.US, "Mit3mr_Clip_%s_%ds-%ds.%s", cleanBaseName(title), s1, s2, ext);
    }

    /**
     * Captures the current video frame at posMs, writes it as a new JPEG in Pictures/Mit3mrPlayer,
     * and verifies the saved file exists and is non-empty before returning the filename.
     */
    public static String captureSnapshot(Context ctx, String uriStr, String title, long posMs) throws Exception {
        if (ctx == null || uriStr == null || uriStr.isEmpty()) {
            throw new IllegalArgumentException("Invalid video source");
        }
        Uri u = Uri.parse(uriStr);
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        Bitmap frame = null;
        ParcelFileDescriptor pfd = null;
        try {
            try {
                pfd = ctx.getContentResolver().openFileDescriptor(u, "r");
                if (pfd != null) mmr.setDataSource(pfd.getFileDescriptor());
                else mmr.setDataSource(ctx, u);
            } catch (Exception e) {
                mmr.setDataSource(ctx, u);
            }
            long posUs = Math.max(0, posMs) * 1000L;
            if (Build.VERSION.SDK_INT >= 27) {
                frame = mmr.getScaledFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST, 1920, 1080);
            }
            if (frame == null) {
                frame = mmr.getFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
            if (frame == null) {
                frame = mmr.getFrameAtTime();
            }
        } finally {
            try { mmr.release(); } catch (Throwable ignored) {}
            try { if (pfd != null) pfd.close(); } catch (Throwable ignored) {}
        }

        if (frame == null || frame.getWidth() <= 0 || frame.getHeight() <= 0) {
            throw new IllegalStateException("Could not decode video frame");
        }

        String fileName = buildSnapshotFilename(title, posMs);
        ContentResolver cr = ctx.getContentResolver();

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Mit3mrPlayer");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);

            Uri outUri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (outUri == null) throw new IllegalStateException("MediaStore insert failed");

            try (OutputStream os = cr.openOutputStream(outUri)) {
                if (os == null || !frame.compress(Bitmap.CompressFormat.JPEG, 94, os)) {
                    throw new IllegalStateException("Failed to encode JPEG");
                }
                os.flush();
            }

            cv.clear();
            cv.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(outUri, cv, null, null);

            // Rule 3 Verification: Re-open and confirm non-empty image bytes exist
            try (InputStream verify = cr.openInputStream(outUri)) {
                byte[] hdr = new byte[16];
                if (verify == null || verify.read(hdr) < 8) {
                    throw new IllegalStateException("Saved snapshot verification failed");
                }
            }
            return "Pictures/Mit3mrPlayer/" + fileName;
        } else {
            File dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Mit3mrPlayer");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File outFile = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                if (!frame.compress(Bitmap.CompressFormat.JPEG, 94, fos)) {
                    throw new IllegalStateException("Failed to write JPEG");
                }
                fos.flush();
            }
            if (!outFile.exists() || outFile.length() < 128) {
                throw new IllegalStateException("Snapshot file verification failed");
            }
            return outFile.getAbsolutePath();
        }
    }

    /**
     * Losslessly cuts and remuxes the active A-B range [startMs, endMs] into a new standalone
     * MP4/M4A file without re-encoding or modifying the original file.
     */
    @SuppressLint("WrongConstant")
    public static String exportAbClip(Context ctx, String uriStr, String title, String kind, long startMs, long endMs) throws Exception {
        if (!validateClipRange(startMs, endMs, -1)) {
            throw new IllegalArgumentException("Invalid A-B range");
        }
        Uri u = Uri.parse(uriStr);
        File tempOut = new File(ctx.getCacheDir(), "clip_" + System.currentTimeMillis() + ".mp4");
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        ParcelFileDescriptor pfd = null;

        try {
            try {
                pfd = ctx.getContentResolver().openFileDescriptor(u, "r");
                if (pfd != null) extractor.setDataSource(pfd.getFileDescriptor());
                else extractor.setDataSource(ctx, u, null);
            } catch (Exception e) {
                extractor.setDataSource(ctx, u, null);
            }

            int trackCount = extractor.getTrackCount();
            muxer = new MediaMuxer(tempOut.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> indexMap = new HashMap<>();
            int maxBufferSize = 256 * 1024;

            for (int i = 0; i < trackCount; i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    try {
                        int dstIndex = muxer.addTrack(format);
                        indexMap.put(i, dstIndex);
                        extractor.selectTrack(i);
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxBufferSize = Math.max(maxBufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                        }
                    } catch (Exception ignored) {
                        // Skip tracks incompatible with MP4 muxer (e.g. non-standard subtitle tracks)
                        extractor.unselectTrack(i);
                    }
                }
            }

            if (indexMap.isEmpty()) {
                throw new IllegalStateException("Container format cannot be remuxed directly to MP4");
            }

            long startUs = startMs * 1000L;
            long endUs = endMs * 1000L;
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);

            muxer.start();
            ByteBuffer buf = ByteBuffer.allocate(Math.min(maxBufferSize, 4 * 1024 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long firstPtsUs = -1;
            int samplesWritten = 0;

            while (true) {
                int trackIndex = extractor.getSampleTrackIndex();
                if (trackIndex < 0) break;
                Integer dstTrack = indexMap.get(trackIndex);
                if (dstTrack == null) {
                    extractor.advance();
                    continue;
                }
                info.offset = 0;
                info.size = extractor.readSampleData(buf, 0);
                if (info.size < 0) break;

                long sampleTimeUs = extractor.getSampleTime();
                if (sampleTimeUs > endUs) break;

                if (sampleTimeUs >= startUs || firstPtsUs >= 0) {
                    if (firstPtsUs < 0) firstPtsUs = sampleTimeUs;
                    info.presentationTimeUs = Math.max(0, sampleTimeUs - firstPtsUs);
                    info.flags = extractor.getSampleFlags();
                    muxer.writeSampleData(dstTrack, buf, info);
                    samplesWritten++;
                }
                extractor.advance();
            }

            muxer.stop();
            muxer.release();
            muxer = null;

            if (samplesWritten == 0 || !tempOut.exists() || tempOut.length() < 256) {
                throw new IllegalStateException("No media samples found in selected A-B window");
            }

            // Copy verified clip to user's MediaStore Movies or Music folder as a brand-new file
            String fileName = buildClipFilename(title, startMs, endMs, kind);
            boolean isVideo = "video".equals(kind);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, isVideo ? "video/mp4" : "audio/mp4");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        (isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC) + "/Mit3mrPlayer");
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri collection = isVideo ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                Uri outUri = cr.insert(collection, cv);
                if (outUri == null) throw new IllegalStateException("Could not create output file in MediaStore");

                try (FileInputStream fis = new FileInputStream(tempOut);
                     OutputStream os = cr.openOutputStream(outUri)) {
                    if (os == null) throw new IllegalStateException("Cannot open destination stream");
                    byte[] copyBuf = new byte[32768];
                    int n;
                    while ((n = fis.read(copyBuf)) > 0) os.write(copyBuf, 0, n);
                    os.flush();
                }

                cv.clear();
                cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(outUri, cv, null, null);

                try (InputStream verify = cr.openInputStream(outUri)) {
                    if (verify == null || verify.read() < 0) {
                        throw new IllegalStateException("Exported clip verification failed");
                    }
                }
                return (isVideo ? "Movies" : "Music") + "/Mit3mrPlayer/" + fileName;
            } else {
                File dir = new File(ctx.getExternalFilesDir(isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC), "Mit3mrPlayer");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                File finalFile = new File(dir, fileName);
                try (FileInputStream fis = new FileInputStream(tempOut);
                     FileOutputStream fos = new FileOutputStream(finalFile)) {
                    byte[] copyBuf = new byte[32768];
                    int n;
                    while ((n = fis.read(copyBuf)) > 0) fos.write(copyBuf, 0, n);
                    fos.flush();
                }
                if (!finalFile.exists() || finalFile.length() < 256) {
                    throw new IllegalStateException("Exported clip verification failed");
                }
                return finalFile.getAbsolutePath();
            }
        } finally {
            try { extractor.release(); } catch (Throwable ignored) {}
            try { if (muxer != null) muxer.release(); } catch (Throwable ignored) {}
            try { if (pfd != null) pfd.close(); } catch (Throwable ignored) {}
            //noinspection ResultOfMethodCallIgnored
            tempOut.delete();
        }
    }
}
