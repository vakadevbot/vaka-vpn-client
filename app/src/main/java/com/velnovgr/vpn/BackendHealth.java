package com.velnovgr.vpn;

import android.Manifest;
import android.app.*;
import android.app.job.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Network;
import android.os.Build;

import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class BackendHealth extends JobService {
    private static final String CHANNEL = "panel-availability";
    private static final int NOTICE = 24, JOB = 25;
    static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("health", MODE_PRIVATE);
    }

    static String status(Context c) {
        SharedPreferences p = prefs(c);
        return Panel.get(c).vault.origin().equals(p.getString("origin", ""))
                ? p.getString("status", "checking")
                : "checking";
    }

    static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(JOB) == null)
            scheduler.schedule(
                    new JobInfo.Builder(
                                    JOB, new android.content.ComponentName(c, BackendHealth.class))
                            .setPeriodic(15 * 60_000L)
                            .setPersisted(true)
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .build());
    }

    @Override
    public boolean onStartJob(JobParameters args) {
        worker.execute(
                () -> {
                    try {
                        check(this, false);
                    } finally {
                        jobFinished(args, false);
                    }
                });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters args) {
        return true;
    }

    static JSONObject probe(Panel panel, String origin) throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        Network vpn = panel.network(true), normal = panel.network(false);
        Network[] paths =
                vpn == null
                        ? new Network[] {normal}
                        : normal == null ? new Network[] {vpn} : new Network[] {normal, vpn};
        for (Network n : paths) {
            HttpURLConnection c =
                    Panel.open(n, origin + "/api/portal/mobile/health?nonce=" + nonce);
            try {
                c.setConnectTimeout(3500);
                c.setReadTimeout(3500);
                if (c.getResponseCode() == 200) {
                    JSONObject value =
                            new JSONObject(
                                    new String(
                                            Panel.read(c.getInputStream(), 8192),
                                            StandardCharsets.UTF_8));
                    if ("vpn-panel".equals(value.optString("service"))
                            && value.optInt("version") == 1
                            && nonce.equals(value.optString("nonce"))
                            && origin.equals(value.optString("origin"))) return value;
                }
            } catch (IOException | org.json.JSONException ignored) {
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("Кабинет недоступен");
    }

    private static void channel(Panel panel) {
        String path =
                Updates.API + "/contents/channel.json?ref=main";
        for (Network n : new Network[] {panel.network(false), panel.network(true)}) {
            HttpURLConnection c = null;
            try {
                c = Panel.open(n, path);
                c.setRequestProperty("Accept", "application/vnd.github.raw+json");
                c.setConnectTimeout(3500);
                c.setReadTimeout(3500);
                if (c.getResponseCode() != 200) continue;
                JSONObject json =
                        new JSONObject(
                                new String(
                                        Panel.read(c.getInputStream(), 4096),
                                        StandardCharsets.UTF_8));
                panel.vault.updateChannel(
                        Panel.origin(json.getString("origin")), json.getLong("revision"));
                return;
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    static synchronized void check(Context context, boolean force) {
        Context c = context.getApplicationContext();
        Panel panel = Panel.get(c);
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("checked", 0) < 30_000 && !"checking".equals(status(c)))
            return;
        if (panel.network(false) == null && panel.network(true) == null) {
            p.edit()
                    .putString("origin", panel.vault.origin())
                    .putString("status", "offline")
                    .putLong("checked", now)
                    .apply();
            return;
        }
        if (force || now - p.getLong("channelChecked", 0) >= 300_000) {
            channel(panel);
            p.edit().putLong("channelChecked", now).apply();
        }
        String origin = panel.vault.origin();
        String state = "down";
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                JSONObject proof = probe(panel, origin);
                if (!origin.equals(panel.vault.origin())) return;
                state = panel.adopt(origin, proof) ? "up" : "rebind";
                break;
            } catch (Exception ignored) {
            }
        }
        if (!origin.equals(panel.vault.origin())) return;
        p.edit()
                .putString("origin", origin)
                .putString("status", state)
                .putLong("checked", now)
                .apply();
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        if ("down".equals(state)) {
            if (origin.equals(p.getString("notified", ""))) return;
            manager.createNotificationChannel(
                    new NotificationChannel(
                            CHANNEL,
                            "Доступность кабинета",
                            NotificationManager.IMPORTANCE_DEFAULT));
            if (Build.VERSION.SDK_INT >= 33
                    && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) return;
            if (!manager.areNotificationsEnabled()
                    || manager.getNotificationChannel(CHANNEL).getImportance()
                            == NotificationManager.IMPORTANCE_NONE) return;
            PendingIntent intent =
                    PendingIntent.getActivity(
                            c,
                            24,
                            new Intent(c, MainActivity.class)
                                    .addFlags(
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            manager.notify(
                    NOTICE,
                    new Notification.Builder(c, CHANNEL)
                            .setSmallIcon(android.R.drawable.stat_notify_error)
                            .setContentTitle(c.getString(R.string.cabinet_unavailable))
                            .setContentText(
                                    "Откройте приложение, чтобы проверить связь или указать новый"
                                        + " адрес.")
                            .setContentIntent(intent)
                            .setAutoCancel(true)
                            .build());
            p.edit().putString("notified", origin).apply();
        } else {
            manager.cancel(NOTICE);
            p.edit().remove("notified").apply();
        }
    }
}
