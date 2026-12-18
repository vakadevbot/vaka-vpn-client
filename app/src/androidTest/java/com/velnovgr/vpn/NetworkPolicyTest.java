package com.velnovgr.vpn;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLHandshakeException;

@RunWith(AndroidJUnit4.class)
public class NetworkPolicyTest {
    @Test
    public void acknowledgedRemovalDoesNotRequireWorkspaceRefresh() throws Exception {
        var before = new org.json.JSONObject("{\"selected\":4,\"connections\":[{\"id\":3},{\"id\":4}]}");
        var next = Panel.withoutConnection(before, 4);
        assertTrue(next.isNull("selected"));
        assertEquals(1, next.getJSONArray("connections").length());
        assertEquals(3, next.getJSONArray("connections").getJSONObject(0).getLong("id"));
        assertEquals(4, Panel.withoutConnection(before, 3).getLong("selected"));
    }

    @Test
    public void localSelectionRequiresBoundFreshProfile() throws Exception {
        var data = new org.json.JSONObject().put("key", "pinned").put("challenge", "phone")
                .put("profile", new org.json.JSONObject().put("connection", 12));
        var entry = new org.json.JSONObject().put("connection", 42).put("version", 1)
                .put("issued", 100000).put("challenge", "phone");
        var cache = new org.json.JSONObject().put("42", entry.toString());
        data.put("profileCache", cache);
        assertEquals(42, Panel.cachedProfile(data, "phone", 42, 100010).getLong("connection"));
        assertNull(Panel.cachedProfile(data, "phone", 42, 200000));
        assertNull(Panel.cachedProfile(data, "other", 42, 100010));
        assertNull(Panel.cachedProfile(data, "phone", 43, 100010));
        cache.put("42", entry.put("connection", 13).toString());
        assertNull(Panel.cachedProfile(data, "phone", 42, 100010));
    }

    @Test
    public void cachedProfileMatchesPanelWireFormat() throws Exception {
        String raw = "{\"issued\":123,\"connection\":42}";
        assertEquals("69b12bb082649dbf8123adb5a9a0f7d493c40345c339ecdf1269acea3ecb76a1", Panel.profileHash(raw));
        var envelope = new org.json.JSONObject().put("issued", 456);
        Panel.restorePayload(envelope, raw);
        assertEquals(raw.replace("123", "456"), new String(android.util.Base64.decode(
                envelope.getString("payload"), android.util.Base64.DEFAULT), StandardCharsets.UTF_8));
    }

    @Test
    public void serviceCacheTracksSelectionAndActiveTunnel() throws Exception {
        var first = new org.json.JSONObject().put("connection", 7);
        var next = new org.json.JSONObject().put("connection", 8);
        assertNotEquals(ServiceChecks.pathKey(first, 0), ServiceChecks.pathKey(next, 0));
        assertNotEquals(ServiceChecks.pathKey(next, 7), ServiceChecks.pathKey(next, 8));
        assertEquals(ServiceChecks.pathKey(next, 8), ServiceChecks.pathKey(next.put("issued", 1), 8));
    }

