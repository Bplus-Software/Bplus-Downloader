package com.bplus.downloader;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks GitHub releases for a newer version (pre-releases included, matching
 * the other B+ apps) and offers to download and install the APK.
 */
public class UpdateChecker {

    private static final String RELEASES_API =
            "https://api.github.com/repos/Bplus-Software/Bplus-Downloader/releases?per_page=5";
    private static Handler ui() { return new Handler(Looper.getMainLooper()); }

    public static void checkInBackground(Context ctx) {
        new Thread(() -> {
            try {
                Release r = latest();
                if (r != null && isNewer(ctx, r.tag)) {
                    ui().post(() -> prompt(ctx, r));
                }
            } catch (Exception ignored) {
                // silent in background
            }
        }, "update-check").start();
    }

    public static void checkNow(Context ctx) {
        new Thread(() -> {
            try {
                Release r = latest();
                ui().post(() -> {
                    if (r == null || !isNewer(ctx, r.tag)) {
                        Toast.makeText(ctx, R.string.update_none, Toast.LENGTH_SHORT).show();
                    } else {
                        prompt(ctx, r);
                    }
                });
            } catch (Exception e) {
                ui().post(() -> Toast.makeText(ctx, R.string.update_error, Toast.LENGTH_SHORT).show());
            }
        }, "update-check").start();
    }

    private static class Release {
        String tag;
        String apkUrl;
    }

    private static Release latest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(RELEASES_API).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "bplus-downloader");
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        } finally {
            c.disconnect();
        }
        JSONArray arr = new JSONArray(sb.toString());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject rel = arr.getJSONObject(i);
            if (rel.optBoolean("draft")) continue;
            JSONArray assets = rel.optJSONArray("assets");
            if (assets == null) continue;
            for (int a = 0; a < assets.length(); a++) {
                JSONObject asset = assets.getJSONObject(a);
                String name = asset.optString("name", "");
                if (name.endsWith(".apk")) {
                    Release out = new Release();
                    out.tag = rel.optString("tag_name", "");
                    out.apkUrl = asset.getString("browser_download_url");
                    return out;
                }
            }
        }
        return null;
    }

    private static boolean isNewer(Context ctx, String tag) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return compareVersions(tag.replaceFirst("^[vV]", ""), pi.versionName) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int va = i < pa.length ? parseInt(pa[i]) : 0;
            int vb = i < pb.length ? parseInt(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9].*$", "")); } catch (Exception e) { return 0; }
    }

    private static void prompt(Context ctx, Release r) {
        new AlertDialog.Builder(ctx)
                .setTitle(ctx.getString(R.string.update_available, r.tag))
                .setPositiveButton(R.string.download, (d, w) -> downloadAndInstall(ctx, r))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private static void downloadAndInstall(Context ctx, Release r) {
        ui().post(() -> Toast.makeText(ctx, R.string.update_downloading, Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            try {
                File out = new File(ctx.getCacheDir(), "update.apk");
                HttpURLConnection c = (HttpURLConnection) new URL(r.apkUrl).openConnection();
                c.setRequestProperty("User-Agent", "bplus-downloader");
                try (InputStream in = c.getInputStream(); FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) >= 0) fos.write(buf, 0, n);
                } finally {
                    c.disconnect();
                }
                Uri uri = FileProvider.getUriForFile(ctx, "com.bplus.downloader.fileprovider", out);
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                ui().post(() -> ctx.startActivity(install));
            } catch (Exception e) {
                ui().post(() -> Toast.makeText(ctx, R.string.update_error, Toast.LENGTH_SHORT).show());
            }
        }, "update-dl").start();
    }
}
