package com.omniplayer.app;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

/**
 * Real Media File Management Engine for Mit3'mr Player:
 * - Resolves true phone storage path, folder name, and MediaStore URI for any video/audio file
 * - Sanitizes & constructs safe renamed filenames while preserving media extensions
 * - Resolves shareable content:// URIs and accurate MIME types for Android ACTION_SEND
 */
public final class MediaFileManager {
    private MediaFileManager() {}

    public static final class LocationInfo {
        public String uri = "";
        public String mediaStoreUri = "";
        public String fileName = "";
        public String baseName = "";
        public String ext = "";
        public String folder = "";
        public String fullPath = "";
        public long sizeBytes = 0L;
        public boolean canRename = false;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("uri", uri)
                        .put("mediaStoreUri", mediaStoreUri)
                        .put("fileName", fileName)
                        .put("baseName", baseName)
                        .put("ext", ext)
                        .put("folder", folder)
                        .put("fullPath", fullPath)
                        .put("sizeBytes", sizeBytes)
                        .put("sizeText", sizeBytes > 0 ? formatBytes(sizeBytes) : "")
                        .put("canRename", canRename);
            } catch (Exception ignored) {}
            return o;
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1073741824L) return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1048576L) return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
        if (bytes >= 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }

    /**
     * Sanitizes a user-provided new filename and preserves the original file extension
     * so renaming a video or audio file never accidentally breaks its format.
     * Returns null if the requested name is empty or invalid after sanitization.
     */
    public static String buildSanitizedFilename(String currentFileName, String requestedNewName) {
        if (requestedNewName == null) return null;
        // Strip path separators, filesystem-illegal characters, and control characters
        String clean = requestedNewName
                .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        // Strip leading/trailing dots that create hidden or invalid filenames
        while (clean.startsWith(".")) clean = clean.substring(1).trim();
        while (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1).trim();
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) return null;
        if (clean.length() > 140) clean = clean.substring(0, 140).trim();

        String origExt = MediaFormats.ext(currentFileName);
        if (origExt.isEmpty()) return clean;

        String suffix = "." + origExt;
        if (clean.toLowerCase(Locale.US).endsWith(suffix.toLowerCase(Locale.US))) {
            String stem = clean.substring(0, clean.length() - suffix.length()).trim();
            if (stem.isEmpty()) return null;
            return stem + suffix;
        }
        return clean + suffix;
    }

    /**
     * Decodes Android ExternalStorage SAF document IDs (e.g., "primary:Movies/Folder/clip.mp4")
     * into real human-readable phone storage paths ("/storage/emulated/0/Movies/Folder/clip.mp4").
     */
    public static String decodeExternalStorageDocumentId(String docId) {
        if (docId == null || !docId.contains(":")) return null;
        int colon = docId.indexOf(':');
        String vol = docId.substring(0, colon);
        String rel = docId.substring(colon + 1);
        while (rel.startsWith("/")) rel = rel.substring(1);
        if ("primary".equalsIgnoreCase(vol)) {
            return "/storage/emulated/0/" + rel;
        }
        if (!vol.isEmpty()) {
            return "/storage/" + vol + "/" + rel;
        }
        return null;
    }

    /** Resolves exact MIME type for sharing via Intent.ACTION_SEND. */
    public static String resolveMimeType(Context ctx, Uri u, String fileName, String kind) {
        if (ctx != null && u != null && "content".equals(u.getScheme())) {
            try {
                String t = ctx.getContentResolver().getType(u);
                if (t != null && !t.isEmpty() && !"*/*".equals(t) && !"application/octet-stream".equals(t)) {
                    return t;
                }
            } catch (Exception ignored) {}
        }
        String ext = MediaFormats.ext(fileName);
        if (!ext.isEmpty()) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.US));
            if (m != null && !m.isEmpty()) return m;
        }
        return "video".equals(kind) ? "video/*" : "audio/*";
    }

    /**
     * Resolves genuine phone storage path, folder name, size, and MediaStore URI for any media URI.
     */
    public static LocationInfo resolveLocation(Context ctx, String uriStr, String fallbackTitle, String kind) {
        LocationInfo info = new LocationInfo();
        if (uriStr == null || uriStr.isEmpty()) return info;
        info.uri = uriStr;
        Uri u = Uri.parse(uriStr);

        if ("file".equals(u.getScheme()) && u.getPath() != null) {
            File f = new File(u.getPath());
            info.fileName = f.getName();
            info.ext = MediaFormats.ext(info.fileName);
            info.baseName = MediaFormats.stripExt(info.fileName);
            info.fullPath = f.getAbsolutePath();
            File parent = f.getParentFile();
            info.folder = parent != null ? parent.getName() : "";
            info.sizeBytes = f.exists() ? f.length() : 0L;
            info.canRename = f.exists() && parent != null && parent.canWrite();
            return info;
        }

        if (ctx == null) return info;

        // 1. Read DISPLAY_NAME & SIZE from ContentResolver
        try (Cursor c = ctx.getContentResolver().query(u,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (c.getString(0) != null) info.fileName = c.getString(0);
                if (!c.isNull(1)) info.sizeBytes = c.getLong(1);
            }
        } catch (Exception ignored) {}

        if (info.fileName.isEmpty()) {
            String seg = u.getLastPathSegment();
            if (seg != null) {
                int slash = seg.lastIndexOf('/');
                info.fileName = slash >= 0 ? seg.substring(slash + 1) : seg;
            }
            if (info.fileName.isEmpty() && fallbackTitle != null) info.fileName = fallbackTitle;
        }
        info.ext = MediaFormats.ext(info.fileName);
        info.baseName = MediaFormats.stripExt(info.fileName);

        // 2. Direct MediaStore metadata lookup if authority is "media"
        if ("media".equals(u.getAuthority())) {
            info.mediaStoreUri = uriStr;
            info.canRename = true;
            populateFromMediaStoreUri(ctx, u, info);
        }

        // 3. SAF ExternalStorage document ID decoding (e.g. primary:Movies/Clips/vid.mp4)
        if ("com.android.externalstorage.documents".equals(u.getAuthority())) {
            try {
                String docId = DocumentsContract.getDocumentId(u);
                String decoded = decodeExternalStorageDocumentId(docId);
                if (decoded != null && !decoded.isEmpty()) {
                    info.fullPath = decoded;
                    int slash = decoded.lastIndexOf('/');
                    if (slash > 0) {
                        String dir = decoded.substring(0, slash);
                        int prevSlash = dir.lastIndexOf('/');
                        info.folder = prevSlash >= 0 ? dir.substring(prevSlash + 1) : dir;
                    }
                    info.canRename = true;
                }
            } catch (Exception ignored) {}
        }

        // 4. If not yet matched to MediaStore, look up matching MediaStore row by DISPLAY_NAME (and size)
        if (info.mediaStoreUri.isEmpty() && !info.fileName.isEmpty()) {
            Uri matched = findMediaStoreUri(ctx, info.fileName, info.sizeBytes, kind);
            if (matched != null) {
                info.mediaStoreUri = matched.toString();
                info.canRename = true;
                if (info.fullPath.isEmpty()) {
                    populateFromMediaStoreUri(ctx, matched, info);
                }
            }
        }

        // 5. Fallback for SAF providers that support DocumentsContract.renameDocument
        if (!info.canRename && "content".equals(u.getScheme())) {
            try {
                if (DocumentsContract.isDocumentUri(ctx, u)) {
                    try (Cursor c = ctx.getContentResolver().query(u,
                            new String[]{DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
                        if (c != null && c.moveToFirst()) {
                            int flags = c.getInt(0);
                            if ((flags & DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0) {
                                info.canRename = true;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

        if (info.fullPath.isEmpty()) {
            info.fullPath = info.folder.isEmpty() ? info.fileName : (info.folder + "/" + info.fileName);
        }
        return info;
    }

    private static void populateFromMediaStoreUri(Context ctx, Uri msUri, LocationInfo info) {
        String pathCol = Build.VERSION.SDK_INT >= 29 ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
        String[] cols = Build.VERSION.SDK_INT >= 29
                ? new String[]{MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE}
                : new String[]{MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE};
        try (Cursor c = ctx.getContentResolver().query(msUri, cols, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String dName = c.getString(0);
                if (dName != null && !dName.isEmpty()) {
                    info.fileName = dName;
                    info.ext = MediaFormats.ext(dName);
                    info.baseName = MediaFormats.stripExt(dName);
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    String rel = c.getString(1);
                    String data = c.getString(2);
                    long sz = c.getLong(3);
                    if (sz > 0) info.sizeBytes = sz;
                    if (data != null && !data.isEmpty()) {
                        info.fullPath = data;
                    } else if (rel != null) {
                        info.fullPath = "/storage/emulated/0/" + rel + info.fileName;
                    }
                    if (rel != null && !rel.isEmpty()) {
                        String trimmed = rel.replaceAll("/+$", "");
                        int k = trimmed.lastIndexOf('/');
                        info.folder = k >= 0 ? trimmed.substring(k + 1) : trimmed;
                    }
                } else {
                    String data = c.getString(1);
                    long sz = c.getLong(2);
                    if (sz > 0) info.sizeBytes = sz;
                    if (data != null && !data.isEmpty()) {
                        info.fullPath = data;
                        int k = data.lastIndexOf('/');
                        if (k > 0) {
                            String dir = data.substring(0, k);
                            int p = dir.lastIndexOf('/');
                            info.folder = p >= 0 ? dir.substring(p + 1) : dir;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private static Uri findMediaStoreUri(Context ctx, String displayName, long sizeBytes, String kind) {
        boolean vid = "video".equals(kind);
        String perm = Build.VERSION.SDK_INT >= 33
                ? (vid ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_MEDIA_AUDIO)
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) return null;

        Uri base = vid ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String sel = sizeBytes > 0
                ? MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.SIZE + "=?"
                : MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        String[] args = sizeBytes > 0
                ? new String[]{displayName, String.valueOf(sizeBytes)}
                : new String[]{displayName};
        try (Cursor c = ctx.getContentResolver().query(base, new String[]{MediaStore.MediaColumns._ID}, sel, args, null)) {
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(base, c.getLong(0));
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Renames a local file:// file directly on disk without overwriting existing files,
     * verifying the renamed file exists before returning it.
     */
    public static File renameLocalFile(File oldFile, String requestedNewName) throws Exception {
        if (oldFile == null || !oldFile.exists() || !oldFile.isFile()) {
            throw new IllegalStateException("Source file does not exist");
        }
        String newFullName = buildSanitizedFilename(oldFile.getName(), requestedNewName);
        if (newFullName == null) {
            throw new IllegalArgumentException("Invalid file name");
        }
        if (newFullName.equals(oldFile.getName())) {
            return oldFile;
        }
        File parent = oldFile.getParentFile();
        if (parent == null) throw new IllegalStateException("No parent directory");
        File target = new File(parent, newFullName);
        if (target.exists()) {
            throw new IllegalStateException("Target filename already exists");
        }
        if (!oldFile.renameTo(target) || !target.exists()) {
            throw new IllegalStateException("File rename failed");
        }
        return target;
    }
}
