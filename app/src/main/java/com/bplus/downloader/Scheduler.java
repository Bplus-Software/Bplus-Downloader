package com.bplus.downloader;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Scheduled start: with a time set, newly added downloads wait until that time.
 * One inexact alarm (no special permission) wakes the app at the next occurrence.
 * Android may delay it under battery saver, and an alarm does not survive a
 * reboot: opening the app re-checks and starts what is due.
 */
public class Scheduler {

    public static final String CHANNEL = "schedule";

    /** Pure: the first moment after nowMs whose local time is minutesOfDay (0..1439). */
    static long nextOccurrence(long nowMs, int minutesOfDay, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        c.set(Calendar.HOUR_OF_DAY, minutesOfDay / 60);
        c.set(Calendar.MINUTE, minutesOfDay % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= nowMs) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    static String label(int minutesOfDay) {
        return String.format(java.util.Locale.US, "%02d:%02d", minutesOfDay / 60, minutesOfDay % 60);
    }

    /** The time a new download waits for, or 0 when scheduling is off. */
    public static long dueFor(long nowMs) {
        int m = Prefs.schedMinutes();
        if (m < 0) return 0;
        long due = Prefs.schedDue();
        if (due <= nowMs) {
            due = nextOccurrence(nowMs, m, TimeZone.getDefault());
            Prefs.schedDue(due);
        }
        return due;
    }

    public static void arm(Context ctx, long due) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, ScheduleReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 21, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pi);
        } catch (Exception ignored) {
            // no alarm: opening the app still starts what is due
        }
    }

    public static void cancel(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, ScheduleReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 21, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (am != null) am.cancel(pi);
        } catch (Exception ignored) {
        }
        Prefs.schedDue(0);
    }

    /** The alarm: start the waiting downloads; if Android refuses a background start, ask the user to open the app. */
    public static class ScheduleReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            Prefs.init(ctx);
            Prefs.schedDue(0);
            try {
                DownloadService.action(ctx, DownloadService.ACTION_RELEASE_SCHEDULED, null);
            } catch (Exception e) {
                tapToStart(ctx);
            }
        }
    }

    static void tapToStart(Context ctx) {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL, ctx.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, 22, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_download)
                    .setContentTitle(ctx.getString(R.string.sched_tap_title))
                    .setContentText(ctx.getString(R.string.sched_tap_text))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(43, b.build());
        } catch (Exception ignored) {
        }
    }
}
