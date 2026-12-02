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
        return formatBytes(Math.max(0, bytesPerSec)) + "/s"; // an unknown speed reads as 0 B/s, never "?/s"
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
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("mediastore insert failed");
            OutputStream os = ctx.getContentResolver().openOutputStream(uri, "w");
            if (os == null) throw new Exception("mediastore open failed");
            return new Output(uri, os, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), FOLDER);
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

    public static final String FOLDER = "B+ Downloader";
    public static final String OLD_FOLDER = "B+";
    /** Location of the file the current thread saved last (content uri or path). */
    public static final ThreadLocal<String> lastSaved = new ThreadLocal<>();

    public static void finishPublicDownload(Context ctx, Output out) throws Exception {
        out.stream.flush();
        out.stream.close();
        lastSaved.set(out.uri != null ? out.uri.toString() : out.legacyPath);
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

    // ------------------------------------------------------------ saved files

    public static final int T_VIDEO = 0, T_AUDIO = 1, T_APP = 2, T_PDF = 3, T_OTHER = 4;

    public static int typeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        int dot = n.lastIndexOf('.');
        String e = dot >= 0 ? n.substring(dot + 1) : "";
        switch (e) {
            case "mp4": case "webm": case "mkv": case "mov": case "m4v": case "3gp": case "ts": case "avi":
                return T_VIDEO;
            case "mp3": case "m4a": case "aac": case "ogg": case "wav": case "flac": case "opus":
                return T_AUDIO;
            case "apk": case "xapk": case "apks":
                return T_APP;
            case "pdf":
                return T_PDF;
            default:
                return T_OTHER;
        }
    }

    public static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        int dot = n.lastIndexOf('.');
        String e = dot >= 0 ? n.substring(dot + 1) : "";
        if (e.equals("apk")) return "application/vnd.android.package-archive";
        if (e.equals("ts")) return "video/mp2t";
        String m = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m != null ? m : "*/*";
    }

    /** Where the saved file is: a content uri string or a path; null when it cannot be found. */
    public static String locate(Context ctx, DownloadStore.Item it) {
        if (it.file != null && exists(ctx, it.file)) return it.file;
        // downloads made before the location was stored: look up by name in our folders
        if (Build.VERSION.SDK_INT >= 29) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                    new String[]{it.name, Environment.DIRECTORY_DOWNLOADS + "/B+%"},
                    MediaStore.Downloads.DATE_ADDED + " DESC")) {
                if (c != null && c.moveToFirst()) {
                    return android.content.ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)).toString();
                }
            } catch (Exception ignored) {
            }
            return null;
        }
        File base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        for (String folder : new String[]{FOLDER, OLD_FOLDER}) {
            File f = new File(new File(base, folder), it.name);
            if (f.exists()) return f.getAbsolutePath();
        }
        return null;
    }

    private static boolean exists(Context ctx, String loc) {
        if (loc.startsWith("content:")) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    Uri.parse(loc), new String[]{MediaStore.MediaColumns._ID}, null, null, null)) {
                return c != null && c.moveToFirst();
            } catch (Exception e) {
                return false;
            }
        }
        return new File(loc).exists();
    }

    private static Uri viewUri(Context ctx, String loc) {
        if (loc.startsWith("content:")) return Uri.parse(loc);
        return androidx.core.content.FileProvider.getUriForFile(ctx,
                ctx.getPackageName() + ".fileprovider", new File(loc));
    }

    /** 0 ok, 1 file missing, 2 no app to open it. Never throws: a missing app is an answer, not a crash. */
    public static int openFile(Context ctx, DownloadStore.Item it) {
        String loc = locate(ctx, it);
        if (loc == null) return 1;
        try {
            Uri uri = viewUri(ctx, loc);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.setDataAndType(uri, mimeOf(it.name));
            // clip data makes the read grant reach the app the chooser hands the file to
            i.setClipData(android.content.ClipData.newRawUri("", uri));
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return 0;
        } catch (Throwable t) {
            return 2;
        }
    }

    public static boolean deleteFile(Context ctx, DownloadStore.Item it) {
        String loc = locate(ctx, it);
        if (loc == null) return false;
        try {
            if (loc.startsWith("content:")) return ctx.getContentResolver().delete(Uri.parse(loc), null, null) > 0;
            return new File(loc).delete();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Opens the B+ Downloader folder in the system files app. Falls back to the system downloads
     * list. Returns 0 when something opened, 2 when nothing could be opened. Never throws.
     */
    public static int openFolder(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("content://com.android.externalstorage.documents/document/primary%3A"
                    + Uri.encode("Download/" + FOLDER)), "vnd.android.document/directory");
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return 0;
        } catch (Throwable first) {
            try {
                android.content.Intent i = new android.content.Intent(
                        android.app.DownloadManager.ACTION_VIEW_DOWNLOADS);
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return 0;
            } catch (Throwable second) {
                return 2;
            }
        }
    }
}
