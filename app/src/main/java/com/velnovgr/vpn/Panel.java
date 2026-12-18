package com.velnovgr.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

interface DeviceBindingApi {
    void workspaceAction(String binding, String action, JSONObject arguments) throws Exception;

    JSONObject workspace() throws Exception;
}

final class Panel implements DeviceBindingApi {
    static final class Denied extends IOException {}

    static final class Pending extends IOException {}

    static final class CatalogRefreshed extends IOException {
        CatalogRefreshed() {
            super("Маршруты обновлены. Новый профиль VPN пока недоступен.");
        }
    }

    static final class ProfileStatus extends IOException {
        ProfileStatus(String message) {
            super(message);
        }
    }

    private static Panel instance;
    final Vault vault;
    private final Object profileRequests = new Object();
    volatile long revision;
    private final Context context;
    private final ConnectivityManager networks;

    static synchronized Panel get(Context c) {
        if (instance == null) instance = new Panel(c.getApplicationContext());
        return instance;
    }

    private Panel(Context context) {
        this.context = context;
        vault = new Vault(context);
        networks = context.getSystemService(ConnectivityManager.class);
    }

    static String origin(String value) throws Exception {
        URI u = new URI(value.trim()).parseServerAuthority();
        if (!"https".equalsIgnoreCase(u.getScheme())
                || u.getHost() == null
                || u.getUserInfo() != null
                || (u.getPort() != -1 && (u.getPort() < 1 || u.getPort() > 65535))
                || u.getQuery() != null
                || u.getFragment() != null
                || !(u.getPath().isEmpty() || u.getPath().equals("/")))
            throw new IllegalArgumentException("Укажите HTTPS-адрес без пути");
        return "https://" + u.getRawAuthority().toLowerCase(Locale.ROOT);
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) text.append(String.format(Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }

    synchronized JSONObject state() throws Exception {
        return vault.read();
    }

    synchronized boolean adopt(String target, JSONObject proof) throws Exception {
        if (!target.equals(proof.getString("origin"))
                || !proof.getString("nonce").matches("[a-f0-9]{32}"))
            throw new SecurityException("Ответ относится к другому адресу");
        JSONObject data = state();
        if (!data.has("origin") || target.equals(data.getString("origin"))) return true;
        if (!data.has("key")) return false;
        String message = "vpn-panel-health/v1\n" + target + "\n" + proof.getString("nonce");
        if (!signed(
                data.getString("key"),
                message.getBytes(StandardCharsets.UTF_8),
                proof.getString("signature"))) return false;
        vault.save(data.put("origin", target));
        return true;
    }

    synchronized Uri pair(String name) throws Exception {
        if (name.trim().isEmpty() || name.trim().length() > 100)
            throw new IllegalArgumentException("Введите название устройства");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        String secret = hex(nonce);
        String challenge =
                hex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(secret.getBytes(StandardCharsets.US_ASCII)));
        long now = System.currentTimeMillis() / 1000;
        JSONObject data =
                new JSONObject()
                        .put("name", name.trim())
                        .put("origin", vault.origin())
                        .put("secret", secret)
                        .put("challenge", challenge)
                        .put("created", now);
        vault.save(data);
        return pairUri(data);
    }

    static Uri pairUri(JSONObject data) throws Exception {
        String fragment =
                new Uri.Builder()
                        .appendQueryParameter("pair", data.getString("challenge"))
                        .appendQueryParameter("time", String.valueOf(data.getLong("created")))
                        .appendQueryParameter("platform", "android")
                        .appendQueryParameter("versions", String.join(",", versions()))
                        .appendQueryParameter("flow", "devices")
                        .build()
                        .getEncodedQuery();
        return Uri.parse(data.getString("origin") + "/#" + fragment);
    }

    Network network(boolean vpn) {
        Network active = networks.getActiveNetwork();
        if (matches(active, vpn)) return active;
        for (Network n : networks.getAllNetworks()) if (matches(n, vpn)) return n;
        return null;
    }

    boolean hasInternet() {
        for (Network n : networks.getAllNetworks()) {
            NetworkCapabilities caps = networks.getNetworkCapabilities(n);
            if (caps != null
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                return true;
        }
        return false;
    }

    private boolean matches(Network n, boolean vpn) {
        NetworkCapabilities caps = n == null ? null : networks.getNetworkCapabilities(n);
        return caps != null
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == vpn;
    }

    static HttpURLConnection open(Network net, String address) throws IOException {
        URL url = new URL(address);
        HttpURLConnection c =
                (HttpURLConnection) (net == null ? url.openConnection() : net.openConnection(url));
        c.setConnectTimeout(5000);
        c.setReadTimeout(7000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        return c;
    }

    static byte[] read(InputStream stream, int limit) throws IOException {
        try (InputStream input = stream;
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = input.read(buf)) >= 0) {
                if (out.size() + len > limit) throw new IOException("Слишком большой ответ");
                out.write(buf, 0, len);
            }
            return out.toByteArray();
        }
    }

