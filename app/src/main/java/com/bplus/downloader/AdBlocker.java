package com.bplus.downloader;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Hosts-file based ad/tracker blocker. Loads assets/hosts.txt on a background thread. */
public class AdBlocker {
    private static final Set<String> BLOCKED = new HashSet<>();
    private static final Set<String> MALWARE = new HashSet<>();
    private static final AtomicBoolean loaded = new AtomicBoolean(false);

    /** First call loads; later calls are ignored. Use reload() after the files change. */
    public static synchronized void load(Context ctx) {
        if (loaded.get()) return;
        loaded.set(true);
        reload(ctx);
    }

    /** Re-reads the hosts lists: the updated copy on the device when there is one, else the bundled snapshot. */
    public static void reload(Context ctx) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                HashSet<String> tmp = new HashSet<>(65536);
                File fresh = new File(new File(app.getFilesDir(), "rules"), "hosts.txt");
                boolean ok = false;
                if (fresh.exists()) {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(
                            new FileInputStream(fresh), StandardCharsets.UTF_8))) {
                        parseHosts(r, tmp);
                        ok = tmp.size() > 1000; // a damaged copy falls back to the bundled one
                    } catch (Exception ignored) {
                    }
                }
                if (!ok) {
                    tmp.clear();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(
                            app.getAssets().open("hosts.txt")))) {
                        parseHosts(r, tmp);
                    }
                }
                HashSet<String> mal = new HashSet<>();
                File mf = new File(new File(app.getFilesDir(), "rules"), "malware-hosts.txt");
                if (mf.exists()) {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(
                            new FileInputStream(mf), StandardCharsets.UTF_8))) {
                        parseHosts(r, mal);
                    } catch (Exception ignored) {
                    }
                }
                synchronized (BLOCKED) {
                    BLOCKED.clear();
                    BLOCKED.addAll(tmp);
                    MALWARE.clear();
                    MALWARE.addAll(mal);
                }
            } catch (Exception ignored) {
            } finally {
                RulesStore.hostsReady = true;
            }
        }, "adblock-load").start();
    }

    /** Pure: reads hosts-file lines ("0.0.0.0 host") into out. */
    static void parseHosts(BufferedReader r, Set<String> out) throws java.io.IOException {
        String line;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\\s+");
            if (parts.length < 2) continue;
            if (!"0.0.0.0".equals(parts[0]) && !"127.0.0.1".equals(parts[0])) continue;
            String host = parts[1].toLowerCase(Locale.US);
            if (host.equals("localhost") || host.contains(" ")) continue;
            out.add(host);
        }
    }

    public static boolean isBlocked(String url) {
        if (!Prefs.adBlock()) return false;
        if (url == null) return false;
        try {
            String host = Uri.parse(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.US);
            if (Prefs.adblockDisabledFor(host)) return false;
            return matchesBlocked(host) || (Prefs.shieldMalware() && matchesMalware(host));
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Pure matcher, JVM-testable: the host or any parent domain is listed. */
    static boolean matchesBlocked(String host) {
        synchronized (BLOCKED) {
            String h = host;
            while (h != null && !h.isEmpty()) {
                if (BLOCKED.contains(h)) return true;
                int dot = h.indexOf('.');
                if (dot < 0) break;
                h = h.substring(dot + 1);
            }
        }
        return false;
    }

    static boolean matchesMalware(String host) {
        synchronized (BLOCKED) {
            String h = host;
            while (h != null && !h.isEmpty()) {
                if (MALWARE.contains(h)) return true;
                int dot = h.indexOf('.');
                if (dot < 0) break;
                h = h.substring(dot + 1);
            }
        }
        return false;
    }

    static void seedMalwareForTest(String... hosts) {
        synchronized (BLOCKED) {
            MALWARE.addAll(java.util.Arrays.asList(hosts));
        }
    }

    /** Test hook: seed the blocklist without the asset file. */
    static void seedForTest(String... hosts) {
        synchronized (BLOCKED) {
            BLOCKED.addAll(java.util.Arrays.asList(hosts));
        }
    }

    /** A neutral stand-in of the right kind for a blocked request (empty script, empty style, 1x1 image). */
    public static WebResourceResponse standIn(int type) {
        if (type == FilterEngine.T_SCRIPT)
            return new WebResourceResponse("application/javascript", "utf-8", new ByteArrayInputStream(new byte[0]));
        if (type == FilterEngine.T_STYLE)
            return new WebResourceResponse("text/css", "utf-8", new ByteArrayInputStream(new byte[0]));
        if (type == FilterEngine.T_IMAGE)
            return new WebResourceResponse("image/gif", null, new ByteArrayInputStream(new byte[]{
                    0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0, (byte) 0x80, 0, 0, 0, 0, 0, (byte) 0xff,
                    (byte) 0xff, (byte) 0xff, 0x21, (byte) 0xf9, 4, 1, 0, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1,
                    0, 0, 2, 2, 0x44, 1, 0, 0x3b}));
        return emptyResponse();
    }

    /** An empty response that instantly satisfies a blocked request. */
    public static WebResourceResponse emptyResponse() {
        return new WebResourceResponse("text/plain", "utf-8",
                new ByteArrayInputStream(new byte[0]));
    }
}
