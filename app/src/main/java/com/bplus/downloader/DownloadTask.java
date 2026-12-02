package com.bplus.downloader;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.webkit.CookieManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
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
    private volatile boolean cancelled = false;
    /** Bytes already counted by earlier passes of the same download (YouTube merges two). */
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

    public void run() {
        try {
            item.state = DownloadStore.ST_RUNNING;
            save();
            DownloadService.notifyChanged(ctx);
            if (DownloadStore.KIND_HLS.equals(item.kind)) runHls();
            else if (DownloadStore.KIND_YT.equals(item.kind)) runYt();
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
        } catch (Throwable t) {
            // missing classes or other engine errors must fail this one download, not the app
            android.util.Log.e("BplusDownloadTask", "download failed", t);
            if (!paused) {
                try {
                    item.state = DownloadStore.ST_ERROR;
                    item.error = t.getClass().getSimpleName();
                    save();
                } catch (Throwable ignored) {
                }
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
        save();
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
                    c = open(item.url);
                    c.setRequestProperty("Range", "bytes=" + (start + offset) + "-" + end);
                    int code = c.getResponseCode();
                    if (code != 206) throw new Exception("HTTP " + code);
                    try (InputStream in = c.getInputStream();
                         RandomAccessFile out = new RandomAccessFile(partFile, "rw")) {
                        out.seek(offset);
                        byte[] buf = new byte[READ_BUFFER];
                        int n;
                        long savedAt = offset;
                        while ((n = in.read(buf)) >= 0) {
                            checkPaused();
                            out.write(buf, 0, n);
                            offset += n;
                            addProgress(n);
                            throttle(n);
                            if (offset - savedAt >= OFFSET_SAVE_EVERY) {
                                writeOffset(offFile, offset);
                                savedAt = offset;
                            }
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
                c = open(src);
                if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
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
                    byte[] buf = new byte[READ_BUFFER];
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

    // ------------------------------------------------------------------ YouTube

    /** Bytes per ranged request when a YouTube stream is fetched on several connections. */
    private static final long CHUNK = 4L << 20;
    private static final int CHUNK_THREADS = 6;
    /** Network read size. Bigger reads mean fewer calls and fewer progress updates per byte. */
    static final int READ_BUFFER = 64 * 1024;
    /** A part's resume point is written after this many new bytes (and at the end). */
    static final long OFFSET_SAVE_EVERY = 256L * 1024;
    private volatile boolean chunkStop = false;

    /**
     * Fetches a YouTube stream on several ranged connections at once (faster than one
     * connection). If that fails for a reason other than pause, it falls back to one connection.
     */
    private void fetchYtStream(File partFile, String src, boolean resumable, long expected) throws Exception {
        if (!resumable || expected <= CHUNK || Prefs.parts() <= 1) {
            fetchTo(partFile, src, resumable, expected);
            return;
        }
        try {
            fetchChunked(partFile, src, expected);
        } catch (PausedException e) {
            throw e;
        } catch (Exception e) {
            // the server did not like parallel ranges: one connection, as before
            deleteTree(chunkDirOf(partFile));
            fetchTo(partFile, src, resumable, expected);
        }
    }

    /**
     * Each chunk keeps its own file, so a paused or failed download continues where every
     * chunk stopped. The chunks are joined in order into partFile at the end.
     */
    private void fetchChunked(File partFile, String src, long length) throws Exception {
        File chunkDir = chunkDirOf(partFile);
        //noinspection ResultOfMethodCallIgnored
        chunkDir.mkdirs();
        int count = (int) ((length + CHUNK - 1) / CHUNK);
        long already = 0;
        for (int i = 0; i < count; i++) {
            File cf = new File(chunkDir, "c" + i);
            if (cf.exists()) already += Math.min(cf.length(), chunkSize(i, length));
        }
        item.downloaded = passBase + already; // set before any worker starts
        chunkStop = false;
        int threads = Math.max(1, Math.min(Math.min(Prefs.parts(), CHUNK_THREADS), count));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                long start = (long) i * CHUNK;
                long end = start + chunkSize(i, length) - 1;
                futures.add(pool.submit(new ChunkWorker(src, start, end, new File(chunkDir, "c" + i))));
            }
            for (Future<?> f : futures) f.get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof PausedException) throw (PausedException) c;
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(c);
        } finally {
            chunkStop = true;
            pool.shutdownNow();
            // wait for the workers to leave their network reads before anything deletes files
            pool.awaitTermination(40, java.util.concurrent.TimeUnit.SECONDS);
        }

        try (FileOutputStream out = new FileOutputStream(partFile, false);
             FileChannel dst = out.getChannel()) {
            for (int i = 0; i < count; i++) {
                try (FileInputStream in = new FileInputStream(new File(chunkDir, "c" + i));
                     FileChannel part = in.getChannel()) {
                    long size = part.size();
                    long pos = 0;
                    while (pos < size) {
                        long moved = part.transferTo(pos, size - pos, dst);
                        if (moved <= 0) throw new java.io.IOException("chunk join stalled");
                        pos += moved;
                    }
                }
            }
        }
        deleteTree(chunkDir);
    }

    /** Pure: the size of chunk i of a file of this length. */
    static long chunkSize(int i, long length) {
        return Math.min(CHUNK, length - (long) i * CHUNK);
    }

    private static File chunkDirOf(File partFile) {
        return new File(partFile.getParentFile(), partFile.getName() + ".chunks");
    }

    private static void deleteTree(File d) {
        File[] files = d.listFiles();
        if (files != null) for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        d.delete();
    }

    private class ChunkWorker implements Callable<Void> {
        final String src;
        final long start, end;
        final File file;

        ChunkWorker(String src, long start, long end, File file) {
            this.src = src; this.start = start; this.end = end; this.file = file;
        }

        @Override
        public Void call() throws Exception {
            long want = end - start + 1;
            long offset = file.exists() ? Math.min(file.length(), want) : 0;
            int attempt = 0;
            while (offset < want) {
                checkPaused();
                checkNetwork();
                if (chunkStop) throw new Exception("stopped");
                long before = offset;
                HttpURLConnection c = null;
                try {
                    c = open(src);
                    c.setRequestProperty("Range", "bytes=" + (start + offset) + "-" + end);
                    int code = c.getResponseCode();
                    if (code != 206) throw new Exception("HTTP " + code);
                    try (InputStream in = c.getInputStream();
                         FileOutputStream out = new FileOutputStream(file, true)) {
                        byte[] buf = new byte[READ_BUFFER];
                        int n;
                        while (offset < want && (n = in.read(buf)) >= 0) {
                            checkPaused();
                            int take = (int) Math.min(n, want - offset);
                            out.write(buf, 0, take);
                            offset += take;
                            addProgress(take);
                            throttle(take);
                        }
                    }
                    if (offset < want) throw new Exception("connection ended early");
                } catch (PausedException e) {
                    throw e;
                } catch (Exception e) {
                    if (paused) throw new PausedException();
                    if (offset > before) attempt = 0; // progress made: the retry budget starts again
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
     * A YouTube choice: one stream as is, or a video-only stream and an audio stream that
     * are merged into one MP4. Links are looked up now, since they expire.
     */
    private void runYt() throws Exception {
        checkNetwork();
        YtResolver.Resolved r = YtResolver.resolve(item.url, item.format);
        // the extractor's title is the real video title; the sheet's placeholder name is replaced
        item.name = YtResolver.fileName(r.title, r.tag, r.ext);
        File dir = new File(ctx.getCacheDir(), "dl/" + item.id);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();

        if (r.audioUrl == null) {
            Probe p = probe(r.videoUrl);
            item.total = p.length;
            item.resumable = p.ranges && p.length > 0;
            save();
            DownloadService.notifyChanged(ctx);
            passBase = 0;
            File part = new File(dir, "single.part");
            fetchYtStream(part, r.videoUrl, item.resumable, p.length);
            try (FileInputStream in = new FileInputStream(part)) {
                copyToPublic(in, item.name, r.ext.equals("m4a") ? "audio/mp4" : null);
            }
        } else {
            Probe pv = probe(r.videoUrl);
            Probe pa = probe(r.audioUrl);
            long vLen = pv.length, aLen = pa.length;
            item.total = vLen > 0 && aLen > 0 ? vLen + aLen : -1;
            item.resumable = pv.ranges && pa.ranges && vLen > 0 && aLen > 0;
            save();
            DownloadService.notifyChanged(ctx);
            File vf = new File(dir, "video.part");
            File af = new File(dir, "audio.part");
            passBase = 0;
            if (!(vLen > 0 && vf.length() == vLen)) fetchYtStream(vf, r.videoUrl, item.resumable, vLen);
            passBase = Math.max(0, vLen);
            item.downloaded = passBase;
            if (!(aLen > 0 && af.length() == aLen)) fetchYtStream(af, r.audioUrl, item.resumable, aLen);
            File merged = new File(dir, "merged.mp4");
            mux(vf, af, merged);
            try (FileInputStream in = new FileInputStream(merged)) {
                copyToPublic(in, item.name, "video/mp4");
            }
        }

        cleanup(dir);
        item.file = Util.lastSaved.get();
        item.state = DownloadStore.ST_DONE;
        save();
        DownloadService.notifyChanged(ctx);
        DownloadService.notifyDone(ctx, item);
    }

    /**
     * Joins a video-only MP4 (AVC) and an M4A (AAC) into one MP4 without re-encoding.
     * Samples are written in time order so the muxer does not have to hold a whole track.
     */
    static void mux(File video, File audio, File out) throws Exception {
        MediaExtractor ve = new MediaExtractor();
        MediaExtractor ae = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean ok = false;
        try {
            ve.setDataSource(video.getAbsolutePath());
            ae.setDataSource(audio.getAbsolutePath());
            int vt = trackOf(ve, "video/");
            int at = trackOf(ae, "audio/");
            if (vt < 0 || at < 0) throw new Exception("merge: no video or audio track");
            ve.selectTrack(vt);
            ae.selectTrack(at);
            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vo = muxer.addTrack(ve.getTrackFormat(vt));
            int ao = muxer.addTrack(ae.getTrackFormat(at));
            muxer.start();

            ByteBuffer buf = ByteBuffer.allocate(4 << 20);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean vDone = false, aDone = false;
            while (!vDone || !aDone) {
                boolean takeVideo = !vDone && (aDone || ve.getSampleTime() <= ae.getSampleTime());
                MediaExtractor ex = takeVideo ? ve : ae;
                int n = ex.readSampleData(buf, 0);
                if (n < 0) {
                    if (takeVideo) vDone = true; else aDone = true;
                    continue;
                }
                info.offset = 0;
                info.size = n;
                info.presentationTimeUs = ex.getSampleTime();
                info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(takeVideo ? vo : ao, buf, info);
                ex.advance();
            }
            ok = true;
        } finally {
            ve.release();
            ae.release();
            if (muxer != null) {
                try { muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
            if (!ok) //noinspection ResultOfMethodCallIgnored
                out.delete();
        }
    }

    private static int trackOf(MediaExtractor ex, String mimePrefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) return i;
        }
        return -1;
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
                    byte[] buf = new byte[READ_BUFFER];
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
        // signed or logged-in links need the same cookies and page the browser had
        String cookie = CookieManager.getInstance().getCookie(u);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        if (item.referer != null && !item.referer.isEmpty()) c.setRequestProperty("Referer", item.referer);
        return c;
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

    private final Object progressLock = new Object();

    /**
     * Counts bytes from every connection of this task. Only the counters sit under the lock;
     * the store write and the UI refresh happen after it, so the chunk threads never queue
     * behind a disk write.
     */
    private void addProgress(long n) {
        boolean flush = false;
        long now = System.currentTimeMillis();
        synchronized (progressLock) {
            item.downloaded += n;
            speedWindowBytes += n;
            if (speedWindowStart == 0) speedWindowStart = now; // first window starts at the first byte
            long span = now - speedWindowStart;
            if (span >= 1000) {
                item.speed = speedWindowBytes * 1000 / Math.max(1, span);
                DownloadStore.setLiveSpeed(item.id, item.speed);
                speedWindowStart = now;
                speedWindowBytes = 0;
            }
            if (now - lastProgressFlush >= 700) {
                lastProgressFlush = now;
                flush = true;
            }
        }
        if (flush) {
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
