package app.openremote;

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

/**
 * Keeps Bluetooth mode connected while Remote is not on screen (screen off, another app).
 * Android unregisters a Bluetooth HID app as soon as it leaves the foreground unless it runs
 * a foreground service. {@link Sender} starts it with Bluetooth mode
 * and stops it when it lets go of the TV (10 minutes after the app leaves the screen).
 */
public class BtKeepService extends Service {
    private static final String CHANNEL = "bt";
    private static boolean running;

    static void start(Context c) {
        if (running) return;
        try {
            c.startForegroundService(new Intent(c, BtKeepService.class));
        } catch (RuntimeException e) {
            // not allowed from the background (Android 12+); the next time the app is open it starts
        }
    }

    static void stop(Context c) {
        if (running) c.stopService(new Intent(c, BtKeepService.class));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Bluetooth remote", NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(this, 3,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(getResources().getIdentifier("ic_tile_power", "drawable", getPackageName()))
                .setContentTitle("Bluetooth remote connected")
                .setContentText("Tap to open Remote")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(2, n);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
