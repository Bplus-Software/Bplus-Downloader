package com.bplus.downloader;

import android.content.Context;
import android.net.Uri;

import com.frostwire.jlibtorrent.Sha1Hash;
import com.frostwire.jlibtorrent.SessionManager;
import com.frostwire.jlibtorrent.TorrentHandle;
import com.frostwire.jlibtorrent.TorrentInfo;
import com.frostwire.jlibtorrent.TorrentStatus;
import com.frostwire.jlibtorrent.FileStorage;
import com.frostwire.jlibtorrent.swig.torrent_flags_t;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Torrents through jlibtorrent (libtorrent). Everything is lazy and guarded:
 * the native library is only loaded when the first torrent starts, and any
 * failure (for example a phone type the library has no build for) turns into
 * an error on that download, never a crash.
 * Files are saved in the app's own folder; a finished torrent is copied to
 * Downloads/B+ Downloader. Sharing after finishing is off by default.
 */
public class TorrentManager {

    static final String FILE_PREFIX = "torrent-file:";

    private static SessionManager session;
    private static boolean sessionPausedByUs;
    private static final Map<String, String> hashes = new HashMap<>();   // item id -> info hash (hex)
    private static final Set<String> prepared = new HashSet<>();
    private static final Set<String> finishing = new HashSet<>();
    private static Thread poller;
    private static final ExecutorService copier = Executors.newSingleThreadExecutor();
    private static volatile String lastError = "";

    public static String lastError() { return lastError; }

    // ------------------------------------------------------------ pure helpers (tested on the JVM)

    /** A magnet link with a usable info hash (40 hex or 32 base32 characters). */
    static boolean validMagnet(String s) {
        return hashOfMagnet(s) != null;
    }

