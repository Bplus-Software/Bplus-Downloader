package com.bplus.downloader;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Hosts-file based ad/tracker blocker. Loads assets/hosts.txt on a background thread. */
public class AdBlocker {
    private static final Set<String> BLOCKED = new HashSet<>();
    private static final AtomicBoolean loaded = new AtomicBoolean(false);

    public static synchronized void load(Context ctx) {
        if (loaded.get()) return;
        loaded.set(true);
        new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open("hosts.txt")))) {
                HashSet<String> tmp = new HashSet<>(65536);
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    String[] parts = line.split("\\s+");
                    if (parts.length < 2) continue;
                    if (!"0.0.0.0".equals(parts[0]) && !"127.0.0.1".equals(parts[0])) continue;
                    String host = parts[1].toLowerCase(Locale.US);
                    if (host.equals("localhost") || host.contains(" ")) continue;
                    tmp.add(host);
                }
                synchronized (BLOCKED) {
                    BLOCKED.clear();
                    BLOCKED.addAll(tmp);
                }
            } catch (Exception ignored) {
            }
        }, "adblock-load").start();
    }

    public static boolean isBlocked(String url) {
        if (!Prefs.adBlock()) return false;
        if (url == null) return false;
        try {
            String host = Uri.parse(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.US);
            if (Prefs.adblockDisabledFor(host)) return false;
            return matchesBlocked(host);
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

    /** Test hook: seed the blocklist without the asset file. */
    static void seedForTest(String... hosts) {
        synchronized (BLOCKED) {
            BLOCKED.addAll(java.util.Arrays.asList(hosts));
        }
    }

    /** An empty response that instantly satisfies a blocked request. */
    public static WebResourceResponse emptyResponse() {
        return new WebResourceResponse("text/plain", "utf-8",
                new ByteArrayInputStream(new byte[0]));
    }
}
