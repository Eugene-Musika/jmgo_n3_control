package com.jmgo.n3control;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.IBinder;

/**
 * Persistent foreground service hosting ControlEngine and WebServer (:8788).
 */
public final class ControlService extends Service {
    private static final String CHANNEL_ID = "jmgo_n3_control";
    private static final int NOTIF_ID = 1001;

    private ControlEngine engine;
    private WebServer webServer;
    private String notificationLanguage;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (engine != null) {
                engine.wakeNudge();
            }
        }
    };

    public static void ensureStarted(Context ctx) {
        Intent i = new Intent(ctx, ControlService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            try { ctx.startService(i); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        engine = ControlEngine.get(this);
        startInForeground();
        engine.start();

        webServer = new WebServer(this, engine, () -> getMainExecutor().execute(this::refreshNotification));
        webServer.start();

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction("com.jmgo.action.STR_SCREEN_ON");
        filter.addAction("com.jmgo.action.STR_SCREEN_OFF");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
    }

    private void startInForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        notificationLanguage = LocaleHelper.effectiveLanguage(engine.getConfig().language);
        startForeground(NOTIF_ID, buildNotification(notificationLanguage));
    }

    private Notification buildNotification(String language) {
        Context localized = LocaleHelper.wrap(this, language);
        return new Notification.Builder(localized, CHANNEL_ID)
                .setContentTitle(localized.getString(R.string.app_name))
                .setContentText(localized.getString(R.string.notification_status))
                .setSmallIcon(R.drawable.icon)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void refreshNotification() {
        if (notificationLanguage == null) return;
        String language = LocaleHelper.effectiveLanguage(engine.getConfig().language);
        if (!language.equals(notificationLanguage)) {
            getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(language));
            notificationLanguage = language;
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshNotification();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (engine != null) engine.wakeNudge();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        notificationLanguage = null;
        try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        if (webServer != null) webServer.stop();
        if (engine != null) engine.stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
