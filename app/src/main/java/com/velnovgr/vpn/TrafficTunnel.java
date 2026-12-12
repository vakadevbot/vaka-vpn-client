package com.velnovgr.vpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;

/** The VPN service retains the TUN descriptor while the protected transport reconnects. */
final class TrafficTunnel implements AutoCloseable {
    private final VpnService service;
    volatile long[] sample;
    private ParcelFileDescriptor tun;
    private LocalServerSocket server;
    private Process child;
    private ExecutorService calls;
    private BufferedReader replies;
    private final ExecutorService responses = Executors.newSingleThreadExecutor();

    TrafficTunnel(VpnService service) {
        this.service = service;
    }

    static JSONObject settings(Context c) throws Exception {
        return settings(c, Panel.get(c).state().optJSONObject("profile"));
    }

    static JSONObject settings(Context c, JSONObject profile) throws Exception {
        SharedPreferences store = c.getSharedPreferences("traffic", Context.MODE_PRIVATE);
        JSONObject local = new JSONObject(store.getString("rules", "{}"));
        boolean custom = store.getBoolean("custom_rules", hasLocalRules(local));
        boolean kill = store.getBoolean("kill_switch", local.optBoolean("kill_switch"));
        String linked = store.getString("linked_template", null);
        if (profile != null && !"edit".equals(profile.optString("traffic_access", "edit"))) {
            custom = false;
            linked = null;
            local = new JSONObject();
        }
        if (profile != null && (linked != null || (!custom && !profile.isNull("default_traffic_preset")))) {
            String id = linked == null ? profile.getString("default_traffic_preset") : linked;
            JSONArray presets = profile.optJSONArray(store.getBoolean("linked_personal", false) && linked != null
                    ? "personal_templates" : "traffic_presets");
            for (int i = 0; presets != null && i < presets.length(); i++) {
                JSONObject preset = presets.getJSONObject(i);
                if (id.equals(preset.optString("id"))) {
                    return new JSONObject(preset.toString()).put("split", true).put("kill_switch", kill);
                }
            }
        }
        return local.put("kill_switch", kill);
    }

    static boolean matches(JSONObject policy, JSONArray templates) {
        if (!policy.optBoolean("split") || policy.isNull("id")) return false;
        for (int i = 0; templates != null && i < templates.length(); i++) {
            JSONObject item = templates.optJSONObject(i);
            if (item == null || !item.optString("id").equals(policy.optString("id"))) continue;
            for (String key : new String[]{"sites", "android_apps", "windows_apps"}) {
                for (boolean vpn : new boolean[]{false, true}) {
                    if (!rules(item, key, vpn).equals(rules(policy, key, vpn))) return false;
                }
            }
            return true;
        }
        return false;
    }

    private static java.util.Set<String> rules(JSONObject policy, String key, boolean vpn) {
        var values = new java.util.HashSet<String>();
        boolean via = "vpn".equals(policy.optString(key.equals("sites") ? "site_action" : "app_action"));
        for (String field : new String[]{key, "vpn_" + key}) {
            if ((field.equals(key) ? via : true) != vpn) continue;
            JSONArray items = policy.optJSONArray(field);
            for (int i = 0; items != null && i < items.length(); i++) values.add(items.optString(i));
        }
        return values;
    }

    static void link(SharedPreferences.Editor editor, JSONObject policy, JSONArray presets, JSONArray personal) {
        boolean builtin = matches(policy, presets);
        boolean cloud = !builtin && matches(policy, personal);
        editor.putString("linked_template", builtin || cloud ? policy.optString("id") : null)
                .putBoolean("linked_personal", cloud);
    }

    static void migrate(Context context, JSONObject old) throws Exception {
        var store = context.getSharedPreferences("traffic", Context.MODE_PRIVATE);
        if (old == null || store.contains("linked_personal") || !store.contains("rules")) return;
        var editor = store.edit();
        link(editor, new JSONObject(store.getString("rules", "{}")), old.optJSONArray("traffic_presets"),
                old.optJSONArray("personal_templates"));
        editor.apply();
    }

    private static boolean hasLocalRules(JSONObject policy) {
        // Older versions saved the Kill Switch in the same object as the split rules.
        if (policy.has("id") || policy.has("split")) return true;
        for (String key : new String[] {"sites", "vpn_sites", "android_apps", "vpn_android_apps",
                "windows_apps", "vpn_windows_apps"}) {
            if (policy.has(key)) return true;
        }
        return false;
    }

    static boolean enabled(JSONObject settings) {
        return settings.optBoolean("split") || settings.optBoolean("kill_switch");
    }

    boolean active() {
        return child != null && child.isAlive() && tun != null;
    }

    private String core() {
        return new File(service.getApplicationInfo().nativeLibraryDir, "libvaka_traffic.so")
                .getPath();
    }

