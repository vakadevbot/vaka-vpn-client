package com.velnovgr.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Network;
import android.os.IBinder;
import android.os.SystemClock;

import com.velnovgr.vpn.api.VpnEngine;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class TunnelService extends Service {
    private static final String CHANNEL = "tunnel";
    static volatile boolean running;
    static volatile long connectedSince, verifiedConnection, appliedConnection;
    static volatile boolean foregroundPolling;
    static volatile String status = "Отключено";
    private static final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor();
    private java.util.concurrent.ScheduledFuture<?> task;
    private Panel panel;
    private VpnEngine engine;
    private String applied = "";
    private int index, failures;
    private long refreshed, lastHealthCheck;
    private volatile boolean stopping;
    private static final String[] CHECKS = {
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://cp.cloudflare.com/generate_204"
    };

    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        panel = Panel.get(this);
        engine = Engines.vpn.create(this);
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                CHANNEL, "VPN-соединение", NotificationManager.IMPORTANCE_LOW));
    }

    private Notification notification(String message) {
        PendingIntent open =
                PendingIntent.getActivity(
                        this,
                        0,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop =
                PendingIntent.getService(
                        this,
                        1,
                        new Intent(this, TunnelService.class).setAction("stop"),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(message)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Отключить", stop).build())
                .build();
    }

    private void show(String message) {
        show(message, false);
    }

    private void show(String message, boolean verified) {
        if (stopping) return;
        if (!verified) connectedSince = 0;
        else if (connectedSince == 0) connectedSince = SystemClock.elapsedRealtime();
        if (message.equals(status)) return;
        status = message;
        getSystemService(NotificationManager.class).notify(1, notification(message));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || "stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if ("reload".equals(intent.getAction())) {
            if (running) worker.execute(this::check);
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            status = "Подключаемся…";
            startForeground(1, notification(status));
            task = worker.scheduleWithFixedDelay(this::check, 0, 12, TimeUnit.SECONDS);
        }
        return START_NOT_STICKY;
    }

    private boolean hasInternet() {
        Network vpn = panel.network(true);
        if (vpn == null || !engine.active()) return false;
        for (String probe : CHECKS) {
            HttpURLConnection c = null;
            try {
                c = Panel.open(vpn, probe);
                if (c.getResponseCode() == 204) return true;
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return false;
    }

    private void check() {
        try {
            if (stopping) return;
            if (!applied.isEmpty() && !engine.active()) {
                stopSelf();
                return;
            }
            JSONObject profile = panel.state().optJSONObject("profile");
            long now = SystemClock.elapsedRealtime();
            if (now - lastHealthCheck >= 60_000 || lastHealthCheck == 0) {
                lastHealthCheck = now;
                BackendHealth.worker.execute(
                        () -> BackendHealth.check(getApplicationContext(), false));
            }
            if (profile == null
                    || (!foregroundPolling
                            && !applied.isEmpty()
                            && (refreshed == 0 || now - refreshed >= 30_000))) {
                refreshed = now;
                try {
                    profile = panel.refresh();
                } catch (Panel.Denied | Panel.Pending revoked) {
                    stopSelf();
                    return;
                } catch (Exception offline) {
                    if (profile == null) {
                        show("Ожидаем профиль подключения…");
                        return;
                    }
                }
            }
            if (stopping) return;
            List<String> configs = Panel.configs(profile);
            int retained = configs.indexOf(applied);
            if (retained >= 0) index = retained;
            else if (index >= configs.size()) index = 0;
            if (!configs.get(index).equals(applied)) {
                connectedSince = 0;
                verifiedConnection = 0;
                appliedConnection = 0;
                engine.connect(configs.get(index));
                appliedConnection = profile.optLong("connection");
                applied = configs.get(index);
                failures = 0;
                show(index == 0 ? "Проверяем основной вход…" : "Проверяем резервный вход…");
                return;
            }
            if (hasInternet()) {
                verifiedConnection = profile.optLong("connection");
                failures = 0;
                show(
                        index == 0
                                ? "Подключено · основной вход"
                                : "Подключено · резервный вход " + index,
                        true);
            } else if (++failures >= 2 && configs.size() > 1 && !stopping) {
                index = (index + 1) % configs.size();
                applied = "";
                failures = 0;
                show("Меняем вход…");
            } else {
                show("Проверяем доступ в интернет…");
            }
        } catch (Exception failure) {
            show("Ошибка подключения · повторяем проверку");
            index++;
            applied = "";
        }
    }

    @Override
    public void onDestroy() {
        stopping = true;
        if (task != null) task.cancel(false);
        connectedSince = 0;
        verifiedConnection = 0;
        running = false;
        status = "Отключено";
        worker.execute(
                () -> {
                    try {
                        engine.disconnect();
                    } catch (Exception ignored) {
                    }
                });
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
