package com.velnovgr.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.util.Base64;

import org.amnezia.awg.config.Config;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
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

final class Panel {
    static final class Denied extends IOException {}
    static final class Pending extends IOException {}
    private static Panel instance;
    final Vault vault;
    private final ConnectivityManager networks;

    static synchronized Panel get(Context c) {
        if (instance == null) instance = new Panel(c.getApplicationContext());
        return instance;
    }

    private Panel(Context context) {
        vault = new Vault(context);
        networks = context.getSystemService(ConnectivityManager.class);
    }

    static String origin(String value) throws Exception {
        URI u = new URI(value.trim()).parseServerAuthority();
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null
                || (u.getPort() != -1 && (u.getPort() < 1 || u.getPort() > 65535))
                || u.getQuery() != null || u.getFragment() != null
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
        JSONObject data = vault.read();
        if (data.has("origin") && !vault.origin().equals(data.getString("origin"))) {
            vault.clear();
            return new JSONObject();
        }
        return data;
    }

    synchronized Uri pair(String name) throws Exception {
        if (name.trim().isEmpty() || name.trim().length() > 100) throw new IllegalArgumentException("Введите название устройства");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        String secret = hex(nonce);
        String challenge = hex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII)));
        long now = System.currentTimeMillis() / 1000;
        JSONObject data = new JSONObject().put("name", name.trim()).put("origin", vault.origin())
                .put("secret", secret).put("challenge", challenge).put("created", now);
        vault.save(data);
        return pairUri(data);
    }

    static Uri pairUri(JSONObject data) throws Exception {
        String fragment = new Uri.Builder().appendQueryParameter("pair", data.getString("challenge"))
                .appendQueryParameter("time", String.valueOf(data.getLong("created")))
                .appendQueryParameter("name", data.getString("name")).build().getEncodedQuery();
        return Uri.parse(data.getString("origin") + "/#" + fragment);
    }

    Network network(boolean vpn) {
        Network active = networks.getActiveNetwork();
        if (matches(active, vpn)) return active;
        for (Network n : networks.getAllNetworks()) if (matches(n, vpn)) return n;
        return null;
    }

    private boolean matches(Network n, boolean vpn) {
        NetworkCapabilities caps = n == null ? null : networks.getNetworkCapabilities(n);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == vpn;
    }

    static HttpURLConnection open(Network net, String address) throws Exception {
        URL url = new URL(address);
        HttpURLConnection c = (HttpURLConnection)(net == null ? url.openConnection() : net.openConnection(url));
        c.setConnectTimeout(5000);
        c.setReadTimeout(7000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        return c;
    }

    static byte[] read(InputStream stream, int limit) throws IOException {
        try (InputStream input = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = input.read(buf)) >= 0) {
                if (out.size() + len > limit) throw new IOException("Слишком большой ответ");
                out.write(buf, 0, len);
            }
            return out.toByteArray();
        }
    }

    JSONObject refresh() throws Exception {
        JSONObject data = state();
        String address = data.getString("origin") + "/api/portal/mobile/profile";
        List<Network> paths = new ArrayList<>();
        Network underlying = network(false), vpn = network(true);
        if (underlying != null) paths.add(underlying);
        if (vpn != null) paths.add(vpn);
        if (paths.isEmpty()) paths.add(null);
        IOException last = new IOException("Панель недоступна");
        for (Network n : paths) {
            HttpURLConnection c = open(n, address);
            try {
                c.setRequestProperty("Authorization", "Bearer " + data.getString("secret"));
                int status = c.getResponseCode();
                if (status == 401 || status == 410) {
                    if (status == 401 && !data.has("profile")) throw new Pending();
                    synchronized (this) {
                        if (data.getString("challenge").equals(state().optString("challenge"))) vault.clear();
                    }
                    throw new Denied();
                }
                if (status != 200) throw new IOException("Панель вернула " + status);
                return verifyAndSave(data, new JSONObject(new String(read(c.getInputStream(), 262144), StandardCharsets.UTF_8)));
            } catch (Pending | Denied e) {
                throw e;
            } catch (IOException e) {
                last = e;
            } finally { c.disconnect(); }
        }
        throw last;
    }

    private synchronized JSONObject verifyAndSave(JSONObject requested, JSONObject envelope) throws Exception {
        JSONObject data = state();
        String challenge = data.getString("challenge");
        String key = envelope.getString("key");
        if (!challenge.equals(requested.getString("challenge")) || !data.optString("key", key).equals(key))
            throw new SecurityException("Изменилась привязка устройства");
        byte[] payload = Base64.decode(envelope.getString("payload"), Base64.DEFAULT);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.decode(key, Base64.DEFAULT))));
        sig.update(payload);
        if (!sig.verify(Base64.decode(envelope.getString("signature"), Base64.DEFAULT))) throw new SecurityException("Подпись отклонена");
        JSONObject profile = new JSONObject(new String(payload, StandardCharsets.UTF_8));
        JSONObject old = data.optJSONObject("profile");
        if (profile.getInt("version") != 1 || !challenge.equals(profile.getString("challenge"))
                || (old != null && profile.getLong("issued") < old.getLong("issued"))) throw new SecurityException("Профиль устарел");
        for (String config : configs(profile)) parse(config);
        vault.save(data.put("profile", profile).put("key", key));
        return profile;
    }

    static List<String> configs(JSONObject profile) throws Exception {
        List<String> result = new ArrayList<>();
        String primary = profile.getString("config");
        result.add(primary);
        JSONArray relays = profile.getJSONArray("relays");
        for (int i = 0; i < relays.length(); i++) {
            String backup = primary.replaceFirst("(?m)^Endpoint = [^\\r\\n]+", java.util.regex.Matcher.quoteReplacement("Endpoint = " + relays.getString(i)));
            if (!result.contains(backup)) result.add(backup);
        }
        return result;
    }

    static Config parse(String text) throws Exception {
        return Config.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
}
