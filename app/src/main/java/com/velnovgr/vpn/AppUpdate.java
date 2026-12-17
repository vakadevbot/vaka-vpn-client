package com.velnovgr.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.VpnService;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Only verified self-updates enter a system-owned installer session. */
public final class AppUpdate extends BroadcastReceiver {
    static final ExecutorService worker = Executors.newSingleThreadExecutor();
    static volatile boolean downloading;
    static volatile int progress = -1;
    static volatile String status = "";
    static volatile Intent confirmation;
    static volatile MainActivity foreground;
    private static final String RESULT = "com.velnovgr.vpn.INSTALL_RESULT";
    private static final String STORE = "app-updates";

    static boolean pending(Context c) {
        int id = c.getSharedPreferences(STORE, 0).getInt("session", -1);
        return id >= 0 && c.getPackageManager().getPackageInstaller().getSessionInfo(id) != null;
    }

    static boolean awaitsConfirmation(Context c) {
        return c.getSharedPreferences(STORE, 0).getBoolean("awaiting", false) && pending(c);
    }

    static boolean awaitingOlder(Context c, Updates.Release release) {
        return release != null && awaitsConfirmation(c)
                && !release.tag().equals(c.getSharedPreferences(STORE, 0).getString("target", null));
    }

    static void continueInstallation(MainActivity activity, Updates.Release release) {
        String target = activity.getSharedPreferences(STORE, 0).getString("target", null);
        if (confirmation != null && release.tag().equals(target)) {
            activity.startActivity(confirmation);
            return;
        }
        // Android can reclaim this process while its permission prompt is open.
        // On an explicit retry, replace only our own pending update session.
        if (awaitsConfirmation(activity)) {
            var prefs = activity.getSharedPreferences(STORE, 0);
            try {
                activity.getPackageManager()
                        .getPackageInstaller()
                        .abandonSession(prefs.getInt("session", -1));
            } catch (RuntimeException error) {
                failed(
                        activity,
                        release.tag(),
                        "Повтор установки",
                        error.getClass().getSimpleName() + ": " + error.getMessage());
                return;
            }
            confirmation = null;
            prefs.edit().remove("session").remove("awaiting").commit();
        }
        start(activity, release);
    }

    static boolean vpnRequested(Context c) {
        return c.getSharedPreferences(STORE, 0).getBoolean("vpnIntent", false);
    }

    static void enableVpn(Context c, boolean enable) {
        c.getSharedPreferences(STORE, 0)
                .edit()
                .putBoolean("vpnIntent", enable)
                .remove("resume")
                .commit();
    }

    static boolean resumeVpn(Context c) {
        var prefs = c.getSharedPreferences(STORE, 0);
        if (!prefs.getBoolean("resume", false) || !vpnRequested(c)) return false;
        try {
            if (VpnService.prepare(c) != null
                    || Panel.get(c).state().optJSONObject("profile") == null) return false;
            c.startForegroundService(new Intent(c, TunnelService.class).setAction("start"));
            return true;
        } catch (Exception ignored) {
            /* Retry when the app is visible. */
            return false;
        }
    }

