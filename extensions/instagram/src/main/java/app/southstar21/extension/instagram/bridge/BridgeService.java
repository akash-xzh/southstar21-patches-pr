package app.southstar21.extension.instagram.bridge;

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
 * Keeps the bridge process alive after the app leaves the foreground, showing the signed-in
 * Instagram account handle and a Stop action button on the ongoing notification.
 */
public final class BridgeService extends Service {
    private static final String CHANNEL_ID = "pr_bridge";
    private static final String ACTION_STOP = "app.southstar21.extension.instagram.bridge.STOP";
    private static final String PREFS_NAME = "southstar21_bridge";
    private static final String KEY_STOPPED = "bridge_stopped";
    private static volatile BridgeService activeInstance;

    public static boolean isStopped(Context context) {
        if (context == null) return false;
        try {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_STOPPED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setStopped(Context context, boolean stopped) {
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_STOPPED, stopped)
                    .commit();
        } catch (Throwable ignored) {}
    }

    private static int notificationId() {
        int userId = android.os.Process.myUid() / 100000;
        return 48913 + userId;
    }

    public static boolean isRunning() {
        return activeInstance != null;
    }

    /** Starts the service, or the bridge alone when the platform refuses the service. */
    public static void start(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, BridgeService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable ignored) {
            // Service blocked (e.g. background start restriction): the bridge still runs in-process.
            InstagramBridge.install(context);
        }
    }

    /** Stops the bridge server, clears the ongoing notification, and stops the service. */
    public static void stop(Context context) {
        if (context != null) setStopped(context, true);
        InstagramBridge.stopServer();
        BridgeService svc = activeInstance;
        activeInstance = null;
        if (svc != null) {
            try { svc.stopForeground(true); } catch (Throwable ignored) {}
            try { svc.stopSelf(); } catch (Throwable ignored) {}
        }
        if (context != null) {
            try {
                NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (manager != null) manager.cancel(notificationId());
            } catch (Throwable ignored) {}
            try {
                Intent intent = new Intent(context, BridgeService.class);
                intent.setAction(ACTION_STOP);
                context.stopService(intent);
            } catch (Throwable ignored) {}
        }
    }

    /** Updates the running notification with the resolved Instagram username. */
    public static void updateNotification(String username) {
        BridgeService svc = activeInstance;
        if (svc == null) return;
        try {
            NotificationManager manager = (NotificationManager) svc.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(notificationId(), svc.buildNotification(username));
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        try {
            startForegroundCompat(buildNotification(InstagramBridge.getCachedUsername()));
        } catch (Throwable ignored) {}
        InstagramBridge.install(getApplicationContext());
        resolveUsernameAsync();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            setStopped(getApplicationContext(), true);
            InstagramBridge.stopServer();
            activeInstance = null;
            try {
                stopForeground(true);
            } catch (Throwable ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        activeInstance = this;
        InstagramBridge.install(getApplicationContext());
        updateNotification(InstagramBridge.getCachedUsername());
        resolveUsernameAsync();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void resolveUsernameAsync() {
        Thread t = new Thread(() -> {
            try {
                // Short delay so the bridge binds its port and captures auth headers
                Thread.sleep(1500);
                String u = InstagramBridge.resolveUsernameForNotification();
                if (u == null || u.isEmpty()) {
                    Thread.sleep(4000);
                    u = InstagramBridge.resolveUsernameForNotification();
                }
                updateNotification(u);
            } catch (Throwable ignored) {}
        }, "ig-bridge-notif");
        t.setDaemon(true);
        t.start();
    }

    private void startForegroundCompat(Notification notification) {
        int id = notificationId();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(id, notification);
        }
    }

    private Notification buildNotification(String username) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Bridge", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            channel.setSound(null, null);
            manager.createNotificationChannel(channel);
        }

        int icon = getApplicationInfo().icon;
        if (icon == 0) icon = android.R.drawable.stat_notify_sync;

        Intent stopIntent = new Intent(this, BridgeService.class);
        stopIntent.setAction(ACTION_STOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        String pkg = getPackageName();
        boolean isLite = InstagramBridge.isLiteBridgeApp(this);
        String cloneSuffix = "";
        if (pkg != null && pkg.startsWith("com.instagram.lite.")) {
            cloneSuffix = " " + pkg.substring("com.instagram.lite.".length());
        } else if (pkg != null && pkg.startsWith("com.instagram.android.")) {
            cloneSuffix = " " + pkg.substring("com.instagram.android.".length());
        }
        int userId = android.os.Process.myUid() / 100000;
        String profileTag = userId == 0 ? "Main" : (userId == 999 ? "Clone" : "Work");
        String appTag = (isLite ? ("IG Lite" + cloneSuffix) : ("Instagram" + cloneSuffix)) + " · " + profileTag;
        String title = (username != null && !username.isEmpty())
                ? ("@" + username + " (" + appTag + ")")
                : (appTag + " bridge");
        String text = "Listening on :" + InstagramBridge.getBoundPort();

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(icon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(Notification.PRIORITY_LOW)
                .addAction(0, "Stop", stopPi)
                .build();
    }
}