    @Test
    public void retriesTransientPanelFailuresWithABoundedNumberOfAttempts() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Panel.Reply reply =
                Panel.retryGet(
                        i -> {
                            calls.incrementAndGet();
                            if (i == 0) throw new IOException("temporarily offline");
                            return new Panel.Reply(i == 1 ? 503 : 200, null, null, null);
                        },
                        0);
        assertEquals(200, reply.status());
        assertEquals(3, calls.get());
        calls.set(0);
        assertEquals(
                429,
                Panel.retryGet(
                                i -> {
                                    calls.incrementAndGet();
                                    return new Panel.Reply(429, null, null, "0");
                                },
                                0)
                        .status());
        assertEquals(3, calls.get());
    }

    @Test
    public void respectsTerminalResponsesAndCertificateErrors() throws Exception {
        for (int code : new int[] {401, 403, 410, 429}) {
            assertEquals(
                    code,
                    Panel.retryGet(
                                    attempt -> {
                                        assertEquals(0, attempt);
                                        return new Panel.Reply(code, null, null, "120");
                                    },
                                    0)
                            .status());
        }
        try {
            Panel.retryGet(
                    attempt -> {
                        assertEquals(0, attempt);
                        throw new SSLHandshakeException("certificate rejected");
                    },
                    0);
            fail("TLS error expected");
        } catch (SSLHandshakeException expected) {
        }
    }

    @Test
    public void pendingProfileUpdatesOnlySignedCatalogForCurrentBinding() throws Exception {
        var ctx =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                        .getTargetContext();
        Panel panel = Panel.get(ctx);
        var original = panel.state();
        try {
            var signer = java.security.KeyPairGenerator.getInstance("EC");
            signer.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
            var keys = signer.generateKeyPair();
            var token =
                    new org.json.JSONObject()
                            .put("origin", panel.vault.origin())
                            .put("challenge", "unit-device")
                            .put(
                                    "key",
                                    android.util.Base64.encodeToString(
                                            keys.getPublic().getEncoded(),
                                            android.util.Base64.NO_WRAP))
                            .put(
                                    "profile",
                                    new org.json.JSONObject()
                                            .put("connection", 7)
                                            .put("config", "keep-existing"));
            panel.vault.save(token);
            var catalog =
                    new org.json.JSONObject()
                            .put("kind", "preset-catalog")
                            .put("nonce", "fresh")
                            .put("challenge", "unit-device")
                            .put("connection", 7)
                            .put("can_switch", false)
                            .put(
                                    "presets",
                                    new org.json.JSONArray()
                                            .put(new org.json.JSONObject().put("name", "Маршрут")));
            byte[] data = catalog.toString().getBytes(StandardCharsets.UTF_8);
            var sig = java.security.Signature.getInstance("SHA256withECDSA");
            sig.initSign(keys.getPrivate());
            sig.update(data);
            var receipt =
                    new org.json.JSONObject()
                            .put("key", token.getString("key"))
                            .put(
                                    "payload",
                                    android.util.Base64.encodeToString(
                                            data, android.util.Base64.NO_WRAP))
                            .put(
                                    "signature",
                                    android.util.Base64.encodeToString(
                                            sig.sign(), android.util.Base64.NO_WRAP));
            assertThrows(
                    SecurityException.class,
                    () -> panel.saveCatalog(token, "other-nonce", receipt));
            assertFalse(panel.state().getJSONObject("profile").has("presets"));
            panel.saveCatalog(token, "fresh", receipt);
            var profile = panel.state().getJSONObject("profile");
            assertEquals("keep-existing", profile.getString("config"));
            assertEquals(
                    "Маршрут", profile.getJSONArray("presets").getJSONObject(0).getString("name"));
            assertFalse(profile.getBoolean("can_switch"));
        } finally {
            if (original.length() == 0) panel.vault.clear();
            else panel.vault.save(original);
        }
    }

    private static HttpURLConnection response(String url, int status, String location, String body)
            throws IOException {
        return new HttpURLConnection(new URL(url)) {
            @Override
            public int getResponseCode() {
                return status;
            }

            @Override
            public String getHeaderField(String name) {
                return "Location".equals(name) ? location : null;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public void connect() {}

            @Override
            public void disconnect() {}

            @Override
            public boolean usingProxy() {
                return false;
            }
        };
    }

    @Test
    public void routeRefreshOnlyOffersNewerOfficialApk() {
        assertNull(Updates.fromPanel("v" + BuildConfig.VERSION_NAME));
        assertNull(Updates.fromPanel("v0.0.1"));
        assertNull(Updates.fromPanel("https://example.com/client.apk"));
        var next = Updates.fromPanel("v99.1.1");
        assertEquals(WEB + "download/v99.1.1/vpn-panel-android.apk", next.asset().toString());
    }

    private static final String WEB = "https://github.com/vakadevbot/vaka-vpn-client/releases/";

    @Test
    public void usesThePublicReleaseWhenTheAnonymousApiIsLimited() throws Exception {
        var release =
                Updates.latest(
                        url -> {
                            if (url.startsWith(Updates.API)) return response(url, 403, null, "");
                            assertEquals(WEB + "latest", url);
                            return response(url, 302, WEB + "tag/v3.2.1", "");
                        });
        assertEquals("v3.2.1", release.tag());
        assertEquals(WEB + "download/v3.2.1/vpn-panel-android.apk", release.asset().toString());
        var current =
                Updates.check(
                        url ->
                                response(
                                        url,
                                        200,
                                        null,
                                        "{\"tag_name\":\"v" + BuildConfig.VERSION_NAME + "\"}"));
        assertEquals("v" + BuildConfig.VERSION_NAME, current.tag());
        assertNull(current.update());
        assertEquals("v0.1.40", Updates.latestTag(null, "v0.1.40", "v0.1.9", "null"));
    }

    @Test
    public void rejectsForeignFallbackAndDoesNotInventMissingApks() throws Exception {
        try {
            Updates.latest(
                    url ->
                            url.startsWith(Updates.API)
                                    ? response(url, 503, null, "")
                                    : response(url, 302, "https://other.example/tag/v3.2.1", ""));
            fail("foreign tag URL accepted");
        } catch (IOException expected) {
        }
        try {
            Updates.latest(
                    url -> {
                        assertTrue(url.startsWith(Updates.API));
                        return response(url, 200, null, "{\"tag_name\":\"v3.2.1\",\"assets\":[]}");
                    });
            fail("release without APK accepted");
        } catch (java.io.FileNotFoundException expected) {
        }
    }
}
