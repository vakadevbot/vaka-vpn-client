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
        assertNull(
                Updates.latest(
                        url ->
                                response(
                                        url,
                                        200,
                                        null,
                                        "{\"tag_name\":\"v" + BuildConfig.VERSION_NAME + "\"}")));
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