    /** The info hash of a magnet link as 40 lower-case hex characters, or null. */
    static String hashOfMagnet(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() > 4000 || !t.toLowerCase(Locale.US).startsWith("magnet:?")) return null;
        for (String part : t.substring(8).split("&")) {
            String low = part.toLowerCase(Locale.US);
            if (!low.startsWith("xt=urn:btih:")) continue;
            String h = part.substring(12);
            if (h.matches("[0-9a-fA-F]{40}")) return h.toLowerCase(Locale.US);
            if (h.matches("[A-Za-z2-7]{32}")) return base32ToHex(h);
            return null;
        }
        return null;
    }

    static String base32ToHex(String b32) {
        String alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        long buffer = 0;
        int bits = 0;
        StringBuilder out = new StringBuilder();
        for (char ch : b32.toUpperCase(Locale.US).toCharArray()) {
            int v = alpha.indexOf(ch);
            if (v < 0) return null;
            buffer = (buffer << 5) | v;
            bits += 5;
            while (bits >= 8) {
                bits -= 8;
                out.append(String.format(Locale.US, "%02x", (buffer >> bits) & 0xff));
                buffer &= (1L << bits) - 1;
            }
        }
        return out.length() == 40 ? out.toString() : null;
    }

    /** The display name (dn=) of a magnet link, or null. */
    static String nameOfMagnet(String s) {
        if (s == null) return null;
        int q = s.indexOf('?');
        if (q < 0) return null;
        for (String part : s.substring(q + 1).split("&")) {
            if (part.toLowerCase(Locale.US).startsWith("dn=")) {
                try {
                    String n = Uri.decode(part.substring(3).replace('+', ' ')).trim();
                    n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
                    if (n.length() > 120) n = n.substring(0, 120);
                    return n.isEmpty() ? null : n;
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** Cheap check that bytes look like a .torrent file (a bencoded dictionary with an info key). */
    static boolean looksLikeTorrent(byte[] b) {
        if (b == null || b.length < 20 || b.length > 20_000_000 || b[0] != 'd') return false;
        String head = new String(b, 0, Math.min(b.length, 200_000), java.nio.charset.StandardCharsets.ISO_8859_1);
        return head.contains("4:info");
    }

    static String uploadLabel(Context c, int kbps) {
        return kbps <= 0 ? c.getString(R.string.unlimited) : kbps >= 1024 ? (kbps / 1024) + " MB/s" : kbps + " KB/s";
    }

    // ------------------------------------------------------------ adding (called from the UI)

    /** Returns 0 ok, 1 not a magnet link, 2 already in the list. */
    public static int addMagnet(Context ctx, String magnet) {
        String hash = hashOfMagnet(magnet);
        if (hash == null) return 1;
        String url = magnet.trim();
        DownloadStore store = DownloadStore.get(ctx);
        for (DownloadStore.Item o : store.list()) {
            if (DownloadStore.KIND_TORRENT.equals(o.kind) && hash.equals(hashOfMagnet(o.url))
                    && !DownloadStore.ST_DONE.equals(o.state)) return 2;
        }
        DownloadStore.Item it = new DownloadStore.Item();
        it.id = DownloadService.newId();
        it.url = url;
        String dn = nameOfMagnet(url);
        it.name = dn != null ? dn : "Torrent " + it.id;
        it.kind = DownloadStore.KIND_TORRENT;
        it.state = DownloadStore.ST_QUEUED;
        it.total = -1;
        it.createdAt = System.currentTimeMillis();
        store.insert(it);
        DownloadService.enqueue(ctx, it);
        return 0;
    }

    /** Returns 0 ok, 1 not a torrent file / unreadable. The file is copied into the app's own folder. */
    public static int addFile(Context ctx, Uri uri) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                if (in == null) return 1;
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 20_000_000) return 1;
                }
            }
            byte[] data = bo.toByteArray();
            if (!looksLikeTorrent(data)) return 1;
            String id = DownloadService.newId();
            File dir = new File(ctx.getFilesDir(), "torrent-files");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, id + ".torrent");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
            DownloadStore.Item it = new DownloadStore.Item();
            it.id = id;
            it.url = FILE_PREFIX + f.getAbsolutePath();
            it.name = "Torrent " + id;
            it.kind = DownloadStore.KIND_TORRENT;
            it.state = DownloadStore.ST_QUEUED;
            it.total = -1;
            it.createdAt = System.currentTimeMillis();
            DownloadStore store = DownloadStore.get(ctx);
            store.insert(it);
            DownloadService.enqueue(ctx, it);
            return 0;
        } catch (Exception e) {
            return 1;
        }
    }

    // ------------------------------------------------------------ session

    private static File saveRoot(Context ctx) {
        File d = ctx.getExternalFilesDir("torrents");
        if (d == null) d = new File(ctx.getFilesDir(), "torrents");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static synchronized boolean ensure(Context ctx) {
        if (session != null) return true;
        try {
            SessionManager s = new SessionManager(false);
            s.start();
            session = s;
            applyPrefs();
            startPoller(ctx.getApplicationContext());
            return true;
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
            session = null;
            return false;
        }
    }

    /** Upload limit and DHT switch from Settings. Safe to call at any time. */
    public static synchronized void applyPrefs() {
        if (session == null) return;
        try {
            session.uploadRateLimit(Prefs.torrentUploadKbps() * 1024);
            if (Prefs.torrentDht()) { if (!session.isDhtRunning()) session.startDht(); }
            else if (session.isDhtRunning()) session.stopDht();
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
        }
    }

    private static void fail(Context ctx, DownloadStore.Item it, String why) {
        it.state = DownloadStore.ST_ERROR;
        it.error = why;
        DownloadStore.get(ctx).update(it);
        DownloadService.notifyChanged(ctx);
    }

    // ------------------------------------------------------------ start / pause / remove (service thread)

    public static void start(Context ctx, DownloadStore.Item it) {
        DownloadStore store = DownloadStore.get(ctx);
        try {
            if (Prefs.torrentWifiOnly() && !Util.isUnmetered(ctx)) {
                it.state = DownloadStore.ST_WAITING_WIFI;
                store.update(it);
                DownloadService.notifyChanged(ctx);
                startPollerIfSession(ctx);
                return;
            }
            if (!ensure(ctx)) { fail(ctx, it, "torrents_unsupported"); return; }
            synchronized (TorrentManager.class) {
                String known = hashes.get(it.id);
                TorrentHandle existing = known == null ? null : session.find(new Sha1Hash(known));
                if (existing != null && existing.isValid()) {
                    existing.resume();
                } else {
                    File dir = new File(saveRoot(ctx), it.id);
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    String hash;
                    if (it.url.startsWith(FILE_PREFIX)) {
                        TorrentInfo ti = new TorrentInfo(new File(it.url.substring(FILE_PREFIX.length())));
                        hash = ti.infoHashV1().toHex();
                        it.name = ti.name() == null || ti.name().isEmpty() ? it.name : ti.name();
                        it.total = ti.totalSize();
                        session.download(ti, dir);
                    } else {
                        hash = hashOfMagnet(it.url);
                        if (hash == null) { fail(ctx, it, "bad_magnet"); return; }
                        torrent_flags_t none = new torrent_flags_t();
                        session.download(it.url, dir, none);
                    }
                    hashes.put(it.id, hash);
                    prepared.remove(it.id);
                }
            }
            it.state = DownloadStore.ST_RUNNING;
            it.error = null;
            it.resumable = true;
            store.update(it);
            DownloadService.notifyChanged(ctx);
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
            fail(ctx, it, "torrent_failed");
        }
    }

    public static synchronized void pause(String id) {
        try {
            if (session == null) return;
            String h = hashes.get(id);
            if (h == null) return;
            TorrentHandle th = session.find(new Sha1Hash(h));
            if (th != null && th.isValid()) {
                th.unsetFlags(com.frostwire.jlibtorrent.TorrentFlags.AUTO_MANAGED);
                th.pause();
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
        }
    }

    /** Stop and forget the torrent; the app's own copy of the data and the saved .torrent go too. */
    public static synchronized void remove(Context ctx, DownloadStore.Item it) {
        try {
            String h = hashes.remove(it.id);
            prepared.remove(it.id);
            if (session != null && h != null) {
                TorrentHandle th = session.find(new Sha1Hash(h));
                if (th != null && th.isValid()) session.remove(th);
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
        }
        deleteTree(new File(saveRoot(ctx), it.id));
        if (it.url != null && it.url.startsWith(FILE_PREFIX)) {
            //noinspection ResultOfMethodCallIgnored
            new File(it.url.substring(FILE_PREFIX.length())).delete();
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ------------------------------------------------------------ progress

    private static void startPollerIfSession(Context ctx) {
        // a Wi-Fi-only wait still needs the poller to notice Wi-Fi coming back
        synchronized (TorrentManager.class) {
            startPoller(ctx.getApplicationContext());
        }
    }

    private static synchronized void startPoller(final Context app) {
        if (poller != null && poller.isAlive()) return;
        poller = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1000);
                    tick(app);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable t) {
                    lastError = String.valueOf(t.getMessage());
                }
            }
        }, "torrent-poll");
        poller.setDaemon(true);
        poller.start();
    }

    private static void tick(Context ctx) {
        DownloadStore store = DownloadStore.get(ctx);
        boolean metered = Prefs.torrentWifiOnly() && !Util.isUnmetered(ctx);
        boolean changed = false;
        synchronized (TorrentManager.class) {
            if (session != null) {
                if (metered && !session.isPaused()) {
                    session.pause();
                    sessionPausedByUs = true;
                } else if (!metered && sessionPausedByUs) {
                    session.resume();
                    sessionPausedByUs = false;
                }
            }
        }
        for (DownloadStore.Item it : store.list()) {
            if (!DownloadStore.KIND_TORRENT.equals(it.kind)) continue;
            // the list is a second old: re-read so a delete or pause made meanwhile is not undone
            DownloadStore.Item fresh = store.get(it.id);
            if (fresh == null) continue;
            it = fresh;
            if (!metered && DownloadStore.ST_WAITING_WIFI.equals(it.state)) {
                start(ctx, it);
                changed = true;
                continue;
            }
            boolean active = DownloadStore.ST_RUNNING.equals(it.state)
                    || DownloadStore.ST_WAITING_WIFI.equals(it.state);
            if (!active) continue;
            synchronized (TorrentManager.class) {
                if (session == null) continue;
                String h = hashes.get(it.id);
                if (h == null) continue;
                TorrentHandle th = session.find(new Sha1Hash(h));
                if (th == null || !th.isValid()) continue;
                if (metered) {
                    if (!DownloadStore.ST_WAITING_WIFI.equals(it.state)) {
                        it.state = DownloadStore.ST_WAITING_WIFI;
                        store.update(it);
                        changed = true;
                    }
                    continue;
                }
                if (prepared.add(it.id)) th.unsetFlags(com.frostwire.jlibtorrent.TorrentFlags.AUTO_MANAGED);
                TorrentStatus st = th.status();
                long total = st.total();
                it.total = total > 0 ? total : -1;
                it.downloaded = st.totalDone();
                it.resumable = true;
                String nm = st.name();
                if (nm != null && !nm.isEmpty() && it.name.startsWith("Torrent ")) it.name = safeName(nm);
                it.state = DownloadStore.ST_RUNNING;
                if (it.url.startsWith("magnet:") && st.state() != TorrentStatus.State.DOWNLOADING_METADATA) {
                    saveMetadata(ctx, it, th);
                }
                store.update(it);
                changed = true;
                if (st.isFinished() && finishing.add(it.id)) {
                    final String id = it.id;
                    copier.execute(() -> finish(ctx, id));
                }
            }
        }
        if (changed) DownloadService.notifyChanged(ctx);
    }

    private static String safeName(String n) {
        String s = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return s.isEmpty() ? n : (s.length() > 120 ? s.substring(0, 120) : s);
    }

    /** Keep the .torrent once a magnet link has its metadata, so a restart does not need the swarm again. */
    private static void saveMetadata(Context ctx, DownloadStore.Item it, TorrentHandle th) {
        try {
            TorrentInfo ti = th.torrentFile();
            if (ti == null) return;
            byte[] data = ti.bencode();
            if (!looksLikeTorrent(data)) return;
            File dir = new File(ctx.getFilesDir(), "torrent-files");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, it.id + ".torrent");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
            it.url = FILE_PREFIX + f.getAbsolutePath();
        } catch (Throwable ignored) {
            // keep the magnet link
        }
    }

    // ------------------------------------------------------------ finished

    private static void finish(Context ctx, String id) {
        DownloadStore store = DownloadStore.get(ctx);
        final java.util.List<String> copied = new java.util.ArrayList<>();
        try {
            DownloadStore.Item it = store.get(id);
            if (it == null) return;
            File root = new File(saveRoot(ctx), id);
            TorrentInfo ti;
            synchronized (TorrentManager.class) {
                String h = hashes.get(id);
                TorrentHandle th = (session == null || h == null) ? null : session.find(new Sha1Hash(h));
                if (th == null || !th.isValid()) return;
                ti = th.torrentFile();
            }
            FileStorage fs = ti.files();
            int n = fs.numFiles();
            String firstLoc = null;
            for (int i = 0; i < n; i++) {
                String rel = fs.filePath(i);
                File src = new File(root, rel);
                if (!src.isFile()) continue;
                String display = n > 1 ? safeName(ti.name() + " - " + rel.substring(rel.indexOf('/') + 1).replace('/', '-'))
                        : safeName(src.getName());
                Util.Output out = Util.openPublicDownload(ctx, display, Util.mimeOf(display));
                try (InputStream in = new FileInputStream(src)) {
                    byte[] buf = new byte[1 << 16];
                    int r;
                    while ((r = in.read(buf)) > 0) out.stream.write(buf, 0, r);
                    Util.finishPublicDownload(ctx, out);
                    copied.add(Util.lastSaved.get());
                    if (firstLoc == null) firstLoc = Util.lastSaved.get();
                } catch (Exception e) {
                    Util.abortPublicDownload(ctx, out);
                    throw e;
                }
            }
            it = store.get(id);
            if (it == null) return;
            it.file = firstLoc;
            it.downloaded = it.total > 0 ? it.total : it.downloaded;
            it.state = DownloadStore.ST_DONE;
            it.error = null;
            store.update(it);
            if (!Prefs.torrentSeed()) {
                synchronized (TorrentManager.class) {
                    String h = hashes.remove(id);
                    if (session != null && h != null) {
                        TorrentHandle th = session.find(new Sha1Hash(h));
                        if (th != null && th.isValid()) session.remove(th);
                    }
                }
                deleteTree(root);
            }
            DownloadService.notifyChanged(ctx);
        } catch (Throwable t) {
            lastError = String.valueOf(t.getMessage());
            // a retry copies everything again: remove what this attempt already saved
            for (String loc : copied) Util.deleteLocation(ctx, loc);
            DownloadStore.Item it = store.get(id);
            if (it != null) {
                it.state = DownloadStore.ST_ERROR;
                it.error = "torrent_copy_failed";
                store.update(it);
                DownloadService.notifyChanged(ctx);
            }
        } finally {
            synchronized (TorrentManager.class) { finishing.remove(id); }
        }
    }
}
