package com.bplus.downloader;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal HLS playlist handling. Only unencrypted, VOD-style playlists are
 * supported: a #EXT-X-KEY with a method other than NONE, or a live playlist
 * without #EXT-X-ENDLIST, is reported as unsupported so the caller can say so
 * honestly instead of saving something broken.
 */
public class M3U8 {

    public static class Variant {
        public String url;
        public String label; // e.g. "1080p" or "720x404"
        public long bandwidth;
    }

    public static class Playlist {
        public boolean isMaster;
        public List<Variant> variants = new ArrayList<>();
        public List<String> segments = new ArrayList<>(); // absolute URLs
        public boolean encrypted;
        public boolean live;
    }

    public static Playlist fetch(String urlString) throws Exception {
        return fetch(urlString, null);
    }

    public static Playlist fetch(String urlString, String referer) throws Exception {
        HttpURLConnection c = open(urlString);
        DownloadTask.applySessionHeaders(c, referer, urlString);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        } finally {
            c.disconnect();
        }
        return parse(sb.toString(), urlString);
    }

    static HttpURLConnection open(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", DownloadTask.USER_AGENT);
        return c;
    }

    public static Playlist parse(String text, String baseUrl) {
        Playlist p = new Playlist();
        String[] lines = text.split("\n");
        boolean sawEndlist = false;
        Variant pending = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pending = new Variant();
                int bw = line.indexOf("BANDWIDTH=");
                if (bw >= 0) {
                    int end = line.indexOf(',', bw);
                    if (end < 0) end = line.length();
                    try { pending.bandwidth = Long.parseLong(line.substring(bw + 10, end)); } catch (Exception ignored) {}
                }
                int res = line.indexOf("RESOLUTION=");
                if (res >= 0) {
                    int end = line.indexOf(',', res);
                    if (end < 0) end = line.length();
                    pending.label = line.substring(res + 11, end);
                }
            } else if (line.startsWith("#EXT-X-KEY")) {
                if (!line.contains("METHOD=NONE")) p.encrypted = true;
            } else if (line.startsWith("#EXT-X-ENDLIST")) {
                sawEndlist = true;
            } else if (line.startsWith("#")) {
                // other tag, ignore
            } else {
                String abs = resolve(baseUrl, line);
                if (pending != null) {
                    pending.url = abs;
                    if (pending.label == null || pending.label.isEmpty())
                        pending.label = pending.bandwidth > 0 ? (pending.bandwidth / 1000) + " kbps" : abs;
                    p.variants.add(pending);
                    p.isMaster = true;
                    pending = null;
                } else {
                    p.segments.add(abs);
                }
            }
        }
        if (!p.isMaster && !sawEndlist && !p.segments.isEmpty()) p.live = true;
        return p;
    }

    static String resolve(String base, String rel) {
        try {
            return new URI(base).resolve(rel).toString();
        } catch (Exception e) {
            return rel;
        }
    }

    /** A friendly quality label like "1080p" from "1920x1080". */
    public static String shortLabel(String res) {
        int x = res.indexOf('x');
        if (x > 0 && x < res.length() - 1) return res.substring(x + 1) + "p";
        return res;
    }
}
