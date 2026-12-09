package com.velnovgr.vpn;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;

/** Route a user-visible error to the foreground window or the notification shade. */
final class ClientErrors {
    private static final String CHANNEL = "client_errors";
    private static final int NOTICE = 37;
    private static WeakReference<MainActivity> foreground = new WeakReference<>(null);

    static void resume(MainActivity activity) {
        foreground = new WeakReference<>(activity);
        String message = activity.getSharedPreferences(CHANNEL, 0).getString("pending", "");
        if (!message.isEmpty()) report(activity, message);
    }

    static void pause(MainActivity activity) {
        if (foreground.get() == activity) foreground.clear();
    }

    static void report(Context context, String message) {
        Context app = context.getApplicationContext();
        if (message == null || message.trim().isEmpty()) return;
        new Handler(Looper.getMainLooper())
                .post(
                        () -> {
                            var prefs = app.getSharedPreferences(CHANNEL, 0);
                            NotificationManager manager =
                                    app.getSystemService(NotificationManager.class);
                            prefs.edit().putString("pending", message).apply();
                            var active = foreground.get();
                            if (active != null && !active.isFinishing() && !active.isDestroyed()) {
                                manager.cancel(NOTICE);
                                active.showClientError(message);
                                return;
                            }
                            manager.createNotificationChannel(
                                    new NotificationChannel(
                                            CHANNEL,
                                            "Ошибки VakaVPN",
                                            NotificationManager.IMPORTANCE_DEFAULT));
                            if (Build.VERSION.SDK_INT >= 33
                                    && app.checkSelfPermission(
                                                    Manifest.permission.POST_NOTIFICATIONS)
                                            != PackageManager.PERMISSION_GRANTED) return;
                            var open =
                                    new Intent(app, MainActivity.class)
                                            .addFlags(
                                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                            var action =
                                    PendingIntent.getActivity(
                                            app,
                                            NOTICE,
                                            open,
                                            PendingIntent.FLAG_IMMUTABLE
                                                    | PendingIntent.FLAG_UPDATE_CURRENT);
                            manager.notify(
                                    NOTICE,
                                    new Notification.Builder(app, CHANNEL)
                                            .setSmallIcon(android.R.drawable.stat_notify_error)
                                            .setContentTitle("VakaVPN")
                                            .setContentText(message)
                                            .setStyle(
                                                    new Notification.BigTextStyle()
                                                            .bigText(message))
                                            .setVisibility(Notification.VISIBILITY_PRIVATE)
                                            .setOnlyAlertOnce(true)
                                            .setContentIntent(action)
                                            .setAutoCancel(true)
                                            .build());
                        });
    }

    static void dismiss(Context context) {
        context.getSharedPreferences(CHANNEL, 0).edit().remove("pending").apply();
    }
}