    static synchronized void start(Context context, Updates.Release release) {
        Context c = context.getApplicationContext();
        if (downloading || pending(c) || !c.getPackageManager().canRequestPackageInstalls()) return;
        try {
            context.getSharedPreferences(STORE, 0)
                    .edit()
                    .putString("installerBinding", Panel.get(c).state().optString("challenge"))
                    .apply();
        } catch (Exception ignored) {
            context.getSharedPreferences(STORE, 0).edit().putString("installerBinding", "").apply();
        }
        downloading = true;
        progress = -1;
        status = "Загрузка…";
        worker.execute(
                () -> {
                    String stage = "Загрузка и проверка APK";
                    int sessionId = -1;
                    var installer = c.getPackageManager().getPackageInstaller();
                    try {
                        File apk = Updates.download(c, release, percent -> progress = percent);
                        stage = "Подготовка установки";
                        status = "Установка…";
                        var params =
                                new PackageInstaller.SessionParams(
                                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                        params.setAppPackageName(c.getPackageName());
                        if (Build.VERSION.SDK_INT >= 31)
                            params.setRequireUserAction(
                                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                        sessionId = installer.createSession(params);
                        try (var session = installer.openSession(sessionId)) {
                            try (var input = new FileInputStream(apk);
                                    OutputStream out =
                                            session.openWrite("base.apk", 0, apk.length())) {
                                byte[] buffer = new byte[65536];
                                int count;
                                while ((count = input.read(buffer)) != -1)
                                    out.write(buffer, 0, count);
                                session.fsync(out);
                            }
                            var result = new Intent(c, AppUpdate.class).setAction(RESULT);
                            int flags =
                                    PendingIntent.FLAG_UPDATE_CURRENT
                                            | (Build.VERSION.SDK_INT >= 31
                                                    ? PendingIntent.FLAG_MUTABLE
                                                    : 0);
                            var reply = PendingIntent.getBroadcast(c, sessionId, result, flags);
                            c.getSharedPreferences(STORE, 0)
                                    .edit()
                                    .remove("awaiting")
                                    .putString("target", release.tag())
                                    .putInt("session", sessionId)
                                    .commit();
                            stage = "Передача установщику";
                            session.commit(reply.getIntentSender());
                        }
                    } catch (Exception error) {
                        if (sessionId >= 0) {
                            try {
                                installer.abandonSession(sessionId);
                            } catch (RuntimeException ignored) {
                            }
                        }
                        failed(
                                c,
                                release.tag(),
                                stage,
                                error.getClass().getSimpleName()
                                        + ": "
                                        + String.valueOf(error.getMessage()));
                    } finally {
                        downloading = false;
                    }
                });
    }

    private static void failed(Context c, String target, String stage, String reason) {
        // A redirected HTTP exception can contain a signed URL. Keep diagnostics free of
        // credentials.
        String clean =
                reason.replaceAll("(?i)https?://[^\\s]+", "[URL]").replaceAll("[\r\n]+", " ");
        if (clean.length() > 480) clean = clean.substring(0, 480);
        boolean vpn = TunnelService.running;
        var cm = c.getSystemService(android.net.ConnectivityManager.class);
        var net = cm.getNetworkCapabilities(cm.getActiveNetwork());
        vpn |= net != null && net.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
        status = stage + " · " + clean;
        ClientJournal.add(
                c,
                "Обновление "
                        + BuildConfig.VERSION_NAME
                        + " → "
                        + target
                        + " · "
                        + status
                        + " · VPN "
                        + (vpn ? "включён" : "выключен"));
        try {
            var identity = Panel.get(c).state();
            if (identity.has("secret")
                    && identity.optString("challenge")
                            .equals(
                                    c.getSharedPreferences(STORE, 0)
                                            .getString("installerBinding", "")))
                ClientFeedback.enqueue(
                        c,
                        identity.getString("challenge"),
                        "update-errors",
                        new org.json.JSONObject()
                                .put("event", java.util.UUID.randomUUID().toString())
                                .put("platform", "android")
                                .put("version", BuildConfig.VERSION_NAME)
                                .put("target", target)
                                .put("stage", stage)
                                .put("reason", clean)
                                .put("vpn", vpn)
                                .put("occurred", System.currentTimeMillis() / 1000));
        } catch (Exception ignored) {
            /* Unbound installations retain their local log. */
        }
        ClientErrors.report(c, "Не удалось обновить VakaVPN. " + status);
    }

    static void checkInBackground(Context c) {
        if (downloading || pending(c) || !c.getPackageManager().canRequestPackageInstalls()) return;
        var prefs = c.getSharedPreferences(STORE, 0);
        long now = System.currentTimeMillis();
        if (now - prefs.getLong("checked", 0) < 4 * 3600_000L) return;
        prefs.edit().putLong("checked", now).apply();
        try {
            var release = Updates.latest(Updates::open);
            if (release != null) start(c, release);
        } catch (Exception ignored) {
            /* The next scheduled check retries. */
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        var prefs = c.getSharedPreferences(STORE, 0);
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            prefs.edit()
                    .remove("session")
                    .remove("awaiting")
                    .putBoolean("resume", prefs.getBoolean("vpnIntent", false))
                    .commit();
            Updates.installed(c);
            resumeVpn(c);
            return;
        }
        if (!RESULT.equals(intent.getAction())
                || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2)
                        != prefs.getInt("session", -1)) return;
        int code =
                intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        var notifications = c.getSystemService(NotificationManager.class);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent prompt = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (prompt == null) return;
            prefs.edit().putBoolean("awaiting", true).commit();
            confirmation = prompt;
            status = "Подтвердите установку";
            if (foreground != null) {
                foreground.startActivity(prompt);
                return;
            }
            notifications.createNotificationChannel(
                    new NotificationChannel(
                            "updates", "Обновления", NotificationManager.IMPORTANCE_DEFAULT));
            var action =
                    PendingIntent.getActivity(
                            c,
                            23,
                            prompt,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            notifications.notify(
                    23,
                    new Notification.Builder(c, "updates")
                            .setSmallIcon(android.R.drawable.stat_sys_download_done)
                            .setContentTitle("Обновление VakaVPN")
                            .setContentText(status)
                            .setContentIntent(action)
                            .setAutoCancel(true)
                            .build());
        } else {
            prefs.edit().remove("session").remove("awaiting").commit();
            confirmation = null;
            notifications.cancel(23);
            status =
                    code == PackageInstaller.STATUS_SUCCESS
                            ? "Обновление установлено"
                            : "Установка не завершена";
            if (code == PackageInstaller.STATUS_SUCCESS) Updates.installed(c);
            else
                failed(
                        c,
                        prefs.getString("target", "?"),
                        "Установщик Android",
                        "Код "
                                + code
                                + " · "
                                + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        }
    }
}
