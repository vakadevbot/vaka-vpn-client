package com.velnovgr.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.Context;
import android.net.Network;
import android.net.VpnService;
import android.os.IBinder;
import android.os.SystemClock;

import com.velnovgr.vpn.api.VpnEngine;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class TunnelService extends VpnService {
    private static final String CHANNEL = "tunnel";
    static volatile boolean running, splitEngine, internetFailed;
    private static volatile TunnelService activeService;
    private static volatile Thread probeThread;

    static boolean allowsProbe() {
        return !running || Thread.currentThread() == probeThread;
    }

    static void checkWithPause(String binding, long id, java.util.function.Consumer<String> progress,
            java.util.function.Consumer<Panel.ProbeResult> complete) {
        TunnelService service = activeService;
        if (service == null || !running || service.stopping) {
            complete.accept(new Panel.ProbeResult("Состояние VPN изменилось. Повторите проверку.", null));
            return;
        }
        worker.execute(() -> complete.accept(service.pausedProbe(binding, id, progress)));
    }

    private Panel.ProbeResult pausedProbe(String binding, long id, java.util.function.Consumer<String> progress) {
        boolean paused = false;
        try {
            if (stopping || this != activeService || !binding.equals(panel.state().optString("challenge")))
                return new Panel.ProbeResult("Подключение изменилось.", null);
            paused = true;
            show("Проверка подключения · VPN временно отключён");
            if (traffic != null) {
                traffic.close();
                traffic = null;
                splitEngine = false;
            }
            if (engine.active()) engine.disconnect();
            long until = SystemClock.elapsedRealtime() + 5000;
            while (!stopping && panel.physicalNetwork() == 0 && SystemClock.elapsedRealtime() < until)
                Thread.sleep(100);
            if (id == 0 && !stopping && !engineActive() && panel.network(true) == null) {
                boolean online = checkInternet(null);
                return new Panel.ProbeResult(online
                        ? "Без VPN интернет работает. Попробуйте другое подключение."
                        : "Нет интернета даже без VPN. Проверьте подключение к сети.", null);
            }
            if (stopping || panel.physicalNetwork() == 0 || engineActive())
                return new Panel.ProbeResult("Не удалось перейти на обычную сеть.", null);
            probeThread = Thread.currentThread();
            var path = new Panel.ProbePath(binding, id, panel.physicalNetwork());
            panel.probeHistory.start(path, SystemClock.elapsedRealtime(), true);
            return panel.probeConnection(path, () -> !stopping && activeService == this, progress);
        } catch (Exception failure) {
            return new Panel.ProbeResult("Проверка не завершена. Проверьте доступ к сети.", null);
        } finally {
            probeThread = null;
            if (paused && !stopping && this == activeService) {
                applied = "";
                verifiedConnection = 0;
                verifiedRoute = "";
                nextCheck = 0;
                show("Восстанавливаем VPN…");
                check();
            }
        }
    }
    static volatile String activeEndpoint = "", verifiedRoute = "";
    private long nextCheck, episodeStarted;
    static volatile String speed = "";

    record Counters(long connection, long since, long received, long sent) {}

    static volatile Counters counters;
    private long[] lastSample;
    private long lastConnection, nextSample;
    private long[] reportBase;

    private void measure(long now) {
        try {
            if (connectedSince == 0 || verifiedConnection == 0) {
                speed = "";
                counters = null;
                lastSample = reportBase = null;
                return;
            }
            if (now < nextSample) return;
            nextSample = now + 2000;
            long[] bytes = traffic != null ? traffic.sample : engine.transferBytes();
            if (bytes == null) {
                counters = null;
                speed = "";
                return;
            }
            counters = new Counters(verifiedConnection, connectedSince, bytes[0], bytes[1]);
            long[] current = {bytes[0], bytes[1], bytes.length == 3 ? bytes[2] : now};
            if (lastSample != null && current[2] == lastSample[2]) return;
            if (lastConnection != verifiedConnection
                    || lastSample == null
                    || current[0] < lastSample[0]
                    || current[1] < lastSample[1]
                    || current[2] <= lastSample[2]) {
                speed = "";
                lastConnection = verifiedConnection;
                lastSample = reportBase = current;
                return;
            }
            long rx = rate(current, lastSample, 0), tx = rate(current, lastSample, 1);
            speed =
                    String.format(
                            java.util.Locale.getDefault(),
                            "↓ %.2f   ↑ %.2f Мбит/с",
                            rx / 1e6,
                            tx / 1e6);
            lastSample = current;
            if (current[2] - reportBase[2] >= 60_000) {
                JSONObject profile = panel.state().optJSONObject("profile");
                if (profile != null && profile.optLong("connection") == verifiedConnection)
                    ClientFeedback.enqueue(
                            this,
                            profile.getString("challenge"),
                            "throughput",
                            new JSONObject()
                                    .put("connection", verifiedConnection)
                                    .put("context", profile.opt("diagnosticContext"))
                                    .put("occurred", System.currentTimeMillis() / 1000)
                                    .put("download_bps", rate(current, reportBase, 0))
                                    .put("upload_bps", rate(current, reportBase, 1)));
                reportBase = current;
            }
        } catch (Exception ignored) {
            speed = "";
            counters = null;
            lastSample = reportBase = null;
        }
    }

    private static long rate(long[] now, long[] earlier, int index) {
        return Math.round((now[index] - earlier[index]) * 8000.0 / (now[2] - earlier[2]));
    }

    private int attempts;
    private boolean reported, wasConnected;
    private String checkedRoute = "";

    static String routeKey(JSONObject profile) {
        return profile.optLong("connection")
                + "/"
                + profile.optString("protocol")
                + "/"
                + profile.optString("route")
                + "/"
                + profile.optString("routeRevision");
    }

    static volatile long connectedSince, verifiedConnection, appliedConnection;
    static volatile boolean foregroundPolling;
    static volatile String issue;
    static volatile String status = "Отключено";
    private static final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor();
    private java.util.concurrent.ScheduledFuture<?> task;
    private Panel panel;
    private VpnEngine engine;
    private String applied = "", appliedPolicy = "";
    private TrafficTunnel traffic;
    private int index, failures;
    private long refreshed, lastHealthCheck;
    private final java.util.concurrent.ExecutorService profileWorker =
            Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean syncing =
            new java.util.concurrent.atomic.AtomicBoolean();

    private volatile boolean stopping;
    private static final String[] CHECKS = {
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://cp.cloudflare.com/generate_204"
    };

    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    @Override
    public void onRevoke() {
        AppUpdate.enableVpn(this, false);
        stopTunnel();
        stopSelf();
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
        ClientJournal.add(this, message);
        getSystemService(NotificationManager.class).notify(1, notification(message));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? null : intent.getAction();
        if ("stop".equals(action) || (intent == null && !AppUpdate.vpnRequested(this))) {
            AppUpdate.enableVpn(this, false);
            stopTunnel();
            stopSelf();
            return START_NOT_STICKY;
        }
        if ("reload".equals(action)) {
            if (running)
                worker.execute(
                        () -> {
                            nextCheck = 0;
                            check();
                        });
            else stopSelf();
            return running ? START_STICKY : START_NOT_STICKY;
        }
        if (!running) {
            AppUpdate.enableVpn(this, true);
            activeService = this;
            running = true;
            issue = null;
            status = "Подключаемся…";
            startForeground(1, notification(status));
            task = worker.scheduleWithFixedDelay(this::check, 0, 1, TimeUnit.SECONDS);
        }
        return START_STICKY;
    }

    private boolean engineActive() {
        return traffic == null ? engine.active() : traffic.active();
    }

    private boolean hasInternet() {
        if (traffic != null) return traffic.available();
        Network vpn = panel.network(true);
        if (vpn == null || !engineActive()) return false;
        return checkInternet(vpn);
    }

    // A null network deliberately follows the system route, never bypassing a VPN.
    static boolean checkInternet(Network vpn) {
        for (String probe : CHECKS) {
            HttpURLConnection c = null;
            try {
                c = Panel.open(vpn, probe);
                c.setConnectTimeout(2500);
                c.setReadTimeout(2500);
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
            long tick = SystemClock.elapsedRealtime();
            measure(tick);
            if (tick < nextCheck) return;
            nextCheck = tick + 1000;
            if (android.net.VpnService.prepare(this) != null) {
                AppUpdate.enableVpn(this, false);
                stopSelf();
                return;
            }
            if (!applied.isEmpty() && !engineActive()) {
                applied = "";
                activeEndpoint = "";
                show("Туннель прерван · переподключаемся");
            }
            JSONObject profile = panel.state().optJSONObject("profile");
            long now = SystemClock.elapsedRealtime();
            if (now - lastHealthCheck >= 60_000 || lastHealthCheck == 0) {
                lastHealthCheck = now;
                BackendHealth.worker.execute(
                        () -> BackendHealth.check(getApplicationContext(), false));
            }
            if (profile == null) {
                AppUpdate.enableVpn(this, false);
                stopSelf();
                return;
            }
            if (!foregroundPolling
                    && !applied.isEmpty()
                    && (refreshed == 0 || now - refreshed >= 30_000)) {
                refreshed = now;
                if (syncing.compareAndSet(false, true))
                    profileWorker.execute(
                            () -> {
                                try {
                                    panel.refresh();
                                } catch (Panel.Denied revoked) {
                                    if (!stopping) {
                                        AppUpdate.enableVpn(this, false);
                                        stopSelf();
                                    }
                                } catch (Exception unavailable) {
                                    // The data plane continues with the last verified local
                                    // profile.
                                } finally {
                                    syncing.set(false);
                                }
                            });
            }
            if (stopping) return;
            List<String> configs = Panel.configs(profile);
            String currentRoute = routeKey(profile);
            if (!currentRoute.equals(checkedRoute)) {
                internetFailed = false;
                checkedRoute = currentRoute;
                verifiedRoute = "";
                attempts = 0;
                failures = 0;
                reported = false;
                episodeStarted = now;
                wasConnected = false;
            }
            if (episodeStarted == 0) episodeStarted = now;
            int retained = configs.indexOf(applied);
            if (retained >= 0) index = retained;
            else if (index >= configs.size()) index = 0;
            JSONObject policy = TrafficTunnel.settings(this, profile);
            String policyKey = policy.toString();
            if (!configs.get(index).equals(applied) || !appliedPolicy.equals(policyKey)) {
                connectedSince = 0;
                verifiedConnection = 0;
                appliedConnection = 0;
                attempts++;
                if (Panel.proxy(profile.getString("protocol")) || TrafficTunnel.enabled(policy)) {
                    if (traffic == null) traffic = new TrafficTunnel(this);
                    traffic.apply(configs.get(index), profile.getString("protocol"), policy);
                    splitEngine = true;
                    if (engine.active()) engine.disconnect();
                } else {
                    engine.connect(configs.get(index));
                    if (traffic != null) {
                        traffic.close();
                        traffic = null;
                        splitEngine = false;
                    }
                }
                appliedPolicy = policyKey;
                issue = null;
                appliedConnection = profile.optLong("connection");
                applied = configs.get(index);
                activeEndpoint = Panel.endpointWithPort(applied);
                if (!activeEndpoint.isEmpty())
                    ClientJournal.add(this, "VPN · Вход " + activeEndpoint);
                failures = 0;
                show(index == 0 ? "Проверяем основной вход…" : "Проверяем резервный вход…");
            }
            if (hasInternet()) {
                internetFailed = false;
                issue = null;
                verifiedConnection = profile.optLong("connection");
                verifiedRoute = currentRoute;
                wasConnected = true;
                attempts = 0;
                reported = false;
                episodeStarted = 0;
                nextCheck = SystemClock.elapsedRealtime() + 12_000;
                ClientFeedback.flush(this);
                failures = 0;
                show(
                        index == 0
                                ? "Подключено · основной вход"
                                : "Подключено · резервный вход " + index,
                        true);
            } else {
                if (stopping) return;
                failures++;
                if (failures < 2) {
                    if (!wasConnected) show("Проверяем доступ в интернет…");
                    return;
                }
                verifiedConnection = 0;
                verifiedRoute = "";
                internetFailed = true;
                issue = "Нет ответа при проверке интернета через VPN. Повторяем подключение…";
                show("Интернет недоступен · переподключаем VPN");
                maybeReport(profile, wasConnected ? "internet_lost" : "no_internet");
                // Keep the classifier and both default routes alive through a peer outage.
                // Re-applying the next peer swaps its upstream transport in place.
                if (traffic == null) engine.disconnect();
                activeEndpoint = "";
                applied = "";
                index = (index + 1) % configs.size();
                failures = 0;
                nextCheck =
                        SystemClock.elapsedRealtime()
                                + Math.min(30000, Math.max(1, attempts) * 2000L);
            }
        } catch (Exception failure) {
            if (stopping) return;
            issue = "Не удалось запустить или проверить туннель. Повторяем попытку…";
            show("Ошибка подключения · повторяем попытку");
            try {
                JSONObject profile = panel.state().optJSONObject("profile");
                if (profile != null) maybeReport(profile, "tunnel_start");
            } catch (Exception ignored) {
            }
            index++;
            applied = "";
            activeEndpoint = "";
            nextCheck =
                    SystemClock.elapsedRealtime() + Math.min(30000, Math.max(1, attempts) * 2000L);
        }
    }

    private void maybeReport(JSONObject profile, String reason) {
        if (episodeStarted == 0) episodeStarted = SystemClock.elapsedRealtime();
        long elapsed = SystemClock.elapsedRealtime() - episodeStarted;
        if (!reported && (attempts >= 3 || elapsed >= 45_000)) {
            reported = true;
            ClientFeedback.failure(this, profile, reason, attempts, elapsed);
            ClientJournal.add(this, "Не удалось подтвердить соединение");
            ClientErrors.report(
                    this,
                    "Извините, не удалось подключиться. Попыток: "
                            + Math.max(1, attempts)
                            + ". Ожидание: "
                            + elapsed / 1000
                            + " с.");
        }
    }

    static void requestStop(Context context) {
        AppUpdate.enableVpn(context,false);
        TunnelService service = activeService;
        if (service != null) {
            service.stopTunnel();
            service.stopSelf();
        } else context.stopService(new Intent(context,TunnelService.class));
    }

    static boolean applySavedTraffic() throws Exception {
        TunnelService service = activeService;
        if (!running || service == null) return false;
        return worker.submit(() -> {
            if (service != activeService || service.stopping) return false;
            service.nextCheck = 0;
            service.check();
            if (service != activeService || service.stopping) return false;
            if (service.applied.isEmpty() || !service.appliedPolicy.equals(
                    TrafficTunnel.settings(service).toString()))
                throw new java.io.IOException("VPN не подтвердил новые правила");
            return true;
        }).get(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    static void awaitStopped() throws Exception {
        worker.submit(() -> {}).get(12,java.util.concurrent.TimeUnit.SECONDS);
        if (running) throw new java.io.IOException("VPN всё ещё подключён");
    }

    private synchronized void stopTunnel() {
        if (stopping) return;
        stopping = true;
        profileWorker.shutdownNow();
        if (task != null) task.cancel(true);
        connectedSince = 0;
        verifiedConnection = 0;
        if (activeService == this) activeService = null;
        internetFailed = false;
        running = false;
        speed = "";
        status = "Отключено";
        activeEndpoint = "";
        verifiedRoute = "";
        ClientJournal.add(this, status);
        worker.execute(
                () -> {
                    try {
                        if (traffic != null) {
                            traffic.close();
                            traffic = null;
                            splitEngine = false;
                        }
                        engine.disconnect();
                    } catch (Exception ignored) {
                    }
                });
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    @Override
    public void onDestroy() {
        stopTunnel();
        super.onDestroy();
    }
}
