package com.bplus.downloader;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * One download: a direct file (multi-part when the server supports ranges,
 * single stream otherwise, honestly marked not resumable) or an unencrypted
 * HLS VOD stream (segment by segment, resumable per segment).
 */
public class DownloadTask {

    public static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";

    private static final int MAX_RETRIES = 5;

    private final Context ctx;
    private final DownloadStore store;
    private final DownloadStore.Item item;
    private volatile boolean paused = false;
    private volatile boolean cancelled = false;
    /** Bytes already counted by earlier passes of the same download. */
    private long passBase = 0;

    /** Shared throttle: bytes-per-second budget refilled by time, 0 = unlimited. */
    private static final Object THROTTLE_LOCK = new Object();
    private static long throttleAllowance = 0;
    private static long throttleLast = 0;

    public DownloadTask(Context ctx, DownloadStore.Item item) {
        this.ctx = ctx.getApplicationContext();
        this.store = DownloadStore.get(ctx);
        this.item = item;
    }

    public String id() { return item.id; }
    public void pause() { paused = true; }
    public boolean isPaused() { return paused; }

    public void run() {
        try {
            item.state = DownloadStore.ST_RUNNING;
            save();
            DownloadService.notifyChanged(ctx);
            if (DownloadStore.KIND_HLS.equals(item.kind)) runHls();
            else if (DownloadStore.KIND_DASH.equals(item.kind)) runDash();
            else runDirect();
        } catch (PausedException e) {
            if (!DownloadStore.ST_WAITING_WIFI.equals(item.state))
                item.state = DownloadStore.ST_PAUSED;
            save();
        } catch (ProtectedException e) {
            item.state = DownloadStore.ST_ERROR;
            item.error = "protected";
            save();
        } catch (Exception e) {
            if (!paused) {
                item.state = DownloadStore.ST_ERROR;
                item.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                save();
            }
        } finally {
            DownloadService.notifyChanged(ctx);
        }
    }

    private static class PausedException extends Exception {}
    private static class ProtectedException extends Exception {}
    private static class RangeIgnoredException extends Exception {}

    private void checkPaused() throws PausedException {
        if (paused) throw new PausedException();
    }

    /** Waits while Wi-Fi-only is set and the network is metered. */
    private void checkNetwork() throws PausedException {
        while (Prefs.wifiOnly() && !Util.isUnmetered(ctx)) {
            item.state = DownloadStore.ST_WAITING_WIFI;
            save();
            DownloadService.notifyChanged(ctx);
            try { Thread.sleep(4000); } catch (InterruptedException ignored) {}
            checkPaused();
        }
        if (DownloadStore.ST_WAITING_WIFI.equals(item.state)) {
            item.state = DownloadStore.ST_RUNNING;
            save();
            DownloadService.notifyChanged(ctx);
        }
    }

    private static void throttle(long bytes) {
        long limit = Prefs.speedLimit();
        if (limit <= 0) return;
        long waitMs;
        synchronized (THROTTLE_LOCK) {
            long now = System.nanoTime();
            if (throttleLast == 0) throttleLast = now;
            long elapsedMs = (now - throttleLast) / 1_000_000;
            throttleAllowance = Math.min(limit, throttleAllowance + (limit * elapsedMs) / 1000);
            throttleLast = now;
            throttleAllowance -= bytes;
            waitMs = throttleAllowance < 0 ? (-throttleAllowance * 1000) / limit : 0;
        }
        if (waitMs > 0) {
            try { Thread.sleep(Math.min(waitMs, 1000)); } catch (InterruptedException ignored) {}
        }
    }

    // ------------------------------------------------------------------ direct

    private static class Probe {
        long length = -1;
        boolean ranges;
        String disposition;
    }

