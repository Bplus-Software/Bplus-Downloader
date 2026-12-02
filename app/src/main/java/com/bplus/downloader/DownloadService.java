package com.bplus.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class DownloadService extends Service {

    private static final String TAG = "BplusDownloadSvc";
    private static final String CHANNEL = "downloads";
    private static final int NOTIF_ID = 42;

    public static final String ACTION_ENQUEUE = "enqueue";
    public static final String ACTION_PAUSE = "pause";
    public static final String ACTION_RESUME = "resume";
    public static final String ACTION_DELETE = "delete";
    public static final String ACTION_RECONCILE = "reconcile";
    public static final String ACTION_PAUSE_ALL = "pause_all";
    public static final String ACTION_RESUME_ALL = "resume_all";
    public static final String ACTION_RELEASE_SCHEDULED = "release_scheduled";

    public interface Listener { void onChanged(); }
    private static final List<Listener> listeners = new ArrayList<>();

    public static void addListener(Listener l) {
        synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); }
    }
    public static void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    // read from the service thread and from download threads: must be thread-safe
    private final Map<String, DownloadTask> running = new ConcurrentHashMap<>();
    private ExecutorService pool;
    private DownloadStore store;

    public static void enqueue(Context ctx, DownloadStore.Item item) {
        Intent i = new Intent(ctx, DownloadService.class);
        i.setAction(ACTION_ENQUEUE);
        i.putExtra("id", item.id);
        i.putExtra("url", item.url);
        i.putExtra("name", item.name);
        i.putExtra("kind", item.kind);
        i.putExtra("referer", item.referer);
        i.putExtra("format", item.format);
        start(ctx, i);
    }

    public static void action(Context ctx, String action, String id) {
        Intent i = new Intent(ctx, DownloadService.class);
        i.setAction(action);
        i.putExtra("id", id);
        start(ctx, i);
    }

    private static void start(Context ctx, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static String newId() { return UUID.randomUUID().toString().substring(0, 8); }

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        store = DownloadStore.get(this);
        pool = Executors.newFixedThreadPool(Math.max(1, Prefs.concurrent()));
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW));
        }
        startForegroundWith(notification(getString(R.string.app_name), null));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            handleIntent(intent);
        } catch (Throwable t) {
            // a store or engine failure must not close the app: tell the member instead
            Log.e(TAG, "download request failed", t);
            Toast.makeText(this, R.string.download_start_failed, Toast.LENGTH_LONG).show();
        }
        return START_STICKY;
    }

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        String id = intent.getStringExtra("id");
        switch (action) {
            case ACTION_ENQUEUE: {
                DownloadStore.Item it = id != null ? store.get(id) : null;
                if (it == null) {
                    it = new DownloadStore.Item();
                    it.id = intent.getStringExtra("id");
                    it.url = intent.getStringExtra("url");
                    it.name = intent.getStringExtra("name");
                    it.kind = intent.getStringExtra("kind");
                    it.referer = intent.getStringExtra("referer");
                    it.format = intent.getStringExtra("format");
                    it.total = -1; // unknown until the server answers
                    it.createdAt = System.currentTimeMillis();
                }
                it.error = null;
                long due = Scheduler.dueFor(System.currentTimeMillis());
                if (due > 0) {
                    it.state = DownloadStore.ST_SCHEDULED;
                    store.update(it);
                    Scheduler.arm(this, due);
                    notifyChanged(this);
                    break;
                }
                it.state = DownloadStore.ST_QUEUED;
                store.update(it);
                startTask(it);
                break;
            }
            case ACTION_PAUSE: {
                pauseOne(id);
                notifyChanged(this);
                break;
            }
            case ACTION_PAUSE_ALL: {
                for (DownloadStore.Item it : store.list()) {
                    if (DownloadStore.ST_DONE.equals(it.state) || DownloadStore.ST_ERROR.equals(it.state)
                            || DownloadStore.ST_PAUSED.equals(it.state)) continue;
                    pauseOne(it.id);
                }
                notifyChanged(this);
                break;
            }
            case ACTION_RESUME_ALL: {
                for (DownloadStore.Item it : store.list()) {
                    if (DownloadStore.ST_PAUSED.equals(it.state) || DownloadStore.ST_SCHEDULED.equals(it.state)
                            || DownloadStore.ST_WAITING_WIFI.equals(it.state)) {
                        it.state = DownloadStore.ST_QUEUED;
                        store.update(it);
                        startTask(it);
                    }
                }
                break;
            }
            case ACTION_RELEASE_SCHEDULED: {
                releaseScheduled();
                break;
            }
            case ACTION_RESUME: {
                DownloadStore.Item it = store.get(id);
                if (it != null && !DownloadStore.ST_DONE.equals(it.state)) {
                    it.state = DownloadStore.ST_QUEUED;
                    store.update(it);
                    startTask(it);
                }
                break;
            }
            case ACTION_DELETE: {
                DownloadTask t = running.get(id);
                if (t != null) t.cancel(); // stops it without writing its row back
                DownloadStore.Item gone = id != null ? store.get(id) : null;
                if (gone != null && DownloadStore.KIND_TORRENT.equals(gone.kind)) TorrentManager.remove(this, gone);
                store.delete(id);
                notifyChanged(this);
                break;
            }
            case ACTION_RECONCILE: {
                // app start: anything scheduled that is due starts now; otherwise keep the alarm set
                boolean waiting = false;
                for (DownloadStore.Item it : store.list()) if (DownloadStore.ST_SCHEDULED.equals(it.state)) waiting = true;
                if (waiting) {
                    long now = System.currentTimeMillis();
                    long due = Prefs.schedDue();
                    if (Prefs.schedMinutes() < 0) releaseScheduled();
                    else if (due == 0) Scheduler.arm(this, Scheduler.dueFor(now));
                    else if (due > now) Scheduler.arm(this, due);
                    else releaseScheduled();
                }
                // app start: re-enqueue anything that was mid-flight
                for (DownloadStore.Item it : store.list()) {
                    if (DownloadStore.ST_RUNNING.equals(it.state)
                            || DownloadStore.ST_QUEUED.equals(it.state)
                            || DownloadStore.ST_WAITING_WIFI.equals(it.state)) {
                        it.state = DownloadStore.ST_QUEUED;
                        store.update(it);
                        startTask(it);
                    }
                }
                break;
            }
        }
    }

    private void pauseOne(String id) {
        DownloadTask t = running.get(id);
        if (t != null) t.pause();
        DownloadStore.Item it = store.get(id);
        if (it != null && DownloadStore.KIND_TORRENT.equals(it.kind)) TorrentManager.pause(id);
        if (it != null && !DownloadStore.ST_DONE.equals(it.state)) {
            it.state = DownloadStore.ST_PAUSED;
            store.update(it);
        }
    }

    private void releaseScheduled() {
        Prefs.schedDue(0);
        for (DownloadStore.Item it : store.list()) {
            if (DownloadStore.ST_SCHEDULED.equals(it.state)) {
                it.state = DownloadStore.ST_QUEUED;
                store.update(it);
                startTask(it);
            }
        }
        notifyChanged(this);
    }

    private synchronized void startTask(DownloadStore.Item it) {
        if (DownloadStore.KIND_TORRENT.equals(it.kind)) {
            final DownloadStore.Item item = it;
            pool.execute(() -> TorrentManager.start(this, item));
            return;
        }
        if (running.containsKey(it.id)) return;
        DownloadTask task = new DownloadTask(this, it);
        running.put(it.id, task);
        pool.execute(() -> {
            try {
                task.run();
            } finally {
                DownloadStore.setLiveSpeed(it.id, 0);
                synchronized (DownloadService.this) {
                    running.remove(it.id);
                }
                notifyChanged(this);
                updateNotification();
            }
        });
        notifyChanged(this);
        updateNotification();
    }

    private void updateNotification() {
        if (!Prefs.notifyProgress()) return;
        int active = 0;
        long pct = -1;
        for (DownloadStore.Item it : store.list()) {
            if (DownloadStore.ST_RUNNING.equals(it.state)) {
                active++;
                if (it.total > 0) pct = it.downloaded * 100 / it.total;
            }
        }
        if (active == 0) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ID, notification(getString(R.string.app_name), null));
            return;
        }
        String text = active + " " + getString(R.string.state_running)
                + (pct >= 0 ? " · " + pct + "%" : "");
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, notification(getString(R.string.notif_title), text));
    }

    private Notification notification(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (text != null) b.setContentText(text);
        return b.build();
    }

    private void startForegroundWith(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else if (Build.VERSION.SDK_INT >= 26) {
            startForeground(NOTIF_ID, n);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    public static void notifyChanged(Context ctx) {
        List<Listener> copy;
        synchronized (listeners) { copy = new ArrayList<>(listeners); }
        // called from download threads: one listener that fails must not stop the download
        for (Listener l : copy) {
            try {
                l.onChanged();
            } catch (RuntimeException e) {
                android.util.Log.w("BplusDl", "listener failed", e);
            }
        }
    }

    public static void notifyDone(Context ctx, DownloadStore.Item item) {
        // completion rides on the same refresh; the UI marks it done
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
