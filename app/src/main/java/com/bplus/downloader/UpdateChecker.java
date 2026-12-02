package com.bplus.downloader;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks GitHub releases for a newer version (pre-releases included, matching
 * the other B+ apps) and offers to download and install the APK.
 *
 * Only APK assets named for this app (bplus-browser-*.apk) are considered, so the
 * releases of the older B+ Downloader app (a different package) are never offered.
 * A release needs an APK and a SHA256SUMS*.txt asset (lines "sha256  file-name", as
 * sha256sum writes them). A release is offered only when its tag's version (v1.0.27-test
 * counts as 1.0.27) is greater than the installed versionName. The highest such release
 * is offered, pre-releases included.
 *
 * An update is installed only when all of these hold: the APK and its checksum
 * file come from https on github.com (or its asset hosts), the APK's SHA-256 matches
 * the release's SHA256SUMS line, and the APK has the same package name and signing
 * certificate as the installed app. Any failure deletes the download and installs nothing.
 */
public class UpdateChecker {

    private static final String REPO_API = "https://api.github.com/repos/Bplus-Software/Bplus-Downloader";
    private static final String RELEASES_API = REPO_API + "/releases?per_page=30";
    private static final String TAGS_API = REPO_API + "/tags?per_page=100";
    private static final String RELEASE_BY_TAG_API = REPO_API + "/releases/tags/";
    private static final Pattern SAFE_TAG = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final long MAX_SUMS_BYTES = 64 * 1024;
    /** File-name prefix of this app's APKs. The old B+ Downloader APKs use another prefix. */
    private static final String OWN_APK_PREFIX = "bplus-browser-";
    private static Handler ui() { return new Handler(Looper.getMainLooper()); }

