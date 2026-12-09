package com.velnovgr.vpn;

import android.Manifest;
import android.app.*;
import android.app.job.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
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
        if (!Panel.get(c).vault.origin().equals(p.getString("origin", ""))) return "checking";
        String state = p.getString("status", "checking");
        long age = System.currentTimeMillis() - p.getLong("checked", 0);
        if ("down".equals(state)
                && (p.getInt("failures", 0) < REQUIRED_FAILURES || age < 0 || age > MAX_GAP))
            return "checking";
        return state;
    }

    private static final int CONFIRM_JOB = 26, REQUIRED_FAILURES = 3;
    private static final long SPACING = 30_000, MAX_GAP = 40 * 60_000L;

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

    private static void confirmLater(Context c, int failures) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        // A running JobService must finish before its own job ID can be reused.
        int jobId = CONFIRM_JOB + failures - 1;
        if (scheduler.getPendingJob(jobId) != null) return;
        scheduler.schedule(
                new JobInfo.Builder(
                                jobId, new android.content.ComponentName(c, BackendHealth.class))
                        .setMinimumLatency(SPACING + 1000)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .build());
    }

    @Override
    public boolean onStartJob(JobParameters args) {
        worker.execute(
                () -> {
                    try {
                        if (args.getJobId() == JOB) {
                            try {
                                Panel.get(this).workspace();
                            } catch (Exception ignored) {
                                /* Retry next job. */
                            }
                            ClientFeedback.flush(this);
                            AppUpdate.checkInBackground(this);
                        }
                        int failures = prefs(this).getInt("failures", 0);
                        if (args.getJobId() == JOB
                                || (failures > 0 && failures < REQUIRED_FAILURES))
                            check(this, args.getJobId() != JOB);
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
        Panel.Reply reply =
                panel.get(origin + "/api/portal/mobile/health?nonce=" + nonce, null, 8192);
        if (reply.status() != 200) throw new IOException("Панель вернула HTTP " + reply.status());
        JSONObject value = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
        if ("vpn-panel".equals(value.optString("service"))
                && value.optInt("version") == 1
                && nonce.equals(value.optString("nonce"))
                && origin.equals(value.optString("origin"))) return value;
        throw new IOException("Некорректный ответ панели");
    }

    private static void channel(Panel panel) {
        String path = Updates.API + "/contents/channel.json?ref=main";
        HttpURLConnection c = null;
        try {
            c = Updates.open(path);
            c.setRequestProperty("Accept", "application/vnd.github.raw+json");
            c.setConnectTimeout(3500);
            c.setReadTimeout(3500);
            if (c.getResponseCode() != 200) return;
            JSONObject json =
                    new JSONObject(
                            new String(
                                    Panel.read(c.getInputStream(), 4096), StandardCharsets.UTF_8));
            panel.vault.updateChannel(
                    Panel.origin(json.getString("origin")), json.getLong("revision"));
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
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
            record(c, panel.vault.origin(), "offline", now, now);
            return;
        }
        if (now - p.getLong("channelChecked", 0) >= 300_000) {
            channel(panel);
            p.edit().putLong("channelChecked", now).apply();
        }
        String origin = panel.vault.origin();
        String state;
        try {
            JSONObject proof = probe(panel, origin);
            if (!origin.equals(panel.vault.origin())) return;
            state = panel.adopt(origin, proof) ? "up" : "rebind";
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception failure) {
            state = panel.hasInternet() ? "down" : "offline";
        }
        record(c, origin, state, now, System.currentTimeMillis());
    }

    static void reachable(Context c, String origin) {
        long now = System.currentTimeMillis();
        record(c, origin, "up", now, now);
    }

    private static final Object observations = new Object();

    static void record(Context c, String origin, String state, long started, long now) {
        synchronized (observations) {
            if (!origin.equals(Panel.get(c).vault.origin())) return;
            SharedPreferences p = prefs(c);
            boolean same = origin.equals(p.getString("origin", ""));
            if (same
                    && p.getLong("success", 0) > started
                    && p.getLong("success", 0) <= now
                    && "down".equals(state)) return;
            long last = p.getLong("lastFailure", 0);
            int count = 0;
            if ("down".equals(state)) {
                if (same && now >= last && now - last <= MAX_GAP) count = p.getInt("failures", 0);
                if (count == 0 || now - last >= SPACING) {
                    count = Math.min(count + 1, REQUIRED_FAILURES);
                    last = now;
                }
                if (count < REQUIRED_FAILURES) {
                    state = same && "up".equals(p.getString("status", "")) ? "up" : "checking";
                    confirmLater(c, count);
                }
            }
            SharedPreferences.Editor change =
                    p.edit()
                            .putString("origin", origin)
                            .putString("status", state)
                            .putInt("failures", count)
                            .putLong("lastFailure", count == 0 ? 0 : last)
                            .putLong("checked", now);
            if (count == 0) change.putLong("success", "up".equals(state) ? now : 0);
            else if (!same) change.remove("success");
            change.apply();
            try {
                notifyState(c, origin, state, p);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("VakaVPN", "Служба уведомлений недоступна");
            }
        }
    }

    private static void notifyState(Context c, String origin, String state, SharedPreferences p) {
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        if ("down".equals(state)) {
            if (origin.equals(p.getString("notified", ""))) return;
            manager.createNotificationChannel(
                    new NotificationChannel(
                            CHANNEL,
                            "Доступность панели управления",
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
        } else if (p.contains("notified")) {
            manager.cancel(NOTICE);
            p.edit().remove("notified").apply();
        }
    }
}
