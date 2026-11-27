package com.omniplayer.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Phase 4: Pharaonic Secret Media Vault for Mit3'mr Player.
 * - 100% Offline private storage vault (inside app-private filesDir/pharaoh_vault, hidden from public MediaStore/Gallery).
 * - Protected by a salted SHA-256 PIN hash.
 * - Imports audio/video files into the vault while verifying file integrity (> 0 bytes) before reporting success.
 * - Plays vaulted files directly inside Mit3'mr Player once unlocked.
 */
public final class VaultManager {

    private static final String SALT = "Mit3mrPharaonicVault2026#Ankh";
    private static final String INDEX_FILE = "vault_index.json";

    private VaultManager() {}

    public static File getVaultDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "pharaoh_vault");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static String hashPin(String pin) {
        if (pin == null || pin.trim().isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((SALT + ":" + pin.trim()).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString((SALT + pin).hashCode());
        }
    }

    public static boolean hasPin(SharedPreferences prefs) {
        return prefs != null && !prefs.getString("vault_pin_hash", "").isEmpty();
    }

    public static void setPin(SharedPreferences prefs, String pin) {
        if (prefs == null || pin == null || pin.trim().length() < 4) {
            throw new IllegalArgumentException("PIN must be at least 4 characters");
        }
        prefs.edit().putString("vault_pin_hash", hashPin(pin)).apply();
    }

    public static boolean verifyPin(SharedPreferences prefs, String pin) {
        if (!hasPin(prefs)) return false;
        String expected = prefs.getString("vault_pin_hash", "");
        return expected.equals(hashPin(pin));
    }

    public static JSONArray listItems(File vaultDir) {
        File idx = new File(vaultDir, INDEX_FILE);
        if (!idx.exists()) return new JSONArray();
        try (FileInputStream fis = new FileInputStream(idx)) {
            byte[] b = SubtitleParser.readStream(fis, 2 << 20);
            JSONArray raw = new JSONArray(new String(b, StandardCharsets.UTF_8));
            JSONArray valid = new JSONArray();
            for (int i = 0; i < raw.length(); i++) {
                JSONObject o = raw.getJSONObject(i);
                File f = new File(vaultDir, o.optString("file", ""));
                if (f.exists() && f.length() > 0) {
                    o.put("uri", Uri.fromFile(f).toString());
                    o.put("size", f.length());
                    valid.put(o);
                }
            }
            return valid;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void saveIndex(File vaultDir, JSONArray items) throws Exception {
        File idx = new File(vaultDir, INDEX_FILE);
        try (FileOutputStream fos = new FileOutputStream(idx)) {
            fos.write(items.toString().getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
    }

    /**
     * Imports an InputStream into the private Pharaonic Vault directory, verifies the written file
     * exists and is non-empty, updates the vault index, and returns the created item metadata.
     */
    public static JSONObject importStreamToVault(
            File vaultDir,
            InputStream in,
            String originalName,
            String kind) throws Exception {
        if (vaultDir == null || in == null) throw new IllegalArgumentException("Invalid vault input");
        //noinspection ResultOfMethodCallIgnored
        vaultDir.mkdirs();

        String ext = MediaFormats.ext(originalName);
        if (ext.isEmpty()) ext = "video".equals(kind) ? "mp4" : "mp3";
        String id = "vlt_" + System.currentTimeMillis() + "_" + Math.abs(originalName.hashCode() % 10000);
        String storedFileName = id + "." + ext;
        File dst = new File(vaultDir, storedFileName);

        long totalWritten = 0;
        try (InputStream src = in; FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = src.read(buf)) > 0) {
                fos.write(buf, 0, n);
                totalWritten += n;
            }
            fos.flush();
        }

        // Rule 3 Verification: Confirm the vaulted file exists and has valid bytes on disk
        if (!dst.exists() || dst.length() == 0 || totalWritten == 0) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            throw new IllegalStateException("Vault file write verification failed");
        }

        String title = MediaFormats.stripExt(originalName);
        String badge = MediaFormats.badgeFor(originalName, kind);
        JSONObject item = new JSONObject()
                .put("id", id)
                .put("file", storedFileName)
                .put("uri", Uri.fromFile(dst).toString())
                .put("title", title)
                .put("kind", kind)
                .put("badge", badge)
                .put("size", dst.length())
                .put("added", System.currentTimeMillis() / 1000);

        JSONArray list = listItems(vaultDir);
        list.put(item);
        saveIndex(vaultDir, list);
        return item;
    }

    public static boolean deleteFromVault(File vaultDir, String id) {
        if (vaultDir == null || id == null || id.isEmpty()) return false;
        try {
            JSONArray list = listItems(vaultDir);
            JSONArray updated = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                if (id.equals(o.optString("id"))) {
                    File f = new File(vaultDir, o.optString("file"));
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    removed = true;
                } else {
                    updated.put(o);
                }
            }
            saveIndex(vaultDir, updated);
            return removed;
        } catch (Exception e) {
            return false;
        }
    }
}
