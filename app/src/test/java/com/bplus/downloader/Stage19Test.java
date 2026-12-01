package com.bplus.downloader;

import static org.junit.Assert.*;

import android.content.Intent;
import java.util.Calendar;
import java.util.TimeZone;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class Stage19Test {
    private long at(TimeZone tz, int y, int mo, int d, int h, int mi) {
        Calendar c = Calendar.getInstance(tz);
        c.clear();
        c.set(y, mo - 1, d, h, mi, 0);
        return c.getTimeInMillis();
    }

    @Test public void nextOccurrence() {
        TimeZone tz = TimeZone.getTimeZone("Asia/Riyadh");
        long now = at(tz, 2026, 12, 1, 10, 0);
        assertEquals(at(tz, 2026, 12, 2, 2, 0), Scheduler.nextOccurrence(now, 120, tz));
        assertEquals(at(tz, 2026, 12, 1, 23, 30), Scheduler.nextOccurrence(now, 23 * 60 + 30, tz));
        assertEquals("exactly now rolls to tomorrow", at(tz, 2026, 12, 2, 10, 0), Scheduler.nextOccurrence(now, 600, tz));
        assertEquals("02:05", Scheduler.label(125));
    }

    private DownloadStore.Item item(String id) {
        DownloadStore.Item it = new DownloadStore.Item();
        it.id = id; it.url = "http://127.0.0.1:9/" + id + ".bin"; it.name = id + ".bin";
        it.kind = DownloadStore.KIND_DIRECT; it.state = DownloadStore.ST_QUEUED;
        it.total = -1; it.createdAt = System.currentTimeMillis();
        return it;
    }

    private Intent act(String a, String id) {
        return new Intent(RuntimeEnvironment.getApplication(), DownloadService.class).setAction(a).putExtra("id", id);
    }

    @Test public void scheduledHoldThenRelease() {
        Prefs.init(RuntimeEnvironment.getApplication());
        Prefs.schedMinutes(120);
        Prefs.schedDue(0);
        DownloadStore store = DownloadStore.get(RuntimeEnvironment.getApplication());
        store.insert(item("s1"));
        ServiceController<DownloadService> sc = Robolectric.buildService(DownloadService.class).create();
        sc.get().onStartCommand(act(DownloadService.ACTION_ENQUEUE, "s1"), 0, 1);
        assertEquals(DownloadStore.ST_SCHEDULED, store.get("s1").state);
        assertTrue(Prefs.schedDue() > System.currentTimeMillis());
        sc.get().onStartCommand(act(DownloadService.ACTION_RELEASE_SCHEDULED, null), 0, 2);
        assertNotEquals(DownloadStore.ST_SCHEDULED, store.get("s1").state);
        assertEquals(0, Prefs.schedDue());
        Prefs.schedMinutes(-1);
    }

    @Test public void scheduleOffStartsNormally() {
        Prefs.init(RuntimeEnvironment.getApplication());
        Prefs.schedMinutes(-1);
        DownloadStore store = DownloadStore.get(RuntimeEnvironment.getApplication());
        store.insert(item("n1"));
        ServiceController<DownloadService> sc = Robolectric.buildService(DownloadService.class).create();
        sc.get().onStartCommand(act(DownloadService.ACTION_ENQUEUE, "n1"), 0, 1);
        assertNotEquals(DownloadStore.ST_SCHEDULED, store.get("n1").state);
    }

    @Test public void pauseAllThenResumeAll() {
        Prefs.init(RuntimeEnvironment.getApplication());
        Prefs.schedMinutes(-1);
        DownloadStore store = DownloadStore.get(RuntimeEnvironment.getApplication());
        DownloadStore.Item a = item("p1"); a.state = DownloadStore.ST_QUEUED; store.insert(a);
        DownloadStore.Item d = item("p2"); d.state = DownloadStore.ST_DONE; store.insert(d);
        DownloadStore.Item e = item("p3"); e.state = DownloadStore.ST_ERROR; store.insert(e);
        ServiceController<DownloadService> sc = Robolectric.buildService(DownloadService.class).create();
        sc.get().onStartCommand(act(DownloadService.ACTION_PAUSE_ALL, null), 0, 1);
        assertEquals(DownloadStore.ST_PAUSED, store.get("p1").state);
        assertEquals("finished stays finished", DownloadStore.ST_DONE, store.get("p2").state);
        assertEquals("failed stays failed", DownloadStore.ST_ERROR, store.get("p3").state);
        sc.get().onStartCommand(act(DownloadService.ACTION_RESUME_ALL, null), 0, 2);
        assertNotEquals(DownloadStore.ST_PAUSED, store.get("p1").state);
        assertEquals(DownloadStore.ST_ERROR, store.get("p3").state);
    }

    @Test public void reconcileKeepsFutureScheduleAndReleasesDue() {
        Prefs.init(RuntimeEnvironment.getApplication());
        DownloadStore store = DownloadStore.get(RuntimeEnvironment.getApplication());
        DownloadStore.Item a = item("r1"); a.state = DownloadStore.ST_SCHEDULED; store.insert(a);
        ServiceController<DownloadService> sc = Robolectric.buildService(DownloadService.class).create();
        Prefs.schedMinutes(120);
        Prefs.schedDue(System.currentTimeMillis() + 3600_000L);
        sc.get().onStartCommand(act(DownloadService.ACTION_RECONCILE, null), 0, 1);
        assertEquals(DownloadStore.ST_SCHEDULED, store.get("r1").state);
        Prefs.schedDue(System.currentTimeMillis() - 1000L);
        sc.get().onStartCommand(act(DownloadService.ACTION_RECONCILE, null), 0, 2);
        assertNotEquals(DownloadStore.ST_SCHEDULED, store.get("r1").state);
        Prefs.schedMinutes(-1);
    }

    @Test public void settingsShowsNewRows() {
        Prefs.init(RuntimeEnvironment.getApplication());
        Robolectric.buildActivity(SettingsActivity.class).setup();
    }
}
