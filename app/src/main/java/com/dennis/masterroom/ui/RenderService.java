package com.dennis.masterroom.ui;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import com.dennis.masterroom.R;

/**
 * Keeps a render or save going with a notification while you use something else.
 *
 * begin and end are called on the main thread only. A job can fail within milliseconds, before
 * Android has created the service; stopping it at that point crashes the app ("startForegroundService()
 * did not then call startForeground()"). So end never stops a service that has not yet gone
 * foreground: it records that the work is over, and the service, once started, goes foreground and
 * stops itself straight away. Notifications are optional: with the permission refused the work runs
 * the same and the app's own screen shows progress and the result.
 */
public final class RenderService extends Service {
    private static final String WORKING = "render", DONE = "finished";
    private static final int WORK_ID = 1, DONE_ID = 2;
    /** Whether a job still wants the service. Main thread only. */
    private static boolean wanted;
    /** The running service once it has gone foreground. Main thread only. */
    private static RenderService running;

    private static NotificationManager manager(Context c) {
        NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        m.createNotificationChannel(new NotificationChannel(WORKING, "Mastering in progress", NotificationManager.IMPORTANCE_LOW));
        m.createNotificationChannel(new NotificationChannel(DONE, "Mastering finished", NotificationManager.IMPORTANCE_DEFAULT));
        return m;
    }

    private static Notification.Builder base(Context c, String channel, String text) {
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_stat).setContentTitle("Master Room")
                .setContentText(text).setContentIntent(tap);
    }

    private static Notification working(Context c, String text, int percent) {
        return base(c, WORKING, text).setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent, percent < 0).build();
    }

    static void begin(Context c) {
        wanted = true;
        try {
            c.startForegroundService(new Intent(c, RenderService.class));
        } catch (RuntimeException e) {
            // Not allowed to start one now (Android limits background starts): the work still runs,
            // only without the notification keeping it alive in the background.
            wanted = false;
        }
    }

    static void update(Context c, String text, int percent) {
        if (!wanted || !notificationsAllowed(c)) return;
        manager(c).notify(WORK_ID, working(c, text, percent));
    }

    static void end(Context c, String result) {
        wanted = false;
        RenderService s = running;
        if (s != null) s.finish();
        if (result != null && notificationsAllowed(c)) manager(c).notify(DONE_ID, base(c, DONE, result).setAutoCancel(true).build());
    }

    static boolean notificationsAllowed(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 33) return true;
        return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        manager(this);
        // Always go foreground first: Android requires it of a service started this way.
        startForeground(WORK_ID, working(this, "Starting", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        running = this;
        lastStart = id;
        if (!wanted) finish();
        return START_NOT_STICKY;
    }

    private int lastStart;

    private void finish() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        // Only this start: a job begun since then keeps the service.
        stopSelf(lastStart);
        if (running == this) running = null;
    }

    @Override public void onDestroy() {
        if (running == this) running = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
