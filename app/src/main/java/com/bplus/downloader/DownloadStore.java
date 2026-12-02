package com.bplus.downloader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class DownloadStore extends SQLiteOpenHelper {

    public static final String KIND_DIRECT = "direct";
    public static final String KIND_HLS = "hls";
    public static final String KIND_TORRENT = "torrent";
    public static final String KIND_YT = "yt";

    public static final String ST_QUEUED = "queued";
    public static final String ST_RUNNING = "running";
    public static final String ST_PAUSED = "paused";
    public static final String ST_WAITING_WIFI = "waiting_wifi";
    public static final String ST_SCHEDULED = "scheduled";
    public static final String ST_DONE = "done";
    public static final String ST_ERROR = "error";

    public static class Item {
        public String id;
        public String url;
        public String name;
        public String kind;
        public String state;
        public long total;       // -1 unknown
        public long downloaded;
        public boolean resumable;
        public String error;
        public long createdAt;
        public String file;      // content:// uri or absolute path of the saved file
        public String referer;   // page the link came from; sent as Referer for signed links
        public String format;    // YouTube choice, e.g. "v:18", "m:137+140", "a:140"; null otherwise
        // runtime only
        public transient long speed;
    }

    private static DownloadStore instance;

    /** Live speed per download id: {bytes per second, time it was last set}. Runtime only. */
    private static final Map<String, long[]> LIVE = new ConcurrentHashMap<>();

    /** Called by the engine each second while a download moves bytes; 0 clears it. */
    public static void setLiveSpeed(String id, long bytesPerSec) {
        if (id == null) return;
        try {
            if (bytesPerSec <= 0) LIVE.remove(id);
            else LIVE.put(id, new long[]{bytesPerSec, System.currentTimeMillis()});
        } catch (Throwable ignored) {
            // speed is cosmetic; never let it break a download
        }
    }

    /** The current speed, or 0 when nothing was reported in the last 3 seconds (a stalled download). */
    public static long liveSpeed(String id) {
        if (id == null) return 0;
        long[] v = LIVE.get(id);
        if (v == null) return 0;
        if (System.currentTimeMillis() - v[1] > 3000) {
            LIVE.remove(id);
            return 0;
        }
        return v[0];
    }

    public static synchronized DownloadStore get(Context ctx) {
        if (instance == null) instance = new DownloadStore(ctx.getApplicationContext());
        return instance;
    }

    private DownloadStore(Context ctx) {
        super(ctx, "downloads.db", null, 6);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE downloads(" +
                "id TEXT PRIMARY KEY, url TEXT, name TEXT, kind TEXT, state TEXT," +
                "total INTEGER, downloaded INTEGER, resumable INTEGER, error TEXT, created INTEGER, file TEXT, referer TEXT, format TEXT)");
        createBrowseTables(db);
    }

    /**
     * Version 5 of 1.0.22 created fresh databases without the format column, so every
     * write failed. Adds any column that is missing; safe to run on every open.
     */
    private static void ensureDownloadColumns(SQLiteDatabase db) {
        java.util.Set<String> have = new java.util.HashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(downloads)", null)) {
            int ni = c.getColumnIndex("name");
            while (ni >= 0 && c.moveToNext()) have.add(c.getString(ni));
        }
        if (have.isEmpty()) return; // no downloads table at all
        if (!have.contains("file")) db.execSQL("ALTER TABLE downloads ADD COLUMN file TEXT");
        if (!have.contains("referer")) db.execSQL("ALTER TABLE downloads ADD COLUMN referer TEXT");
        if (!have.contains("format")) db.execSQL("ALTER TABLE downloads ADD COLUMN format TEXT");
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly()) ensureDownloadColumns(db);
    }

    private static void createBrowseTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS history(" +
                "url TEXT PRIMARY KEY, title TEXT, visited INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks(" +
                "url TEXT PRIMARY KEY, title TEXT, created INTEGER)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createBrowseTables(db);
        if (oldV < 3) db.execSQL("ALTER TABLE downloads ADD COLUMN file TEXT");
        if (oldV < 4) db.execSQL("ALTER TABLE downloads ADD COLUMN referer TEXT");
        if (oldV < 5) db.execSQL("ALTER TABLE downloads ADD COLUMN format TEXT");
        if (oldV < 6) ensureDownloadColumns(db);
    }

    public synchronized void insert(Item it) {
        ContentValues v = new ContentValues();
        v.put("id", it.id);
        v.put("url", it.url);
        v.put("name", it.name);
        v.put("kind", it.kind);
        v.put("state", it.state);
        v.put("total", it.total);
        v.put("downloaded", it.downloaded);
        v.put("resumable", it.resumable ? 1 : 0);
        v.put("error", it.error);
        v.put("created", it.createdAt);
        v.put("file", it.file);
        v.put("referer", it.referer);
        v.put("format", it.format);
        getWritableDatabase().insertWithOnConflict("downloads", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void update(Item it) {
        insert(it); // same REPLACE semantics
    }

    public synchronized void delete(String id) {
        getWritableDatabase().delete("downloads", "id=?", new String[]{id});
    }

    public synchronized Item get(String id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT * FROM downloads WHERE id=?", new String[]{id})) {
            if (c.moveToFirst()) return from(c);
        }
        return null;
    }

    public synchronized List<Item> list() {
        List<Item> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT * FROM downloads ORDER BY created DESC", null)) {
            while (c.moveToNext()) out.add(from(c));
        }
        return out;
    }

    // ---------------------------------------------------------- history & bookmarks

    public static class Entry {
        public String url;
        public String title;
        public long at;
    }

    public synchronized void addVisit(String url, String title) {
        if (url == null || url.isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("url", url);
        v.put("title", title == null ? "" : title);
        v.put("visited", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized List<Entry> listHistory(String query) {
        return queryEntries("history", "visited", query);
    }

    public synchronized void deleteHistory(String url) {
        getWritableDatabase().delete("history", "url=?", new String[]{url});
    }

    public synchronized void clearHistory() {
        getWritableDatabase().delete("history", null, null);
    }

    public synchronized void addBookmark(String url, String title) {
        if (url == null || url.isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("url", url);
        v.put("title", title == null ? "" : title);
        v.put("created", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("bookmarks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void removeBookmark(String url) {
        getWritableDatabase().delete("bookmarks", "url=?", new String[]{url});
    }

    public synchronized boolean isBookmarked(String url) {
        if (url == null) return false;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM bookmarks WHERE url=?", new String[]{url})) {
            return c.moveToFirst();
        }
    }

    public synchronized List<Entry> listBookmarks(String query) {
        return queryEntries("bookmarks", "created", query);
    }

    private List<Entry> queryEntries(String table, String timeCol, String query) {
        List<Entry> out = new ArrayList<>();
        String sql = "SELECT url, title, " + timeCol + " FROM " + table;
        String[] args = null;
        if (query != null && !query.trim().isEmpty()) {
            sql += " WHERE url LIKE ? OR title LIKE ?";
            String like = "%" + query.trim() + "%";
            args = new String[]{like, like};
        }
        sql += " ORDER BY " + timeCol + " DESC";
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                Entry e = new Entry();
                e.url = c.getString(0);
                e.title = c.getString(1);
                e.at = c.getLong(2);
                out.add(e);
            }
        }
        return out;
    }

    private Item from(Cursor c) {
        Item it = new Item();
        it.id = c.getString(0);
        it.url = c.getString(1);
        it.name = c.getString(2);
        it.kind = c.getString(3);
        it.state = c.getString(4);
        it.total = c.getLong(5);
        it.downloaded = c.getLong(6);
        it.resumable = c.getInt(7) == 1;
        it.error = c.getString(8);
        it.createdAt = c.getLong(9);
        int fi = c.getColumnIndex("file");
        it.file = fi >= 0 ? c.getString(fi) : null;
        int ri = c.getColumnIndex("referer");
        it.referer = ri >= 0 ? c.getString(ri) : null;
        int fmi = c.getColumnIndex("format");
        it.format = fmi >= 0 ? c.getString(fmi) : null;
        it.speed = liveSpeed(it.id);
        return it;
    }
}
