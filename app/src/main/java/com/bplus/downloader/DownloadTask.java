package com.bplus.downloader;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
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

    public void run() {
        try {
            item.state = DownloadStore.ST_RUNNING;
            store.update(item);
            DownloadService.notifyChanged(ctx);
            if (DownloadStore.KIND_HLS.equals(item.kind)) runHls();
            else runDirect();
        } catch (PausedException e) {
            if (!DownloadStore.ST_WAITING_WIFI.equals(item.state))
                item.state = DownloadStore.ST_PAUSED;
            store.update(item);
        } catch (ProtectedException e) {
            item.state = DownloadStore.ST_ERROR;
            item.error = "protected";
            store.update(item);
        } catch (Exception e) {
            if (!paused) {
                item.state = DownloadStore.ST_ERROR;
                item.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                store.update(item);
            }
        } finally {
            DownloadService.notifyChanged(ctx);
        }
    }

    private static class PausedException extends Exception {}
    private static class ProtectedException extends Exception {}

    private void checkPaused() throws PausedException {
        if (paused) throw new PausedException();
    }

    /** Waits while Wi-Fi-only is set and the network is metered. */
    private void checkNetwork() throws PausedException {
        while (Prefs.wifiOnly() && !Util.isUnmetered(ctx)) {
            item.state = DownloadStore.ST_WAITING_WIFI;
            store.update(item);
            DownloadService.notifyChanged(ctx);
            try { Thread.sleep(4000); } catch (InterruptedException ignored) {}
            checkPaused();
        }
        if (DownloadStore.ST_WAITING_WIFI.equals(item.state)) {
            item.state = DownloadStore.ST_RUNNING;
            store.update(item);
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
        HttpURLConnection c = open(urlString);
        c.setRequestMethod("HEAD");
        int code = c.getResponseCode();
        if (code >= 400) { c.disconnect(); throw new Exception("HTTP " + code); }
        p.length = c.getContentLengthLong();
        p.ranges = "bytes".equalsIgnoreCase(c.getHeaderField("Accept-Ranges"));
        p.disposition = c.getHeaderField("Content-Disposition");
        c.disconnect();
        if (p.length < 0) {
            // some servers answer HEAD badly; try a 1-byte range GET
            c = open(urlString);
            c.setRequestProperty("Range", "bytes=0-0");
            code = c.getResponseCode();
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
        store.update(item);
        DownloadService.notifyChanged(ctx);

        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();

        if (multi) {
            int parts = (int) Math.min(Prefs.parts(), Math.max(1, probe.length / (256 * 1024)));
            downloadParts(dir, probe.length, parts);
            mergeParts(dir, parts, probe.length);
        } else {
            downloadSingle(dir);
        }

        cleanup(dir);
        item.downloaded = probe.length > 0 ? probe.length : item.downloaded;
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        store.update(item);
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
                    c = open(item.url);
                    c.setRequestProperty("Range", "bytes=" + (start + offset) + "-" + end);
                    int code = c.getResponseCode();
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

    private void downloadSingle(File dir) throws Exception {
        File partFile = new File(dir, "single.part");
        // single-stream downloads are not resumable unless the server honoured
        // ranges in the probe; restart from scratch on resume, honestly marked.
        int attempt = 0;
        while (true) {
            checkPaused();
            checkNetwork();
            HttpURLConnection c = null;
            try {
                c = open(item.url);
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                long len = c.getContentLengthLong();
                if (len > 0 && item.total < 0) { item.total = len; store.update(item); }
                try (InputStream in = c.getInputStream();
                     FileOutputStream out = new FileOutputStream(partFile, item.resumable && partFile.exists())) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkPaused();
                        out.write(buf, 0, n);
                        addProgress(n);
                        throttle(n);
                    }
                }
                break;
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
        try (FileInputStream in = new FileInputStream(partFile)) {
            copyToPublic(in, item.name, null);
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
        M3U8.Playlist pl = M3U8.fetch(item.url);
        if (pl.isMaster) {
            // pick the first (highest) variant; the quality sheet normally
            // resolves variants before enqueueing
            if (pl.variants.isEmpty()) throw new Exception("empty master playlist");
            pl = M3U8.fetch(pl.variants.get(0).url);
        }
        if (pl.encrypted) throw new ProtectedException();
        if (pl.live) throw new Exception("live stream");
        if (pl.segments.isEmpty()) throw new Exception("no segments");

        if (item.name == null || item.name.isEmpty())
            item.name = Util.ensureExt(Util.guessFilename(item.url, null), ".ts");
        item.resumable = true;
        item.total = -1; // HLS size is not knowable up front; UI shows unknown
        store.update(item);
        DownloadService.notifyChanged(ctx);

        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File outFile = new File(dir, "video.ts");
        File idxFile = new File(dir, "seg.idx");
        long idx = readOffset(idxFile, outFile);

        for (long i = idx; i < pl.segments.size(); i++) {
            checkPaused();
            checkNetwork();
            downloadSegment(pl.segments.get((int) i), outFile);
            writeOffset(idxFile, i + 1);
        }

        try (FileInputStream in = new FileInputStream(outFile)) {
            copyToPublic(in, item.name, "video/mp2t");
        }
        cleanup(dir);
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        store.update(item);
        DownloadService.notifyChanged(ctx);
        DownloadService.notifyDone(ctx, item);
    }

    private void downloadSegment(String segUrl, File outFile) throws Exception {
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
                     FileOutputStream out = new FileOutputStream(outFile, true)) {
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

    // ------------------------------------------------------------------ misc

    private HttpURLConnection open(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", USER_AGENT);
        return c;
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
            store.update(item);
            DownloadService.notifyChanged(ctx);
        }
    }

    private static long readOffset(File offFile, File dataFile) {
        try {
            if (offFile.exists()) {
                byte[] b = new byte[(int) offFile.length()];
                try (FileInputStream in = new FileInputStream(offFile)) {
                    int r = in.read(b);
                    if (r > 0) {
                        long off = Long.parseLong(new String(b, 0, r).trim());
                        return Math.min(off, dataFile.exists() ? dataFile.length() : off);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return dataFile.exists() ? dataFile.length() : 0;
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