    record ProbeReport(String text, boolean verifiedHttps) {}

    static ProbeReport probe(Context context, String protocol, String config, java.util.function.Consumer<String> progress) throws Exception {
        File engine = new File(context.getApplicationInfo().nativeLibraryDir, "libvaka_traffic.so");
        Process process = new ProcessBuilder(engine.toString(), "--probe")
                .redirectError(new File("/dev/null")).start();
        FutureTask<String> report = new FutureTask<>(() -> {
            String result = null;
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = lines.readLine()) != null) {
                    if (progress != null && line.startsWith("VAKA_STAGE/1 ") && line.length() <= 4096) {
                        var text = parseProbeReport(line.substring("VAKA_STAGE/1 ".length())).text();
                        progress.accept("Проверяем…" + text.substring(text.indexOf("\n\n")));
                    }
                    if (line.startsWith(PROBE_PREFIX) && line.length() <= 4096)
                        result = line.substring(PROBE_PREFIX.length());
                }
            }
            return result;
        });
        new Thread(report, "vpn-probe-output").start();
        try {
            try (OutputStream out = process.getOutputStream()) {
                out.write(new JSONObject().put("protocol", protocol).put("config", config)
                        .toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!process.waitFor(25, TimeUnit.SECONDS))
                return new ProbeReport("Истекло время проверки туннеля", false);
            if (process.exitValue() != 0)
                return new ProbeReport("Не удалось запустить проверочный туннель", false);
            try {
                return parseProbeReport(report.get(1, TimeUnit.SECONDS));
            } catch (org.json.JSONException | IOException | ExecutionException | TimeoutException invalid) {
                return new ProbeReport("Не удалось получить результат проверки туннеля", false);
            }
        } finally {
            process.destroyForcibly();
        }
    }

    private static final String PROBE_PREFIX = "VAKA_PROBE/1 ";

    private static String probeMark(String stage) throws IOException {
        return switch (stage) {
            case "ok" -> "✓";
            case "failed" -> "×";
            case "skipped" -> "—";
            case "pending" -> "◌";
            default -> throw new IOException("Некорректный результат проверки");
        };
    }

    static ProbeReport parseProbeReport(String json) throws org.json.JSONException, IOException {
        if (json == null) throw new IOException("Нет отчёта о проверке");
        JSONArray targets = new JSONObject(json).getJSONArray("targets");
        if (targets.length() != 3) throw new IOException("Неполный отчёт о проверке");
        boolean tunnelPassedData = false, verifiedHttps = false;
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < targets.length(); i++) {
            JSONObject target = targets.getJSONObject(i);
            String tcp = target.getString("tcp");
            tunnelPassedData |= "ok".equals(tcp);
            rows.append("\n\n").append(target.getString("name"))
                    .append("\nTCP ").append(probeMark(tcp))
                    .append(" · TLS ").append(probeMark(target.getString("tls")))
                    .append(" · HTTPS ").append(probeMark(target.getString("https")));
            int status = target.optInt("status", 0);
            verifiedHttps |= "ok".equals(tcp) && "ok".equals(target.optString("tls"))
                    && "ok".equals(target.optString("https")) && status == 200;
            if (status > 0) rows.append(" (").append(status).append(")");
        }
        String summary = tunnelPassedData ? "Туннель передал данные"
                : "Ни одно TCP-соединение не установлено. Handshake отдельно не измерен";
        return new ProbeReport(summary + rows, verifiedHttps);
    }

    static void validate(Context context, String policy) throws Exception {
        Process process =
                new ProcessBuilder(
                                new File(
                                                context.getApplicationInfo().nativeLibraryDir,
                                                "libvaka_traffic.so")
                                        .toString(),
                                "--validate")
                        .start();
        try {
            try (OutputStream out = process.getOutputStream()) {
                out.write(policy.getBytes(StandardCharsets.UTF_8));
            }
            if (!process.waitFor(4, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("Недопустимые правила");
        } finally {
            process.destroyForcibly();
        }
    }

    void apply(String nativeConfig, String protocol, JSONObject policy) throws Exception {
        if (tun == null) {
            tun =
                    service.new Builder()
                            .setSession("VakaVPN")
                            .setMtu(1280)
                            .addAddress("198.18.0.1", 30)
                            .addAddress("fdfe:dcba:9876::1", 126)
                            .addDnsServer("198.18.0.2")
                            .addDnsServer("fdfe:dcba:9876::2")
                            .addRoute("0.0.0.0", 0)
                            .addRoute("::", 0)
                            .establish();
            if (tun == null) throw new IOException("Android не создал VPN-интерфейс");
        }
        if (server == null) {
            String name = "vakavpn-" + UUID.randomUUID();
            LocalServerSocket socket = new LocalServerSocket(name);
            server = socket;
            calls = Executors.newCachedThreadPool();
            ExecutorService pool = calls;
            pool.execute(
                    () -> {
                        try {
                            while (!pool.isShutdown()) {
                                LocalSocket c = socket.accept();
                                try {
                                    pool.execute(() -> serve(c));
                                } catch (RejectedExecutionException e) {
                                    c.close();
                                }
                            }
                        } catch (IOException ignored) {
                        }
                    });
        }
        if (child == null || !child.isAlive()) {
            ProcessBuilder pb =
                    new ProcessBuilder(
                            core(),
                            server.getLocalSocketAddress().getName(),
                            service.getFilesDir().toString());
            pb.redirectError(new File("/dev/null"));
            child = pb.start();
            replies =
                    new BufferedReader(
                            new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
        }
        org.json.JSONArray dns = new org.json.JSONArray();
        var network = Panel.get(service).network(false);
        var lp = service.getSystemService(ConnectivityManager.class).getLinkProperties(network);
        if (lp != null) for (var ip : lp.getDnsServers()) dns.put(ip.getHostAddress());
        JSONObject req =
                new JSONObject()
                        .put("physical_dns", dns)
                        .put("protocol", protocol)
                        .put("config", nativeConfig)
                        .put("policy", policy);
        OutputStream out = child.getOutputStream();
        out.write((req + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        if (!awaitReply()) throw new IOException("Движок не применил правила трафика");
    }

    boolean available() {
        try {
            if (!active()) return false;
            child.getOutputStream().write("probe\n".getBytes(StandardCharsets.US_ASCII));
            child.getOutputStream().flush();
            return awaitReply();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean awaitReply() throws Exception {
        BufferedReader reader = replies;
        Future<Boolean> answer =
                responses.submit(
                        () -> {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.startsWith("BYTES ")) {
                                    String[] bytes = line.split(" ");
                                    if (bytes.length == 3)
                                        sample =
                                                new long[] {
                                                    Long.parseLong(bytes[1]),
                                                    Long.parseLong(bytes[2]),
                                                    android.os.SystemClock.elapsedRealtime()
                                                };
                                }
                                if ("READY".equals(line)) return true;
                                if ("FAILED".equals(line)) return false;
                            }
                            return false;
                        });
        try {
            return answer.get(12, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            child.destroyForcibly();
            throw new IOException("Движок трафика не ответил", e);
        }
    }

    private static InetSocketAddress endpoint(String s) throws Exception {
        URI uri = new URI("udp://" + s);
        return new InetSocketAddress(InetAddress.getByName(uri.getHost()), uri.getPort());
    }

    private void serve(LocalSocket c) {
        try (c) {
            if (c.getPeerCredentials().getUid() != android.os.Process.myUid()) return;
            c.setSoTimeout(3000);
            BufferedReader in =
                    new BufferedReader(
                            new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            OutputStream out = c.getOutputStream();
            if ("tun".equals(line)) {
                ParcelFileDescriptor owner = tun;
                if (owner != null) {
                    c.setFileDescriptorsForSend(new FileDescriptor[] {owner.getFileDescriptor()});
                    out.write(1);
                    out.flush();
                }
            } else if ("protect".equals(line)) {
                FileDescriptor[] fds = c.getAncillaryFileDescriptors();
                boolean ok = false;
                if (fds != null)
                    for (FileDescriptor fd : fds) {
                        try (ParcelFileDescriptor dup = ParcelFileDescriptor.dup(fd)) {
                            if (fds.length == 1) ok = service.protect(dup.getFd());
                        } finally {
                            Os.close(fd);
                        }
                    }
                out.write(ok ? 1 : 0);
            } else if (line != null && (line.startsWith("owner ") || line.startsWith("package "))) {
                String[] parts = line.split(" ");
                String result = "";
                int uid = -1;
                if (parts.length == 2 && parts[0].equals("package"))
                    uid = Integer.parseInt(parts[1]);
                if (parts.length == 4) {
                    if (Build.VERSION.SDK_INT < 29) result = "LEGACY";
                    else
                        uid =
                                service.getSystemService(ConnectivityManager.class)
                                        .getConnectionOwnerUid(
                                                "tcp".equalsIgnoreCase(parts[1])
                                                        ? OsConstants.IPPROTO_TCP
                                                        : OsConstants.IPPROTO_UDP,
                                                endpoint(parts[2]),
                                                endpoint(parts[3]));
                }
                if (uid >= 0) {
                    String[] packages = service.getPackageManager().getPackagesForUid(uid);
                    if (packages != null && packages.length == 1) result = packages[0];
                }
                out.write((result + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void close() {
        if (child != null) {
            child.destroyForcibly();
            child = null;
        }
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        if (calls != null) calls.shutdownNow();
        responses.shutdownNow();
        try {
            if (tun != null) tun.close();
        } catch (IOException ignored) {
        }
        tun = null;
    }
}