    record Reply(int status, byte[] body, String accessProof, String retryAfter, String requestId) {
        Reply(int status, byte[] body, String proof, String retry) {
            this(status, body, proof, retry, "");
        }
    }

    interface GetAttempt {
        Reply run(int attempt) throws IOException;
    }

    static Reply retryGet(GetAttempt request, long baseDelayMs)
            throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            long delay = baseDelayMs << attempt;
            try {
                Reply reply = request.run(attempt);
                int status = reply.status();
                if (attempt == 2
                        || status == 503 && hasProfileDetail(reply)
                        || !(status == 408 || status == 429 || status >= 500 && status <= 599))
                    return reply;
                if (reply.retryAfter() != null) {
                    // Let the next polling round handle a longer server-requested cooldown.
                    String seconds = reply.retryAfter().trim();
                    if (!seconds.matches("[0-3]")) return reply;
                    delay = Math.max(delay, Integer.parseInt(seconds) * 1000L);
                }
            } catch (SSLHandshakeException | SSLPeerUnverifiedException e) {
                throw e;
            } catch (IOException e) {
                if (attempt == 2) throw e;
            }
            Thread.sleep(delay);
        }
    }

    private static boolean hasProfileDetail(Reply reply) {
        if (reply.body() == null) return false;
        try {
            JSONObject problem = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            return problem.optJSONObject("catalog") != null
                    || problem.optString("detail").startsWith("Не удалось выдать профиль.");
        } catch (org.json.JSONException ignored) {
            return false;
        }
    }

    Reply get(String address, String bearer, int limit) throws IOException, InterruptedException {
        return request(address, bearer, limit, null, null);
    }

    private Reply request(String address, String bearer, int limit, byte[] payload, String origin)
            throws IOException, InterruptedException {
        return retryGet(
                attempt -> {
                    Network path = null;
                    if (attempt == 1) {
                        Network active = networks.getActiveNetwork();
                        path = network(!matches(active, true));
                    }
                    HttpURLConnection c = open(path, address);
                    long started = android.os.SystemClock.elapsedRealtime();
                    int responseCode = 0;
                    String requestId = "";
                    try {
                        if (bearer != null) {
                            c.setRequestProperty("Authorization", "Bearer " + bearer);
                            c.setReadTimeout(20_000);
                        }
                        if (payload != null) {
                            c.setRequestMethod("POST");
                            c.setRequestProperty("Origin", origin);
                            c.setRequestProperty("Content-Type", "application/json");
                            c.setDoOutput(true);
                            c.setReadTimeout(address.endsWith("/mobile/connection") ? 8_000 : 90_000);
                            c.setFixedLengthStreamingMode(payload.length);
                            try (var out = c.getOutputStream()) {
                                out.write(payload);
                            }
                        }
                        int status = c.getResponseCode();
                        responseCode = status;
                        String id = c.getHeaderField("X-Request-ID");
                        if (id != null && id.matches("[a-zA-Z0-9-]{1,64}"))
                            requestId = " · ID " + id;
                        byte[] body = null;
                        if (status == 200) body = read(c.getInputStream(), limit);
                        else if ((payload != null || status == 503 && bearer != null)
                                && c.getErrorStream() != null)
                            body = read(c.getErrorStream(), limit);
                        return new Reply(
                                status,
                                body,
                                c.getHeaderField("X-Panel-Access-Proof"),
                                c.getHeaderField("Retry-After"), requestId);
                    } finally {
                        c.disconnect();
                        String resource = new java.net.URL(address).getPath();
                        if (resource.matches("/api/(portal/)?[a-zA-Z0-9/_-]{1,100}"))
                            ClientJournal.add(
                                    context,
                                    "API · "
                                            + (payload == null ? "GET " : "POST ")
                                            + resource
                                            + " · "
                                            + (responseCode == 0
                                                    ? "ошибка сети"
                                                    : "HTTP " + responseCode)
                                            + " · "
                                            + (android.os.SystemClock.elapsedRealtime() - started)
                                            + " мс · попытка "
                                            + (attempt + 1)
                                            + requestId);
                    }
                },
                700);
    }

    Reply feedback(String binding, String path, JSONObject body) throws Exception {
        JSONObject data = state();
        String origin = vault.origin();
        if (!binding.equals(data.optString("challenge"))
                || !origin.equals(data.optString("origin")))
            throw new IOException("Привязка изменилась");
        return request(
                origin + "/api/portal/mobile/" + path,
                data.getString("secret"),
                "connection".equals(path) ? 262144 : 8192,
                body.toString().getBytes(StandardCharsets.UTF_8),
                origin);
    }

    record ProbePath(String binding, long connection, long network) {}
    record ProbeResult(String text, JSONObject workspace) {}

    static final class ProbeHistory {
        private final java.util.Map<ProbePath, Long> attempts = new java.util.HashMap<>();
        private final java.util.Map<ProbePath, Long> grants = new java.util.HashMap<>();

        synchronized boolean start(ProbePath path, long elapsed, boolean manual) {
            attempts.entrySet().removeIf(entry -> elapsed - entry.getValue() >= 900_000);
            if (!manual && attempts.containsKey(path)) return false;
            attempts.put(path, elapsed);
            return true;
        }

        synchronized void allow(ProbePath path, long expiry, long now) {
            grants.entrySet().removeIf(entry -> entry.getValue() <= now);
            if (expiry > now) grants.put(path, expiry);
        }

        synchronized boolean granted(ProbePath path, long serverExpiry, long now) {
            return serverExpiry > now && grants.getOrDefault(path, 0L) >= serverExpiry;
        }
    }

    final ProbeHistory probeHistory = new ProbeHistory();

    long physicalNetwork() {
        Network active = networks.getActiveNetwork();
        return matches(active, false) ? active.getNetworkHandle() : 0;
    }

    boolean canUseGrant(String binding, JSONObject row) {
        if (!row.has("probe_expires_at")) return true;
        long network = physicalNetwork();
        return network != 0 && probeHistory.granted(new ProbePath(binding, row.optLong("id"), network),
                row.optLong("probe_expires_at"), System.currentTimeMillis() / 1000);
    }

    ProbeResult probeConnection(ProbePath path, java.util.function.BooleanSupplier wanted) throws Exception {
        return probeConnection(path,wanted,null);
    }

    ProbeResult probeConnection(ProbePath path, java.util.function.BooleanSupplier wanted,
            java.util.function.Consumer<String> progress) throws Exception {
        String binding = path.binding();
        long id = path.connection();
        String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
        Reply reply = feedback(binding, "connections/" + id + "/probe", new JSONObject().put("nonce", nonce));
        if (reply.status() != 200)
            throw new IOException("Панель не выдала профиль проверки (HTTP " + reply.status() + ")");
        JSONObject envelope = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
        String key = envelope.getString("key");
        JSONObject current = state();
        byte[] bytes = Base64.decode(envelope.getString("payload"), Base64.DEFAULT);
        if (!binding.equals(current.optString("challenge")) || !vault.origin().equals(current.optString("origin"))
                || !key.equals(current.optString("key", key)) || !signed(key, bytes, envelope.getString("signature")))
            throw new IOException("Не удалось подтвердить подпись панели");
        JSONObject data = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (!"device-path-probe".equals(data.getString("kind")) || !nonce.equals(data.getString("nonce"))
                || !binding.equals(data.getString("challenge")) || data.getLong("connection") != id)
            throw new IOException("Ответ панели устарел");
        if (!currentProbe(path, wanted)) throw new IOException("Сеть или состояние VPN изменились");
        var report = TrafficTunnel.probe(context, data.getString("protocol"), data.getString("config"), progress);
        String receipt = data.optString("receipt", "");
        if (!report.verifiedHttps() || receipt.isEmpty() || !currentProbe(path, wanted))
            return new ProbeResult(report.text(), null);
        try {
            Reply confirm = feedback(binding, "connections/" + id + "/probe/confirm",
                    new JSONObject().put("receipt", receipt));
            if (confirm.status() != 200)
                return new ProbeResult(report.text() + "\n\nПанель не подтвердила доступ (HTTP " + confirm.status() + ")", null);
            JSONObject grant = new JSONObject(new String(confirm.body(), StandardCharsets.UTF_8));
            long expiry = grant.getLong("expires_at");
            if (!grant.getBoolean("available") || expiry <= System.currentTimeMillis() / 1000
                    || !currentProbe(path, wanted))
                return new ProbeResult(report.text(), null);
            probeHistory.allow(path, expiry, System.currentTimeMillis() / 1000);
            JSONObject view = workspace();
            return new ProbeResult(report.text(), view != null && binding.equals(view.optString("challenge"))
                    && currentProbe(path, wanted) ? view : null);
        } catch (IOException | org.json.JSONException e) {
            return new ProbeResult(report.text() + "\n\nНе удалось подтвердить доступ в панели", null);
        }
    }

    private boolean currentProbe(ProbePath path, java.util.function.BooleanSupplier wanted) throws Exception {
        return wanted.getAsBoolean() && TunnelService.allowsProbe() && path.network() != 0
                && physicalNetwork() == path.network() && path.binding().equals(state().optString("challenge"));
    }

    JSONObject switchPreset(
            String expectedChallenge, long expected, JSONObject preset, String operation)
            throws Exception {
        synchronized (profileRequests) {
            JSONObject data = state();
            String origin = vault.origin();
            JSONObject profile = data.optJSONObject("profile");
            if (!origin.equals(data.optString("origin"))
                    || !expectedChallenge.equals(data.optString("challenge"))
                    || profile == null
                    || profile.optLong("connection") != expected
                    || !profile.optBoolean("can_switch"))
                throw new IOException("Подключение изменилось. Обновите список маршрутов.");
            if (preset == null && !profile.optBoolean("routeUndo"))
                throw new IOException("Для отмены переключения обновите панель управления.");
            byte[] body =
                    new JSONObject()
                            .put("connection", expected)
                            .put("preset", preset == null ? JSONObject.NULL : preset.get("id"))
                            .put(
                                    "parameters",
                                    preset == null ? null : preset.optJSONObject("answers"))
                            .put("undo", preset == null)
                            .put("operation", operation)
                            .toString()
                            .getBytes(StandardCharsets.UTF_8);
            Reply reply =
                    request(
                            origin + "/api/portal/mobile/preset?include_profile=true",
                            data.getString("secret"),
                            262144,
                            body,
                            origin);
            if (reply.status() != 200) {
                String reason = "Не удалось сменить маршрут (HTTP " + reply.status() + ")";
                if (reply.body() != null) {
                    try {
                        Object detail =
                                new JSONObject(new String(reply.body(), StandardCharsets.UTF_8))
                                        .opt("detail");
                        if (detail instanceof String text && !text.trim().isEmpty()) reason = text;
                    } catch (org.json.JSONException ignored) {
                    }
                }
                throw new IOException(reason);
            }
            JSONObject receipt = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            JSONObject envelope = receipt.optJSONObject("profile");
            JSONObject next = envelope == null ? fetchProfile(0) : verifyAndSave(data, envelope, 0);
            if (next.getLong("connection") != receipt.getLong("id"))
                throw new IOException("Подключение изменилось. Обновите список маршрутов.");
            if (preset != null) {
                JSONArray routes = next.getJSONArray("presets");
                for (int i = 0; i < routes.length(); i++) {
                    JSONObject route = routes.getJSONObject(i);
                    if (route.optBoolean("active") && preset.get("id").equals(route.get("id")))
                        return next;
                }
                throw new IOException("Панель не подтвердила выбранный маршрут.");
            }
            return next;
        }
    }

    @Override
    public JSONObject workspace() throws Exception {
        JSONObject data = state();
        if (!data.has("secret") || !vault.origin().equals(data.optString("origin"))) return null;
        Reply r =
                get(
                        vault.origin() + "/api/portal/mobile/workspace?orbita=true&versions=" + String.join(",", versions()),
                        data.getString("secret"),
                        262144);
        if (r.status() == 401 || r.status() == 404) {
            vault.remember(data, null, null);
            return null;
        }
        if (r.status() != 200) throw new IOException("Не удалось загрузить устройства");
        JSONObject view =
                new JSONObject(new String(r.body(), StandardCharsets.UTF_8))
                        .put("challenge", data.getString("challenge"));
        vault.remember(data, view, null);
        RouteReviews.notifyDevice(context, this, view);
        return view;
    }

    static String profileHash(String raw) throws Exception {
        String stable = raw.replaceFirst("\"issued\":[0-9]+", "\"issued\":0");
        return hex(MessageDigest.getInstance("SHA-256").digest(stable.getBytes(StandardCharsets.UTF_8)));
    }

    static void restorePayload(JSONObject envelope, String raw) throws Exception {
        if (envelope.has("payload")) return;
        String fresh = raw.replaceFirst("\"issued\":[0-9]+", "\"issued\":" + envelope.getLong("issued"));
        envelope.put("payload", Base64.encodeToString(fresh.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
    }

    // Only verifyAndSave populates this authenticated, Keystore-encrypted cache.
    // 0.1.42 also stored the exact verified JSON here, without the envelope.
    static JSONObject cachedProfile(JSONObject data, String binding, long id, long now) throws Exception {
        JSONObject cache = data.optJSONObject("profileCache");
        JSONObject previous = data.optJSONObject("profile");
        if (cache == null || previous == null || id <= 0 || !data.has("key")
                || !binding.equals(data.optString("challenge"))) return null;
        String raw = cache.optString(Long.toString(id));
        if (raw.isEmpty()) return null;
        JSONObject candidate = new JSONObject(raw);
        long issued = candidate.optLong("issued");
        if (candidate.optLong("connection") != id || candidate.optInt("version") != 1
                || !binding.equals(candidate.optString("challenge"))
                || issued < now - 86400 || issued > now + 60
                || !previous.optString("traffic_access").equals(candidate.optString("traffic_access")))
            return null;
        return candidate;
    }

    synchronized boolean activateCached(String binding, long id) {
        try {
            JSONObject data = state();
            if (!vault.origin().equals(data.optString("origin"))) return false;
            JSONObject profile = cachedProfile(data, binding, id, System.currentTimeMillis() / 1000);
            if (profile == null) return false;
            configs(profile);
            TrafficTunnel.migrate(context, data.getJSONObject("profile"));
            data.remove("entryNotice");
            vault.save(data.put("profile", profile).put("pendingSelection", id));
            revision++;
            return true;
        } catch (Exception invalidCache) {
            return false;
        }
    }

    synchronized boolean pendingSelection() throws Exception {
        return state().optLong("pendingSelection") > 0;
    }

    boolean selectAndLoad(String binding, JSONObject args, java.util.function.BooleanSupplier cancelled)
            throws Exception {
        synchronized (profileRequests) {
            JSONObject data = state();
            long id = args.getLong("connection");
            JSONObject cache = data.optJSONObject("profileCache");
            String raw = cache == null ? "" : cache.optString(Long.toString(id));
            JSONObject request = new JSONObject().put("connection", id).put("include_profile", true);
            if (!raw.isEmpty()) request.put("cached_hash", profileHash(raw));
            Reply r = feedback(binding, "connection", request);
            if (cancelled.getAsBoolean()) throw new java.io.InterruptedIOException();
            if (r.status() >= 500) throw profileError(r);
            if ((r.status() == 401 || r.status() == 403 || r.status() == 404
                    || r.status() == 409 || r.status() == 410)
                    && data.optLong("pendingSelection") == id && forgetProfile(binding, id))
                throw new Denied();
            checkAction(r);
            JSONObject result = new JSONObject(new String(r.body(), StandardCharsets.UTF_8));
            JSONObject envelope = result.optJSONObject("profile");
            if (envelope == null) return false; // Older panel, GET after acknowledgement.
            restorePayload(envelope, raw);
            verifyAndSave(data, envelope, id);
            return true;
        }
    }

    private static ProfileStatus profileError(Reply r) {
        String reason = "Панель не смогла собрать профиль VPN (HTTP " + r.status() + ")";
        try {
            String detail = new JSONObject(new String(r.body(), StandardCharsets.UTF_8)).optString("detail");
            if (detail.startsWith("Не удалось выдать профиль.") && detail.length() <= 220)
                return new ProfileStatus(detail);
            if (detail.equals("Нода подтверждает новый профиль")
                    || detail.equals("Ноды подтверждают изменение маршрута")
                    || detail.equals("Конфигурация временно недоступна")
                    || detail.equals("Подключение недоступно для этого клиента")) reason = detail;
        } catch (Exception ignored) {}
        return new ProfileStatus(reason + r.requestId());
    }

    @Override
    public void workspaceAction(String binding, String action, JSONObject arguments) throws Exception {
        checkAction(feedback(binding, action, arguments));
    }

    private static void checkAction(Reply r) throws Exception {
        if (r.status() == 200) return;
        String reason = "Действие не выполнено (HTTP " + r.status() + ")";
        if (r.body() != null) {
            try {
                reason =
                        new JSONObject(new String(r.body(), StandardCharsets.UTF_8))
                                .optString("detail", reason);
            } catch (org.json.JSONException ignored) {
            }
        }
        throw new IOException(reason);
    }

    void logout(JSONObject identity) throws Exception {
        String origin = identity.getString("origin");
        if (!origin.equals(vault.origin())) throw new IOException("Адрес панели изменился");
        Reply reply =
                request(
                        origin + "/api/portal/mobile/logout",
                        identity.getString("secret"),
                        8192,
                        "{}".getBytes(StandardCharsets.UTF_8),
                        origin);
        if (reply.status() != 200 && reply.status() != 401)
            throw new IOException("Не удалось завершить сеанс");
    }

    static JSONObject withoutConnection(JSONObject view, long id) throws Exception {
        JSONObject next = new JSONObject(view.toString());
        var items = next.getJSONArray("connections");
        for (int i = items.length() - 1; i >= 0; i--) {
            if (items.getJSONObject(i).getLong("id") == id) items.remove(i);
        }
        if (next.optLong("selected") == id) next.put("selected", JSONObject.NULL);
        return next;
    }

    synchronized boolean acceptRemoval(JSONObject next, long id) throws Exception {
        JSONObject data = state();
        String binding = next.getString("challenge");
        if (!binding.equals(data.optString("challenge"))) return false;
        vault.remember(data, next, null);
        if (forgetProfile(binding, id)) return true;
        JSONObject cache = data.optJSONObject("profileCache");
        if (cache != null && cache.remove(Long.toString(id)) != null) vault.save(data);
        return false;
    }

    synchronized boolean forgetProfile(String binding, long id) throws Exception {
        JSONObject data = state();
        JSONObject current = data.optJSONObject("profile");
        if (!binding.equals(data.optString("challenge"))
                || current == null
                || current.optLong("connection") != id) return false;
        data.remove("profile");
        JSONObject cache = data.optJSONObject("profileCache");
        if (cache != null) cache.remove(Long.toString(id));
        data.remove("pendingSelection");
        data.remove("entryNotice");
        vault.save(data);
        revision++;
        return true;
    }

    JSONObject refresh() throws Exception {
        synchronized (profileRequests) {
            JSONObject data = state();
            long pending = data.optLong("pendingSelection");
            if (pending == 0) return fetchProfile(0);
            if (selectAndLoad(data.getString("challenge"), new JSONObject().put("connection", pending),
                    () -> false)) return state().getJSONObject("profile");
            return fetchProfile(pending);
        }
    }

    JSONObject selectedProfile(String challenge, long connection, java.util.function.BooleanSupplier cancelled) throws Exception {
        synchronized (profileRequests) {
            if (!challenge.equals(state().optString("challenge")))
                throw new IOException("Привязка изменилась");
            return fetchProfile(connection, cancelled);
        }
    }

    private JSONObject fetchProfile(long expectedConnection) throws Exception {
        return fetchProfile(expectedConnection, () -> false);
    }

    private JSONObject fetchProfile(long expectedConnection, java.util.function.BooleanSupplier cancelled) throws Exception {
        JSONObject data = state();
        if (!vault.origin().equals(data.getString("origin")))
            throw new ProfileStatus("Ожидаем подтверждения адреса панели");
        String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
        String address =
                data.getString("origin")
                        + "/api/portal/mobile/profile?catalog=true&orbita=true&nonce="
                        + nonce;
        JSONObject cached = data.optJSONObject("profile");
        if (cached != null && cached.optLong("connection") > 0)
            address += "&cached_connection=" + cached.getLong("connection");
        Reply reply = get(address, data.getString("secret"), 262144);
        if (cancelled.getAsBoolean()) throw new java.io.InterruptedIOException();
        int status = reply.status();
        if (status == 401 || status == 410) {
            if (status == 401 && !data.has("profile")) throw new Pending();
            if (data.has("key")) {
                String message =
                        "vpn-panel-access/v1\n"
                                + data.getString("origin")
                                + "\n"
                                + data.getString("challenge")
                                + "\n"
                                + nonce
                                + "\n"
                                + status;
                if (reply.accessProof() == null
                        || !signed(
                                data.getString("key"),
                                message.getBytes(StandardCharsets.UTF_8),
                                reply.accessProof()))
                    throw new IOException("Панель не подтвердила отзыв");
            }
            synchronized (this) {
                if (data.getString("challenge").equals(state().optString("challenge"))) {
                    if (status == 410) {
                        if (!data.has("profile")) throw new Pending();
                        data.remove("profile");
                        data.remove("profileCache");
                        data.remove("pendingSelection");
                        data.remove("entryNotice");
                        vault.save(data);
                    } else vault.clear();
                    revision++;
                }
            }
            throw new Denied();
        }
        if (status == 503 && reply.body() != null) {
            JSONObject problem = null;
            try {
                problem = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            } catch (org.json.JSONException ignored) {
            }
            if (expectedConnection == 0
                    && problem != null
                    && problem.optJSONObject("catalog") != null) {
                saveCatalog(data, nonce, problem.getJSONObject("catalog"));
                BackendHealth.reachable(context, data.getString("origin"));
                throw new CatalogRefreshed();
            }
            if (problem != null) {
                String reason = problem.optString("detail");
                switch (reason) {
                    case "Нода подтверждает новый профиль" -> throw new ProfileStatus("Нода ещё подтверждает профиль VPN");
                    case "Ноды подтверждают изменение маршрута", "Подключение недоступно для этого клиента",
                            "Конфигурация временно недоступна" -> throw new ProfileStatus(reason);
                }
            }
        }
        if (status >= 500) throw profileError(reply);
        if (status != 200)
            throw new ProfileStatus("Панель не выдала профиль (HTTP " + status + ")");
        JSONObject profile =
                verifyAndSave(
                        data,
                        new JSONObject(new String(reply.body(), StandardCharsets.UTF_8)),
                        expectedConnection);
        BackendHealth.reachable(context, data.getString("origin"));
        return profile;
    }

    synchronized void saveCatalog(JSONObject requested, String nonce, JSONObject envelope)
            throws Exception {
        JSONObject data = state();
        JSONObject profile = data.getJSONObject("profile");
        String key = data.getString("key");
        byte[] bytes = Base64.decode(envelope.getString("payload"), Base64.DEFAULT);
        if (!vault.origin().equals(data.getString("origin"))
                || !data.getString("origin").equals(requested.getString("origin"))
                || !data.getString("challenge").equals(requested.getString("challenge"))
                || !key.equals(envelope.getString("key"))
                || !signed(key, bytes, envelope.getString("signature")))
            throw new SecurityException();
        JSONObject catalog = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (!"preset-catalog".equals(catalog.getString("kind"))
                || !nonce.equals(catalog.getString("nonce"))
                || !data.getString("challenge").equals(catalog.getString("challenge"))
                || profile.getLong("connection") != catalog.getLong("connection"))
            throw new SecurityException();
        TrafficTunnel.migrate(context, profile);
        String previous = screenFields(profile);
        for (String field : new String[] {"personal_templates", "client_release", "traffic_access"})
            if (catalog.has(field)) profile.put(field, catalog.get(field));
        if (catalog.has("traffic_presets")) {
            profile.put("traffic_presets", catalog.getJSONArray("traffic_presets"));
            profile.put("default_traffic_preset", catalog.opt("default_traffic_preset"));
        }
        profile.put("presets", catalog.getJSONArray("presets"))
                .put("can_switch", catalog.getBoolean("can_switch"));
        vault.save(data);
        if (!previous.equals(screenFields(profile))) revision++;
    }

    private synchronized JSONObject verifyAndSave(
            JSONObject requested, JSONObject envelope, long expectedConnection) throws Exception {
        JSONObject data = state();
        String challenge = data.getString("challenge");
        String key = envelope.getString("key");
        if (!vault.origin().equals(data.getString("origin"))
                || !data.getString("origin").equals(requested.getString("origin"))
                || !challenge.equals(requested.getString("challenge"))
                || !data.optString("key", key).equals(key))
            throw new SecurityException("Изменилась привязка устройства");
        byte[] payload = Base64.decode(envelope.getString("payload"), Base64.DEFAULT);
        if (!signed(key, payload, envelope.getString("signature")))
            throw new SecurityException("Подпись отклонена");
        JSONObject profile = new JSONObject(new String(payload, StandardCharsets.UTF_8));
        JSONObject old = data.optJSONObject("profile");
        if (profile.getInt("version") != 1
                || !challenge.equals(profile.getString("challenge"))
                || (old != null && profile.getLong("issued") < old.getLong("issued")))
            throw new SecurityException("Профиль устарел");
        if (expectedConnection != 0 && profile.optLong("connection") != expectedConnection)
            throw new ProfileStatus("Панель ещё не подтвердила выбранное подключение");
        configs(profile);
        String event = profile.optString("entryRevision");
        if (old != null && !event.isEmpty() && !event.equals(old.optString("entryRevision")))
            data.put("entryNotice", profile.optString("entryMessage"));
        TrafficTunnel.migrate(context, old);
        if (profile.optLong("connection") > 0) {
            JSONObject cache = data.optJSONObject("profileCache");
            if (cache == null) cache = new JSONObject();
            String id = profile.getString("connection");
            cache.remove(id);
            while (cache.length() >= 8) cache.remove(cache.keys().next());
            cache.put(id, new String(payload, StandardCharsets.UTF_8));
            data.put("profileCache", cache);
        }
        if (data.optLong("pendingSelection") != requested.optLong("pendingSelection"))
            throw new ProfileStatus("Выбран другой профиль");
        data.remove("pendingSelection");
        vault.save(data.put("profile", profile).put("key", key));
        if (old == null || !screenFields(old).equals(screenFields(profile))) revision++;
        return profile;
    }

    synchronized String entryNotice() {
        try {
            return state().optString("entryNotice");
        } catch (Exception ignored) {
            return "";
        }
    }

    synchronized void dismissEntryNotice(String expected) {
        try {
            JSONObject data = state();
            if (expected.equals(data.optString("entryNotice"))) {
                data.remove("entryNotice");
                vault.save(data);
            }
        } catch (Exception ignored) {
        }
    }

    private static String screenFields(JSONObject profile) {
        JSONArray fields = new JSONArray();
        for (String key :
                new String[] {
                    "connection",
                    "account",
                    "device",
                    "protocol",
                    "route",
                    "traffic_presets",
                    "traffic_access",
                    "default_traffic_preset",
                    "personal_templates",
                    "client_release",
                    "presets",
                    "can_switch",
                    "entryRevision"
                }) fields.put(profile.opt(key));
        return fields.toString();
    }

    private static boolean signed(String key, byte[] payload, String signature) throws Exception {
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(
                KeyFactory.getInstance("EC")
                        .generatePublic(
                                new X509EncodedKeySpec(Base64.decode(key, Base64.DEFAULT))));
        verifier.update(payload);
        return verifier.verify(Base64.decode(signature, Base64.DEFAULT));
    }

    static boolean proxy(String v) {
        return "reality".equals(v) || "trojan".equals(v) || "hysteria2".equals(v) || "xhttp".equals(v);
    }

    static List<String> versions() {
        List<String> all = new ArrayList<>(Engines.vpn.versions());
        java.util.Collections.addAll(all, "reality", "xhttp", "trojan", "hysteria2");
        return all;
    }

    static String protocolName(String version) {
        return switch (version) {
            case "reality" -> "VLESS · REALITY / Vision";
            case "xhttp" -> "VLESS · XHTTP";
            case "trojan" -> "Trojan · TLS";
            case "hysteria2" -> "Hysteria 2";
            default -> "AmneziaWG " + version;
        };
    }

    static String endpointWithPort(String config) {
        if (config.startsWith("{")) {
            try {
                JSONObject p = new JSONObject(config);
                String host = p.getString("server");
                return (host.contains(":") ? "[" + host + "]" : host) + ":" + p.getInt("port");
            } catch (org.json.JSONException invalid) { return ""; }
        }
        var match =
                java.util.regex.Pattern.compile("(?im)^\\s*Endpoint\\s*=\\s*([^\\s]+)\\s*$")
                        .matcher(config);
        return match.find() ? match.group(1) : "";
    }

    static String endpoint(String config) {
        if (config.startsWith("{")) {
            try { return new JSONObject(config).getString("server"); }
            catch (org.json.JSONException invalid) { return ""; }
        }
        var match =
                java.util.regex.Pattern.compile(
                                "(?im)^\\s*Endpoint\\s*=\\s*(\\[[^\\]]+\\]|[a-zA-Z0-9.:-]+):[0-9]+\\s*$")
                        .matcher(config);
        if (!match.find()) return "";
        String host = match.group(1);
        return host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
    }

    static List<String> configs(JSONObject profile) throws Exception {
        String protocol = profile.getString("protocol");
        if (proxy(protocol)) {
            String config = profile.getString("config");
            if (!"vaka-proxy-v1".equals(profile.getString("format")) || config.length() > 8192
                    || !config.startsWith("{") || profile.getJSONArray("relays").length() != 0
                    || !protocol.equals(new JSONObject(config).getString("protocol")) || endpointWithPort(config).isEmpty())
                throw new IOException("Некорректный профиль VPN");
            return java.util.Collections.singletonList(config);
        }
        if (!Engines.vpn.format().equals(profile.getString("format"))
                || !Engines.vpn.versions().contains(profile.getString("protocol")))
            throw new IOException("Для этого протокола требуется обновление приложения");
        JSONArray relays = profile.getJSONArray("relays");
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < relays.length(); i++) addresses.add(relays.getString(i));
        return Engines.vpn.candidates(profile.getString("config"), addresses);
    }
}