    public static void checkInBackground(Context ctx) {
        new Thread(() -> {
            try {
                Release r = latest(installedVersion(ctx));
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
                Release r = latest(installedVersion(ctx));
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
        String version;
        boolean prerelease;
        String created = "";
        String apkName;
        String apkUrl;
        String sumsUrl;
    }

    /**
     * The best release to offer: the highest version that has an APK and a checksum file on
     * trusted hosts. The releases list is read first; the tags list then adds any newer tag the
     * list left out (a pre-release the list has been seen to omit is still served by its tag).
     * Pre-releases count, because the -test builds are pre-releases; drafts are skipped.
     */
    private static Release latest(String installedVersionName) throws Exception {
        List<JSONObject> found = new ArrayList<>();
        Set<String> tagsSeen = new HashSet<>();
        JSONArray list = new JSONArray(getText(RELEASES_API));
        for (int i = 0; i < list.length(); i++) {
            JSONObject rel = list.optJSONObject(i);
            if (rel == null) continue;
            found.add(rel);
            tagsSeen.add(rel.optString("tag_name", ""));
        }
        try {
            JSONArray tags = new JSONArray(getText(TAGS_API));
            for (int i = 0; i < tags.length(); i++) {
                JSONObject t = tags.optJSONObject(i);
                String name = t == null ? "" : t.optString("name", "");
                if (tagsSeen.contains(name) || !SAFE_TAG.matcher(name).matches()) continue;
                if (!isNewerRelease(name, installedVersionName)) continue;
                tagsSeen.add(name);
                JSONObject rel = releaseByTag(name);
                if (rel != null) found.add(rel);
            }
        } catch (Exception ignored) {
            // the releases list alone is still usable
        }
        Release best = null;
        for (JSONObject rel : found) {
            Release r = toRelease(rel);
            if (r != null && (best == null || preferred(r, best))) best = r;
        }
        return best;
    }

    /** The release for one tag, or null when GitHub has none for it. */
    private static JSONObject releaseByTag(String tag) {
        try {
            return new JSONObject(getText(RELEASE_BY_TAG_API + tag));
        } catch (Exception e) {
            return null;
        }
    }

    private static String installedVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return null;
        }
    }

    /** A GitHub API answer as text. Only the fixed api.github.com addresses are asked. */
    private static String getText(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "bplus-downloader");
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    /** The offerable form of one release JSON, or null when it is a draft or lacks a safe APK or checksum. */
    private static Release toRelease(JSONObject rel) {
        if (rel.optBoolean("draft")) return null;
        String tag = rel.optString("tag_name", "");
        String version = releaseVersion(tag);
        if (version == null) return null;
        JSONArray assets = rel.optJSONArray("assets");
        if (assets == null) return null;
        String apkName = null, apkUrl = null, sumsUrl = null;
        for (int a = 0; a < assets.length(); a++) {
            JSONObject asset = assets.optJSONObject(a);
            if (asset == null) continue;
            String name = asset.optString("name", "");
            String url = asset.optString("browser_download_url", "");
            if (isOwnApk(name) && apkName == null) {
                apkName = name;
                apkUrl = url;
            } else if (isSumsName(name)) {
                sumsUrl = url;
            }
        }
        if (apkName == null || sumsUrl == null) return null;
        if (!isTrustedUrl(apkUrl) || !isTrustedUrl(sumsUrl)) return null;
        Release out = new Release();
        out.tag = tag;
        out.version = version;
        out.prerelease = rel.optBoolean("prerelease");
        out.created = rel.optString("published_at", rel.optString("created_at", ""));
        out.apkName = apkName;
        out.apkUrl = apkUrl;
        out.sumsUrl = sumsUrl;
        return out;
    }

    /**
     * True when a should be offered over b: the higher version; for equal versions the final
     * release over a pre-release, then the one published later.
     */
    private static boolean preferred(Release a, Release b) {
        int c = compareVersions(a.version, b.version);
        if (c != 0) return c > 0;
        if (a.prerelease != b.prerelease) return !a.prerelease;
        return a.created.compareTo(b.created) > 0;
    }

    private static boolean isNewer(Context ctx, String tag) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return isNewerRelease(tag, pi.versionName);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Pure: the numeric version of a release tag or versionName, with a leading "v" and any
     * suffix dropped: "v1.0.26-test" gives "1.0.26". Null when there is no plain version.
     */
    static String releaseVersion(String tag) {
        if (tag == null) return null;
        String v = tag.trim().replaceFirst("^[vV]", "").replaceFirst("[-+].*$", "");
        return v.matches("[0-9]+(\\.[0-9]+)*") ? v : null;
    }

    /**
     * Pure: true only when the release's version is greater than the installed versionName.
     * A -test pre-release of the installed version is not newer than it.
     */
    static boolean isNewerRelease(String tag, String installedVersionName) {
        String release = releaseVersion(tag);
        String installed = releaseVersion(installedVersionName);
        if (release == null || installed == null) return false;
        return compareVersions(release, installed) > 0;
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

    // ---------------------------------------------------------------- pure checks

    /** Pure: true for an APK file name that belongs to this app (case-insensitive). */
    static boolean isOwnApk(String fileName) {
        if (fileName == null) return false;
        String n = fileName.toLowerCase(Locale.US);
        return n.startsWith(OWN_APK_PREFIX) && n.endsWith(".apk");
    }

    /** Pure: true for the checksum file a release must carry: SHA256SUMS*.txt (e.g. SHA256SUMS.txt). */
    static boolean isSumsName(String fileName) {
        return fileName != null && fileName.startsWith("SHA256SUMS") && fileName.endsWith(".txt");
    }

    /** Pure: https on github.com or one of GitHub's download hosts only. */
    static boolean isTrustedUrl(String url) {
        if (url == null) return false;
        try {
            URL u = new URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(Locale.US);
            return h.equals("github.com") || h.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    /** Pure: the SHA-256 (lower case hex) for fileName from "hash  name" lines, or null. */
    static String findSha256(String sums, String fileName) {
        if (sums == null || fileName == null) return null;
        for (String line : sums.split("\\r?\\n")) {
            String[] p = line.trim().split("\\s+");
            if (p.length != 2) continue;
            String name = p[1].startsWith("*") ? p[1].substring(1) : p[1];
            if (name.equals(fileName) && p[0].matches("[0-9a-fA-F]{64}")) {
                return p[0].toLowerCase(Locale.US);
            }
        }
        return null;
    }

    /** Pure: both sides non-empty and holding the same certificate digests. */
    static boolean sameSigners(String[] installed, String[] downloaded) {
        if (installed == null || downloaded == null || installed.length == 0 || downloaded.length == 0) return false;
        List<String> a = Arrays.asList(installed), b = Arrays.asList(downloaded);
        return a.containsAll(b) && b.containsAll(a);
    }

    // ---------------------------------------------------------------- install flow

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
            File tmp = new File(ctx.getCacheDir(), "update.apk.tmp");
            try {
                String want = findSha256(fetchSums(r.sumsUrl), r.apkName);
                if (want == null) throw new SecurityException("no checksum for the release file");
                String got = downloadApk(r.apkUrl, tmp);
                if (!want.equals(got)) throw new SecurityException("checksum mismatch");
                if (!sameSigner(ctx, tmp)) throw new SecurityException("signature mismatch");
                File out = new File(ctx.getCacheDir(), "update.apk");
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                if (!tmp.renameTo(out)) throw new Exception("cannot stage update");
                Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", out);
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                ui().post(() -> ctx.startActivity(install));
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                ui().post(() -> Toast.makeText(ctx, R.string.update_error, Toast.LENGTH_SHORT).show());
            }
        }, "update-dl").start();
    }

    private static HttpURLConnection open(String url) throws Exception {
        if (!isTrustedUrl(url)) throw new SecurityException("untrusted address");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "bplus-downloader");
        return c;
    }

    private static String fetchSums(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            if (!isTrustedUrl(c.getURL().toString())) throw new SecurityException("untrusted redirect");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                bo.write(buf, 0, n);
                if (bo.size() > MAX_SUMS_BYTES) throw new Exception("checksum file too large");
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /** Streams the APK to out and returns its SHA-256 as lower case hex. */
    private static String downloadApk(String url, File out) throws Exception {
        HttpURLConnection c = open(url);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = c.getInputStream(); FileOutputStream fos = new FileOutputStream(out)) {
            if (!isTrustedUrl(c.getURL().toString())) throw new SecurityException("untrusted redirect");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) {
                fos.write(buf, 0, n);
                md.update(buf, 0, n);
            }
        } finally {
            c.disconnect();
        }
        return hex(md.digest());
    }

    private static boolean sameSigner(Context ctx, File apk) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        String me = ctx.getPackageName();
        PackageInfo newPi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (newPi == null || !me.equals(newPi.packageName)) return false;
        PackageInfo oldPi = pm.getPackageInfo(me, PackageManager.GET_SIGNATURES);
        return sameSigners(certHashes(oldPi.signatures), certHashes(newPi.signatures));
    }

    private static String[] certHashes(Signature[] sigs) throws Exception {
        if (sigs == null) return new String[0];
        String[] out = new String[sigs.length];
        for (int i = 0; i < sigs.length; i++) {
            out[i] = hex(MessageDigest.getInstance("SHA-256").digest(sigs[i].toByteArray()));
        }
        return out;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
        return sb.toString();
    }
}