    private Probe probe(String urlString) throws Exception {
        Probe p = new Probe();
        HttpURLConnection c = openScoped(urlString, "HEAD", item.referer, null, 30000);
        int code = c.getResponseCode();
        if (code < 400) {
            p.length = c.getContentLengthLong();
            p.ranges = "bytes".equalsIgnoreCase(c.getHeaderField("Accept-Ranges"));
            p.disposition = c.getHeaderField("Content-Disposition");
        }
        // a server that refuses HEAD (405, 403...) gets the 1-byte range GET below instead
        c.disconnect();
        if (p.length < 0) {
            // some servers answer HEAD badly; try a 1-byte range GET
            c = open(urlString, Collections.singletonMap("Range", "bytes=0-0"));
            code = c.getResponseCode();
            if (code >= 400) { c.disconnect(); throw new Exception("HTTP " + code); }
            if (code == 206) {
                String cr = c.getHeaderField("Content-Range");
                if (cr != null && cr.contains("/")) {
                    try { p.length = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1)); } catch (Exception ignored) {}
                }
                p.ranges = true;
            } else if (code == 200) {
                p.length = c.getContentLengthLong();
                p.ranges = false;
            }
            if (p.disposition == null) p.disposition = c.getHeaderField("Content-Disposition");
            c.disconnect();
        }
        return p;
    }

    private void runDirect() throws Exception {
        checkNetwork();
        Probe probe = probe(item.url);
        item.total = probe.length;
        if (item.name == null || item.name.isEmpty())
            item.name = Util.guessFilename(item.url, probe.disposition);
        boolean multi = probe.ranges && probe.length > 0 && Prefs.parts() > 1;
        item.resumable = probe.ranges && probe.length > 0;
        save();
        DownloadService.notifyChanged(ctx);

        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();

        if (multi) {
            int parts = (int) Math.min(Prefs.parts(), Math.max(1, probe.length / (256 * 1024)));
            try {
                downloadParts(dir, probe.length, parts);
                mergeParts(dir, parts, probe.length);
            } catch (RangeIgnoredException e) {
                // the server said it supports ranges but sends the whole file: use one stream
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                passBase = 0;
                item.downloaded = 0;
                item.resumable = false;
                save();
                downloadSingle(dir);
            }
        } else {
            downloadSingle(dir);
        }

        cleanup(dir);
        item.downloaded = probe.length > 0 ? probe.length : item.downloaded;
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        save();
        DownloadService.notifyChanged(ctx);
        DownloadService.notifyDone(ctx, item);
    }

    private void downloadParts(File dir, long length, int parts) throws Exception {
        long chunk = length / parts;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(parts, 4));
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < parts; i++) {
                long start = i * chunk;
                long end = (i == parts - 1) ? length - 1 : (start + chunk - 1);
                File partFile = new File(dir, "part" + i);
                File offFile = new File(dir, "part" + i + ".off");
                futures.add(pool.submit(new PartWorker(start, end, partFile, offFile)));
            }
            for (Future<?> f : futures) f.get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof PausedException) throw (PausedException) c;
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(c);
        } finally {
            pool.shutdownNow();
        }
    }

    private class PartWorker implements Callable<Void> {
        final long start, end;
        final File partFile, offFile;

        PartWorker(long start, long end, File partFile, File offFile) {
            this.start = start; this.end = end; this.partFile = partFile; this.offFile = offFile;
        }

        @Override
        public Void call() throws Exception {
            long offset = readOffset(offFile, partFile);
            int attempt = 0;
            while (start + offset <= end) {
                checkPaused();
                checkNetwork();
                HttpURLConnection c = null;
                try {
                    c = open(item.url, Collections.singletonMap("Range", "bytes=" + (start + offset) + "-" + end));
                    int code = c.getResponseCode();
                    if (code == 200) throw new RangeIgnoredException();
                    if (code != 206) throw new Exception("HTTP " + code);
                    try (InputStream in = c.getInputStream();
                         RandomAccessFile out = new RandomAccessFile(partFile, "rw")) {
                        out.seek(offset);
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            checkPaused();
                            out.write(buf, 0, n);
                            offset += n;
                            addProgress(n);
                            throttle(n);
                            if (offset % (256 * 1024) < 16384) writeOffset(offFile, offset);
                        }
                        writeOffset(offFile, offset);
                    }
                } catch (PausedException e) {
                    writeOffset(offFile, offset);
                    throw e;
                } catch (RangeIgnoredException e) {
                    throw e;
                } catch (Exception e) {
                    writeOffset(offFile, offset);
                    if (paused) throw new PausedException();
                    if (++attempt > MAX_RETRIES) throw e;
                    Thread.sleep(Math.min(30000, 2000L * attempt));
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            return null;
        }
    }

    /**
     * Pure: where a single-stream download should continue from. Only a server that
     * honoured ranges in the probe gives a resumable file; anything else starts at 0.
     */
    static long resumeFrom(boolean resumable, long partLen, long total) {
        if (!resumable || partLen <= 0) return 0;
        if (total > 0 && partLen >= total) return 0; // stored copy is not trustworthy: start over
        return partLen;
    }

    private void downloadSingle(File dir) throws Exception {
        File partFile = new File(dir, "single.part");
        fetchTo(partFile, item.url, item.resumable, item.total);
        try (FileInputStream in = new FileInputStream(partFile)) {
            copyToPublic(in, item.name, null);
        }
    }

    /**
     * Downloads src into partFile, continuing a partial file when the server honoured ranges.
     * Progress is counted from passBase, so a second pass does not reset the bar.
     */
    private void fetchTo(File partFile, String src, boolean resumable, long expected) throws Exception {
        int attempt = 0;
        while (true) {
            checkPaused();
            checkNetwork();
            long have = resumeFrom(resumable, partFile.exists() ? partFile.length() : 0, expected);
            HttpURLConnection c = null;
            try {
                c = have > 0 ? open(src, Collections.singletonMap("Range", "bytes=" + have + "-")) : open(src);
                int code = c.getResponseCode();
                if (have > 0 && code == 416) {
                    // the server no longer agrees with our partial copy: start over
                    partFile.delete();
                    continue;
                }
                if (code >= 400) throw new Exception("HTTP " + code);
                boolean partial = have > 0 && code == 206;
                if (partial) {
                    String cr = c.getHeaderField("Content-Range");
                    if (cr == null || !cr.startsWith("bytes " + have + "-")) {
                        partFile.delete();
                        throw new Exception("range mismatch");
                    }
                }
                long len = c.getContentLengthLong();
                if (len > 0 && item.total < 0) { item.total = len; save(); }
                // a 200 answer to a range request means the whole file follows: truncate
                item.downloaded = passBase + (partial ? have : 0);
                try (InputStream in = c.getInputStream();
                     FileOutputStream out = new FileOutputStream(partFile, partial)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkPaused();
                        out.write(buf, 0, n);
                        addProgress(n);
                        throttle(n);
                    }
                }
                return;
            } catch (PausedException e) {
                throw e;
            } catch (Exception e) {
                if (paused) throw new PausedException();
                if (++attempt > MAX_RETRIES) throw e;
                Thread.sleep(Math.min(30000, 2000L * attempt));
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private void mergeParts(File dir, int parts, long length) throws Exception {
        Util.Output out = Util.openPublicDownload(ctx, item.name, null);
        boolean ok = false;
        try {
            byte[] buf = new byte[65536];
            long written = 0;
            for (int i = 0; i < parts; i++) {
                File partFile = new File(dir, "part" + i);
                try (FileInputStream in = new FileInputStream(partFile)) {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.stream.write(buf, 0, n);
                        written += n;
                    }
                }
            }
            if (written != length) throw new Exception("merge size mismatch " + written + " != " + length);
            ok = true;
        } finally {
            if (ok) Util.finishPublicDownload(ctx, out);
            else Util.abortPublicDownload(ctx, out);
        }
    }

    private void copyToPublic(InputStream in, String name, String mime) throws Exception {
        Util.Output out = Util.openPublicDownload(ctx, name, mime);
        boolean ok = false;
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) out.stream.write(buf, 0, n);
            ok = true;
        } finally {
            if (ok) Util.finishPublicDownload(ctx, out);
            else Util.abortPublicDownload(ctx, out);
        }
    }

    // ------------------------------------------------------------------ HLS

    private void runHls() throws Exception {
        checkNetwork();
        M3U8.Playlist pl = M3U8.fetch(item.url, item.referer);
        if (pl.isMaster) {
            // pick the first (highest) variant; the quality sheet normally
            // resolves variants before enqueueing
            if (pl.variants.isEmpty()) throw new Exception("empty master playlist");
            pl = M3U8.fetch(pl.variants.get(0).url, item.referer);
        }
        if (pl.encrypted) throw new ProtectedException();
        if (pl.live) throw new Exception("live stream");
        if (pl.segments.isEmpty()) throw new Exception("no segments");

        if (item.name == null || item.name.isEmpty())
            item.name = Util.ensureExt(Util.guessFilename(item.url, null), ".ts");
        item.resumable = true;
        item.total = -1; // HLS size is not knowable up front; UI shows unknown
        save();
        DownloadService.notifyChanged(ctx);

        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File outFile = new File(dir, "video.ts");
        File idxFile = new File(dir, "seg.idx");
        long[] st = parseHlsState(readText(idxFile));
        long have = outFile.exists() ? outFile.length() : 0;
        if (st[0] > pl.segments.size() || st[1] > have) st = new long[]{0, 0};
        // drop any bytes of a segment that was cut short before the last commit
        try (RandomAccessFile f = new RandomAccessFile(outFile, "rw")) {
            f.setLength(st[1]);
        }
        item.downloaded = st[1];
        long committed = st[1];
        for (int i = (int) st[0]; i < pl.segments.size(); i++) {
            checkPaused();
            checkNetwork();
            downloadSegment(pl.segments.get(i), outFile, committed);
            committed = outFile.length();
            writeText(idxFile, (i + 1) + "," + committed);
        }

        try (FileInputStream in = new FileInputStream(outFile)) {
            copyToPublic(in, item.name, "video/mp2t");
        }
        cleanup(dir);
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        save();
        DownloadService.notifyChanged(ctx);
        DownloadService.notifyDone(ctx, item);
    }

    /** Pure: "segmentsDone,committedBytes" from seg.idx; {0,0} when missing or malformed. */
    static long[] parseHlsState(String s) {
        try {
            String[] p = s.trim().split(",");
            if (p.length != 2) return new long[]{0, 0};
            long seg = Long.parseLong(p[0].trim());
            long bytes = Long.parseLong(p[1].trim());
            if (seg < 0 || bytes < 0) return new long[]{0, 0};
            return new long[]{seg, bytes};
        } catch (Exception e) {
            return new long[]{0, 0};
        }
    }

    /**
     * Writes one segment at the committed end of video.ts. Each attempt starts by cutting
     * the file back to the committed length, so a half-written segment never stays in the output.
     */
    private void downloadSegment(String segUrl, File outFile, long committed) throws Exception {
        int attempt = 0;
        while (true) {
            checkPaused();
            checkNetwork();
            HttpURLConnection c = null;
            try {
                c = open(segUrl);
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                try (InputStream in = c.getInputStream();
                     RandomAccessFile out = new RandomAccessFile(outFile, "rw")) {
                    out.setLength(committed);
                    out.seek(committed);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkPaused();
                        out.write(buf, 0, n);
                        addProgress(n);
                        throttle(n);
                    }
                }
                return;
            } catch (PausedException e) {
                throw e;
            } catch (Exception e) {
                if (paused) throw new PausedException();
                if (++attempt > MAX_RETRIES) throw e;
                Thread.sleep(Math.min(30000, 2000L * attempt));
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    // ------------------------------------------------------------------ DASH

    private void runDash() throws Exception {
        checkNetwork();
        String[] split = Dash.splitVariant(item.url);
        Dash.Manifest m = Dash.fetch(split[0], item.referer);
        if (m.drm) throw new ProtectedException();
        if (m.live) throw new Exception("live stream");
        Dash.Variant v = pickVariant(m, split[1]);
        if (v == null) throw new Exception("no downloadable stream");

        if (item.name == null || item.name.isEmpty())
            item.name = Util.ensureExt(Util.guessFilename(split[0], null), ".mp4");
        save();
        DownloadService.notifyChanged(ctx);

        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();

        if (v.segments.isEmpty() && v.baseUrl != null && v.initUrl == null) {
            // single-file representation: the direct path with range resume
            Probe pr = probe(v.baseUrl);
            item.total = pr.length;
            item.resumable = pr.ranges && pr.length > 0;
            save();
            File partFile = new File(dir, "single.part");
            fetchTo(partFile, v.baseUrl, item.resumable, item.total);
            try (FileInputStream in = new FileInputStream(partFile)) {
                copyToPublic(in, item.name, "video/mp4");
            }
        } else if (!v.segments.isEmpty()) {
            // init segment then media segments, concatenated as DASH is read back
            item.resumable = true;
            item.total = -1; // not knowable up front; UI shows unknown
            save();
            File outFile = new File(dir, "video.mp4");
            File idxFile = new File(dir, "seg.idx");
            List<String> pieces = new ArrayList<>();
            if (v.initUrl != null) pieces.add(v.initUrl);
            pieces.addAll(v.segments);
            long[] st = parseHlsState(readText(idxFile));
            long have = outFile.exists() ? outFile.length() : 0;
            if (st[0] > pieces.size() || st[1] > have) st = new long[]{0, 0};
            try (RandomAccessFile f = new RandomAccessFile(outFile, "rw")) {
                f.setLength(st[1]);
            }
            item.downloaded = st[1];
            long committed = st[1];
            for (int i = (int) st[0]; i < pieces.size(); i++) {
                checkPaused();
                checkNetwork();
                downloadSegment(pieces.get(i), outFile, committed);
                committed = outFile.length();
                writeText(idxFile, (i + 1) + "," + committed);
            }
            try (FileInputStream in = new FileInputStream(outFile)) {
                copyToPublic(in, item.name, "video/mp4");
            }
        } else {
            throw new Exception("no downloadable stream");
        }

        cleanup(dir);
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        save();
        DownloadService.notifyChanged(ctx);
        DownloadService.notifyDone(ctx, item);
    }

    /** Pure: the variant the quality sheet asked for, else the best downloadable one. */
    static Dash.Variant pickVariant(Dash.Manifest m, String id) {
        Dash.Variant best = null;
        for (Dash.Variant v : m.variants) {
            boolean usable = !v.segments.isEmpty() || (v.baseUrl != null && v.initUrl == null);
            if (!usable) continue;
            if (id != null && id.equals(v.id)) return v;
            if (best == null || v.bandwidth > best.bandwidth) best = v;
        }
        return best;
    }

    // ------------------------------------------------------------------ misc

    /**
     * Pure: the session headers worth sending with a media request - the origin of
     * the page that served the media as Referer and that page's cookies. Empty when
     * there are none. The Referer is the page's origin only, never the full URL.
     */
    static Map<String, String> sessionHeaderMap(String referer, String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        String origin = referer != null && referer.startsWith("http") ? originOf(referer) : null;
        if (origin != null) h.put("Referer", origin + "/");
        if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        return h;
    }

    /** Pure: scheme://host[:port] of an http(s) URL, null when it has none. */
    static String originOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            if (u.getScheme() == null || u.getHost() == null) return null;
            String o = u.getScheme().toLowerCase() + "://" + u.getHost().toLowerCase();
            return u.getPort() >= 0 ? o + ":" + u.getPort() : o;
        } catch (Exception e) {
            return null;
        }
    }

    /** Pure: lowercase host of a URL, null when it has none. */
    static String hostOf(String url) {
        try {
            String h = new java.net.URI(url).getHost();
            return h == null ? null : h.toLowerCase();
        } catch (Exception e) {
            return null;
        }
    }

    /** Pure: a response code that carries a Location worth following. */
    static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    /**
     * Adds the browsing session's headers so a CDN that served the media to the page
     * also serves it to the downloader. No login bypass: these are the user's own
     * headers for a URL the site already served them.
     */
    public static void applySessionHeaders(HttpURLConnection c, String referer, String targetUrl) {
        for (Map.Entry<String, String> e : sessionHeaderMap(referer, null).entrySet())
            c.setRequestProperty(e.getKey(), e.getValue());
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            String cookie = cm.getCookie(targetUrl);
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        } catch (Throwable ignored) {
        }
    }

    private static final int MAX_REDIRECTS = 5;

    private HttpURLConnection open(String u) throws Exception {
        return openScoped(u, "GET", item.referer, null, 30000);
    }

    private HttpURLConnection open(String u, Map<String, String> extra) throws Exception {
        return openScoped(u, "GET", item.referer, extra, 30000);
    }

    /**
     * Opens a media request and follows redirects by hand (at most MAX_REDIRECTS).
     * Default redirect following would re-send the page's Referer and Cookie to any
     * host the redirect points at. Here every hop is re-scoped instead: the page's
     * origin Referer goes only to the first host asked, and the Cookie is always
     * the one for the URL actually being asked, so a redirect can never carry one
     * site's session headers to another host. The returned connection is already
     * connected and holds the final response code; request properties must be
     * passed in, not set on it afterwards.
     */
    static HttpURLConnection openScoped(String u, String method, String referer, Map<String, String> extra, int readTimeoutMs) throws Exception {
        String current = u;
        String lastHost = hostOf(u);
        boolean refererDropped = false;
        for (int hop = 0; ; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", USER_AGENT);
            if (extra != null)
                for (Map.Entry<String, String> e : extra.entrySet())
                    c.setRequestProperty(e.getKey(), e.getValue());
            applySessionHeaders(c, refererDropped ? null : referer, current);
            int code = c.getResponseCode();
            if (!isRedirect(code)) return c;
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (loc == null || hop >= MAX_REDIRECTS) throw new Exception("HTTP " + code);
            current = new URL(new URL(current), loc).toString();
            String host = hostOf(current);
            if (host == null || !host.equals(lastHost)) refererDropped = true;
            lastHost = host;
        }
    }

    /** Saves the item unless the user deleted it while this task was still running. */
    private void save() {
        if (!cancelled) store.update(item);
    }

    /** Stops the task and keeps it from writing its row back after a delete. */
    public void cancel() {
        cancelled = true;
        paused = true;
    }

    private static String readText(File f) {
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 256)];
            int r = in.read(b);
            return r > 0 ? new String(b, 0, r, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeText(File f, String s) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private long lastProgressFlush = 0;
    private long speedWindowStart = 0;
    private long speedWindowBytes = 0;

    private synchronized void addProgress(long n) {
        item.downloaded += n;
        speedWindowBytes += n;
        long now = System.currentTimeMillis();
        if (now - speedWindowStart >= 1000) {
            item.speed = speedWindowBytes * 1000 / Math.max(1, now - speedWindowStart);
            speedWindowStart = now;
            speedWindowBytes = 0;
        }
        if (now - lastProgressFlush >= 700) {
            lastProgressFlush = now;
            save();
            DownloadService.notifyChanged(ctx);
        }
    }

    /** Bytes of a part file that are safe to keep; 0 when the data file is gone. */
    static long readOffset(File offFile, File dataFile) {
        if (!dataFile.exists()) return 0;
        long dataLen = dataFile.length();
        try {
            if (offFile.exists()) {
                byte[] b = new byte[(int) Math.min(offFile.length(), 64)];
                try (FileInputStream in = new FileInputStream(offFile)) {
                    int r = in.read(b);
                    if (r > 0) {
                        long off = Long.parseLong(new String(b, 0, r, StandardCharsets.UTF_8).trim());
                        return Math.max(0, Math.min(off, dataLen));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return dataLen;
    }

    private static void writeOffset(File offFile, long off) {
        try (FileOutputStream out = new FileOutputStream(offFile)) {
            out.write(String.valueOf(off).getBytes());
        } catch (Exception ignored) {
        }
    }

    private static void cleanup(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }
}
