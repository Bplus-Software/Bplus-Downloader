package com.bplus.downloader;

import android.content.ContentValues;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
// Uri kept for MediaStore paths; filename decoding uses URLDecoder (JVM-testable)
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.OutputStream;
import java.net.URL;
import java.util.Locale;

public class Util {

    public static String formatBytes(long b) {
        if (b < 0) return "?";
        if (b < 1024) return b + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = b;
        int i = -1;
        do { v /= 1024; i++; } while (v >= 1024 && i < u.length - 1);
        return String.format(Locale.US, "%.1f %s", v, u[i]);
    }

    public static String formatSpeed(long bytesPerSec) {
        return formatBytes(bytesPerSec) + "/s";
    }

    public static boolean isUnmetered(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        if (Build.VERSION.SDK_INT >= 23) {
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }
        return !cm.isActiveNetworkMetered();
    }

    public static String guessFilename(String urlString, String contentDisposition) {
        String name = null;
        if (contentDisposition != null) {
            int i = contentDisposition.indexOf("filename=");
            if (i >= 0) {
                name = contentDisposition.substring(i + 9).trim();
                if (name.startsWith("\"") && name.endsWith("\"") && name.length() > 1)
                    name = name.substring(1, name.length() - 1);
                int semi = name.indexOf(';');
                if (semi > 0) name = name.substring(0, semi);
            }
        }
        if (name == null || name.isEmpty()) {
            try {
                String path = new URL(urlString).getPath();
                int slash = path.lastIndexOf('/');
                name = slash >= 0 ? path.substring(slash + 1) : path;
                int q = name.indexOf('?');
                if (q >= 0) name = name.substring(0, q);
                name = java.net.URLDecoder.decode(name, "UTF-8");
            } catch (Exception ignored) {
            }
        }
        if (name == null || name.isEmpty()) name = "video.mp4";
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (name.length() > 80) name = name.substring(name.length() - 80);
        return name;
    }

    public static String ensureExt(String name, String ext) {
        String lower = name.toLowerCase(Locale.US);
        if (!lower.endsWith(ext)) return name + ext;
        return name;
    }

    /** Opens an output stream to a new file in the public Downloads/B+ folder. */
    public static Output openPublicDownload(Context ctx, String displayName, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
            v.put(MediaStore.Downloads.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/B+");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("mediastore insert failed");
            OutputStream os = ctx.getContentResolver().openOutputStream(uri, "w");
            if (os == null) throw new Exception("mediastore open failed");
            return new Output(uri, os, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "B+");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, displayName);
            int n = 1;
            while (f.exists()) {
                int dot = displayName.lastIndexOf('.');
                String base = dot > 0 ? displayName.substring(0, dot) : displayName;
                String ext = dot > 0 ? displayName.substring(dot) : "";
                f = new File(dir, base + " (" + n + ")" + ext);
                n++;
            }
            return new Output(null, new java.io.FileOutputStream(f), f.getAbsolutePath());
        }
    }

    public static void finishPublicDownload(Context ctx, Output out) throws Exception {
        out.stream.flush();
        out.stream.close();
        if (out.uri != null && Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(out.uri, v, null, null);
        }
    }

    public static void abortPublicDownload(Context ctx, Output out) {
        try { out.stream.close(); } catch (Exception ignored) {}
        if (out.uri != null && Build.VERSION.SDK_INT >= 29) {
            try { ctx.getContentResolver().delete(out.uri, null, null); } catch (Exception ignored) {}
        } else if (out.legacyPath != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(out.legacyPath).delete();
        }
    }

    public static class Output {
        public final Uri uri;
        public final OutputStream stream;
        public final String legacyPath;
        Output(Uri u, OutputStream s, String p) { uri = u; stream = s; legacyPath = p; }
    }
}
