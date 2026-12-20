package com.velnovgr.vpn;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.net.Network;
import android.net.VpnService;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

@RunWith(AndroidJUnit4.class)
public class DeviceTest {
    @Test
    public void cachedScreensAreScopedToBinding() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Vault vault = new Vault(context);
        JSONObject previous = vault.read();
        try {
            JSONObject data = new JSONObject().put("challenge", "test").put("origin", vault.origin());
            vault.save(data);
            JSONObject view = new JSONObject().put("device", 1).put("connections", new JSONArray())
                    .put("services", new JSONArray().put("example"));
            vault.remember(data, view, null);
            assertEquals("example", new Vault(context).screens(data).getJSONObject("view")
                    .getJSONArray("services").getString(0));
            assertFalse(vault.screens(new JSONObject().put("challenge", "other")
                    .put("origin", vault.origin())).has("view"));
            vault.clear();
            assertFalse(vault.screens(data).has("view"));
        } finally {
            vault.save(previous);
        }
    }

    @Test
    public void proxyProfilesUseNativeTrafficEngine() throws Exception {
        for (String protocol : new String[]{"xhttp", "reality", "hysteria2", "trojan"}) {
            String config = new JSONObject().put("server","localhost").put("port",443)
                    .put("protocol",protocol).toString();
            JSONObject profile = new JSONObject().put("format","vaka-proxy-v1").put("protocol",protocol)
                    .put("config",config).put("relays",new JSONArray());
            assertEquals(config,Panel.configs(profile).get(0));
            assertEquals("localhost:443",Panel.endpointWithPort(config));
            assertTrue(Panel.versions().contains(protocol));
        }
    }

    @Test
    public void probeReportSeparatesOperatorsAndStages() throws Exception {
        JSONObject tlsFailure = new JSONObject().put("name", "Google").put("tcp", "ok")
                .put("tls", "failed").put("https", "skipped").put("status", 0);
        JSONObject success = new JSONObject().put("name", "Quad9").put("tcp", "ok")
                .put("tls", "ok").put("https", "ok").put("status", 200);
        JSONObject failed = new JSONObject().put("name", "Cloudflare").put("tcp", "failed")
                .put("tls", "skipped").put("https", "skipped").put("status", 0);
        JSONObject report = new JSONObject().put("targets", new JSONArray().put(failed).put(tlsFailure).put(success));
        var parsed = TrafficTunnel.parseProbeReport(report.toString());
        assertTrue(parsed.verifiedHttps());
        String text = parsed.text();
        assertTrue(text.startsWith("Туннель передал данные"));
        assertTrue(text.contains("Google\nTCP ✓ · TLS × · HTTPS —"));
        assertTrue(text.contains("Quad9\nTCP ✓ · TLS ✓ · HTTPS ✓ (200)"));
        report.put("targets", new JSONArray().put(failed).put(failed).put(failed));
        assertTrue(TrafficTunnel.parseProbeReport(report.toString()).text().contains("Handshake отдельно не измерен"));
        report.put("targets", new JSONArray().put(failed).put(tlsFailure).put(success.put("status", 505)));
        assertFalse(TrafficTunnel.parseProbeReport(report.toString()).verifiedHttps());
        success.put("status", 200).put("tls", "failed");
        assertFalse(TrafficTunnel.parseProbeReport(report.toString()).verifiedHttps());
    }

    @Test
    public void probeCooldownAndGrantAreScopedToNetworkConnectionAndSession() {
        Panel.ProbeHistory history = new Panel.ProbeHistory();
        var wifi = new Panel.ProbePath("session", 36, 71);
        var cell = new Panel.ProbePath("session", 36, 83);
        assertTrue(history.start(wifi, 1000, false));
        assertFalse(history.start(wifi, 1100, false));
        assertTrue(history.start(cell, 1200, false));
        assertTrue(history.start(wifi, 1300, true));
        assertTrue(history.start(wifi, 901300, false));
        history.allow(wifi, 2000, 1000);
        assertTrue(history.granted(wifi, 2000, 1999));
        assertFalse(history.granted(cell, 2000, 1999));
        assertFalse(history.granted(new Panel.ProbePath("other", 36, 71), 2000, 1999));
        assertFalse(history.granted(new Panel.ProbePath("session", 15, 71), 2000, 1999));
        assertFalse(history.granted(wifi, 2000, 2000));
    }

    private static View find(View view, Class<?> type, String prefix) {
        if (type.isInstance(view)
                && (prefix == null
                        || (view instanceof android.widget.TextView text
                                && text.getText().toString().startsWith(prefix)))) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), type, prefix);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static View item(View root, String caption) {
        var views = new java.util.ArrayList<View>();
        root.findViewsWithText(views, caption, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        return views.stream().filter(View::isShown).findFirst().orElse(null);
    }

    private static View frontWindow() {
        var windows = android.view.inspector.WindowInspector.getGlobalWindowViews();
        return windows.get(windows.size() - 1);
    }

    @Test
    public void inheritedTrafficPreservesKillSwitchAndLocalRules() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = ctx.getSharedPreferences("traffic", Context.MODE_PRIVATE);
        var original = store.getAll();
        try {
            store.edit().clear().putString("rules", "{\"kill_switch\":true}").commit();
            JSONObject profile = new JSONObject().put("default_traffic_preset", "work")
                    .put("traffic_presets", new JSONArray().put(new JSONObject()
                            .put("id", "work").put("sites", new JSONArray().put("*.ru"))));
            var inherited = TrafficTunnel.settings(ctx, profile);
            assertTrue(inherited.getBoolean("split"));
            assertTrue(inherited.getBoolean("kill_switch"));
            assertEquals("*.ru", inherited.getJSONArray("sites").getString(0));
            assertFalse(TrafficTunnel.settings(ctx, null).optBoolean("split"));
            var edit = store.edit().putString("rules", inherited.toString()).putBoolean("custom_rules", true);
            TrafficTunnel.link(edit, inherited, profile.getJSONArray("traffic_presets"), null);
            edit.commit();
            profile.getJSONArray("traffic_presets").getJSONObject(0).put("sites",new JSONArray().put("example.org"));
            assertEquals("example.org",TrafficTunnel.settings(ctx,profile).getJSONArray("sites").getString(0));
            assertFalse(TrafficTunnel.matches(inherited,profile.getJSONArray("traffic_presets")));
            store.edit().clear().commit();
            store.edit().putString("rules", "{\"split\":false}").commit();
            assertFalse(TrafficTunnel.settings(ctx, profile).getBoolean("split"));
            for (String access : new String[]{"read","hidden"}) {
                profile.put("traffic_access",access);
                assertEquals("example.org",TrafficTunnel.settings(ctx,profile).getJSONArray("sites").getString(0));
            }
            profile.remove("traffic_access");
            store.edit().putBoolean("custom_rules", true).putString("rules", "{}").commit();
            assertFalse(TrafficTunnel.settings(ctx, profile).optBoolean("split"));
        } finally {
            var restore = store.edit().clear();
            original.forEach((k,v) -> { if (v instanceof Boolean flag) restore.putBoolean(k,flag);
                else if (v instanceof String text) restore.putString(k,text); });
            restore.commit();
        }
    }

    @Test
    public void verifiedUpgradeIsReusedOnRetryWithoutDownloading() throws Exception {
        var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var fixture = new java.io.File(ctx.getFilesDir(), "fixture-upgrade.apk");
        boolean required =
                "true"
                        .equals(
                                InstrumentationRegistry.getArguments()
                                        .getString("requireUpdateFixture"));
        if (required) assertTrue("CI must install the signed upgrade fixture", fixture.isFile());
        org.junit.Assume.assumeTrue(fixture.isFile());
        var dir = new java.io.File(ctx.getFilesDir(), "updates");
        dir.mkdirs();
        var cached = new java.io.File(dir, "v0.1.999999.apk");
        cached.delete();
        var release =
                new Updates.Release(
                        "v0.1.999999",
                        java.net.URI.create(
                                "https://github.com/vakadevbot/vaka-vpn-client/releases/download/v0.1.999999/fixture.apk"));
        var fetches = new java.util.concurrent.atomic.AtomicInteger();
        Updates.Connection transport =
                url -> {
                    if (fetches.incrementAndGet() != 1)
                        throw new AssertionError("Retry downloaded the same signed APK again");
                    return new java.net.HttpURLConnection(new java.net.URL(url)) {
                        public int getResponseCode() {
                            return 200;
                        }

                        public long getContentLengthLong() {
                            return fixture.length();
                        }

                        public java.io.InputStream getInputStream() throws java.io.IOException {
                            return new java.io.FileInputStream(fixture);
                        }

                        public void connect() {}

                        public void disconnect() {}

                        public boolean usingProxy() {
                            return false;
                        }
                    };
                };
        try {
            var progress = new java.util.concurrent.atomic.AtomicInteger();
            for (int i = 0; i < 2; i++) {
                progress.set(-1);
                assertEquals(cached, Updates.download(ctx, release, progress::set, transport));
                assertEquals(100, progress.get());
            }
            assertEquals(1, fetches.get());
        } finally {
            cached.delete();
        }
    }

    @Test
    public void guideStartsOnlyOnRequestAndSkipSurvivesRelaunch() {
        var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var prefs = ctx.getSharedPreferences("walkthrough", Context.MODE_PRIVATE);
        prefs.edit().remove("step").commit();
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(
                    a -> {
                        var root = a.getWindow().getDecorView();
                        find(root, android.widget.TextView.class, "Начать обучение").performClick();
                        assertEquals(1, a.guideStep());
                        find(
                                        a.getWindow().getDecorView(),
                                        android.widget.TextView.class,
                                        "Пропустить")
                                .performClick();
                        assertEquals(-1, a.guideStep());
                        item(a.getWindow().getDecorView(), "Настройки").performClick();
                        item(frontWindow(), "На главный экран").performClick();
                        assertNotNull(item(a.getWindow().getDecorView(), "Настройки"));
                    });
            activity.recreate();
            activity.onActivity(
                    a ->
                            assertNull(
                                    find(
                                            a.getWindow().getDecorView(),
                                            android.widget.TextView.class,
                                            "Начать обучение")));
        } finally {
            prefs.edit().remove("step").commit();
        }
    }

    @Test
    public void journalRespectsSystemZoneAndUsesRemainingScreenForEvents() {
        var zone = java.time.ZoneId.of("America/New_York");
        var format =
                java.time.format.DateTimeFormatter.ofPattern("HH:mm XXX", java.util.Locale.ROOT);
        assertEquals("01:59 -05:00", ClientJournal.localTime("2026-03-08T06:59:00Z", zone, format));
        assertEquals("03:01 -04:00", ClientJournal.localTime("2026-03-08T07:01:00Z", zone, format));
        try (var screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(
                    a -> {
                        ClientJournal.add(
                                a, "API · GET /api/portal/mobile/profile · HTTP 503 · 34 мс");
                        item(a.getWindow().getDecorView(), "Настройки").performClick();
                    });
            screen.onActivity(a -> item(frontWindow(), "Журнал клиента").performClick());
            screen.onActivity(
                    a -> {
                        android.widget.ListView list =
                                (android.widget.ListView)
                                        find(frontWindow(), android.widget.ListView.class, null);
                        assertNotNull(list);
                        assertTrue(list.getCount() > 0);
                        android.graphics.Rect visible = new android.graphics.Rect();
                        assertTrue(list.getLocalVisibleRect(visible));
                        int[] listOrigin = new int[2], windowOrigin = new int[2];
                        list.getLocationOnScreen(listOrigin);
                        View window = a.getWindow().getDecorView();
                        window.getLocationOnScreen(windowOrigin);
                        int bottomGap =
                                windowOrigin[1]
                                        + window.getHeight()
                                        - (listOrigin[1] + visible.bottom);
                        assertTrue(
                                "Journal should reach the bottom of the window: " + bottomGap,
                                bottomGap < a.dp(90));
                        assertEquals(
                                1f,
                                ((android.widget.LinearLayout.LayoutParams) list.getLayoutParams())
                                        .weight,
                                0f);
                        assertNotNull(find(frontWindow(), android.widget.EditText.class, null));
                    });
        }
    }

    @Test
    public void activeConnectionWarningDefersHandoffUntilConfirmed() {
        var applied = new java.util.concurrent.atomic.AtomicInteger();
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(a -> a.confirmConnection("Русский VPN", applied::incrementAndGet));
            activity.onActivity(a -> find(frontWindow(), Button.class, "Отмена").performClick());
            assertEquals(0, applied.get());
            activity.onActivity(a -> a.confirmConnection("Русский VPN", applied::incrementAndGet));
            activity.onActivity(
                    a -> find(frontWindow(), Button.class, "Переключить").performClick());
            assertEquals(1, applied.get());
        }
    }

    @Test
    public void settingsSwipeOffersReleaseInOpenPage() {
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(a -> item(a.getWindow().getDecorView(), "Настройки").performClick());
            activity.onActivity(a -> {
                View page = find(frontWindow(), RefreshPage.class, null);
                assertNotNull(page);
                var calls = new java.util.concurrent.atomic.AtomicInteger();
                a.checkOnRefresh = () -> {
                    calls.incrementAndGet();
                    String tag = "v99.1.45";
                    a.showUpdateCheck(new Updates.Check(tag, Updates.fromPanel(tag)));
                };
                long now = android.os.SystemClock.uptimeMillis();
                for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
                    var event = android.view.MotionEvent.obtain(now, now + action * 200, action,
                            a.dp(4), a.dp(16 + action * 110), 0);
                    page.dispatchTouchEvent(event);
                    event.recycle();
                }
                assertEquals(1, calls.get());
                Button offer = frontWindow().findViewWithTag("releaseOffer");
                assertTrue(offer.isShown());
                assertNotNull(item(frontWindow(), "Обновления"));
            });
        }
    }

    @Test
    public void updatesShowCheckedVersionWithoutPanelHint() {
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(a -> item(a.getWindow().getDecorView(), "Настройки").performClick());
            activity.onActivity(a -> item(frontWindow(), "Обновления").performClick());
            activity.onActivity(a -> {
                a.showUpdateCheck(new Updates.Check("v" + BuildConfig.VERSION_NAME, null));
                var key = find(frontWindow(), android.widget.TextView.class, "Последняя доступная версия");
                assertNotNull(key);
                assertNotNull(find((View) key.getParent(), android.widget.TextView.class, BuildConfig.VERSION_NAME));
                assertNotNull(find(frontWindow(), android.widget.TextView.class, "Обновлений нет"));
                for (String tag : new String[] {"v99.1.42", "v99.1.43", "v99.1.42"}) {
                    a.showUpdateCheck(new Updates.Check(tag, Updates.fromPanel(tag)));
                    assertNotNull(find(frontWindow(), Button.class, "Провер"));
                    assertNotNull(find((View) key.getParent(), android.widget.TextView.class, "99.1.4"));
                }
                assertNotNull(find((View) key.getParent(), android.widget.TextView.class, "99.1.43"));
            });
        }
    }

    @Test
    public void settingsOpensEditableRulesAndLocalTemplateForm() {
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(
                    a -> item(a.getWindow().getDecorView(), "Настройки").performClick());
            activity.onActivity(a -> item(frontWindow(), "Правила трафика").performClick());
            activity.onActivity(
                    a -> {
                        View rules = frontWindow();
                        assertNotNull(item(rules, "В обход VPN, по одному правилу"));
                        assertNotNull(item(rules, "Через VPN, по одному правилу"));
                        item(rules, "Шаблоны").performClick();
                    });
            activity.onActivity(
                    a ->
                            find(frontWindow(), Button.class, "Сохранить текущие как шаблон")
                                    .performClick());
            activity.onActivity(
                    a -> {
                        assertNotNull(find(frontWindow(), EditText.class, null));
                        assertNotNull(find(frontWindow(), Button.class, "Сохранить на устройстве"));
                    });
        }
    }

    @Test
    public void foregroundErrorsUseADialogAndBackgroundErrorsUseTheShade() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var manager = context.getSystemService(android.app.NotificationManager.class);
        ClientErrors.dismiss(context);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(a -> ClientErrors.report(a, "Проверка сообщения"));
            instrumentation.waitForIdleSync();
            screen.onActivity(
                    a -> {
                        for (View root :
                                android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                            Button close = (Button) find(root, Button.class, "Понятно");
                            if (root != a.getWindow().getDecorView() && close != null) {
                                close.performClick();
                                return;
                            }
                        }
                        fail("Foreground error dialog not displayed");
                    });
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            ClientErrors.report(context, "Ошибка в фоне");
            instrumentation.waitForIdleSync();
            assertTrue(
                    java.util.Arrays.stream(manager.getActiveNotifications())
                            .anyMatch(
                                    n ->
                                            "Ошибка в фоне"
                                                    .contentEquals(
                                                            n.getNotification()
                                                                    .extras
                                                                    .getCharSequence(
                                                                            android.app.Notification
                                                                                    .EXTRA_TEXT,
                                                                            ""))));
        } finally {
            manager.cancel(37);
            ClientErrors.dismiss(context);
        }
    }

    @Test
    public void loginDoesNotRequestDeviceName() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        panel.vault.clear();
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(
                    a -> {
                        View root = a.getWindow().getDecorView();
                        assertNotNull(root.findViewById(R.id.orbit_art));
                        assertNull(find(root, EditText.class, null));
                        assertNotNull(find(root, Button.class, "Продолжить в кабинете"));
                    });

            screen.onActivity(
                    a -> {
                        var gears = new java.util.ArrayList<View>();
                        a.getWindow()
                                .getDecorView()
                                .findViewsWithText(
                                        gears,
                                        "Настройки",
                                        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        assertEquals(1, gears.size());
                        gears.get(0).performClick();
                    });
            screen.onActivity(
                    a -> {
                        var matches = new java.util.ArrayList<View>();
                        for (View root :
                                android.view.inspector.WindowInspector.getGlobalWindowViews())
                            root.findViewsWithText(
                                    matches,
                                    "VakaVPN " + BuildConfig.VERSION_NAME,
                                    View.FIND_VIEWS_WITH_TEXT);
                        assertEquals(1, matches.size());
                    });

            assertFalse(panel.state().has("secret"));
        }
    }

    private static void awaitScreen(ActivityScenario<MainActivity> screen,
            java.util.function.Predicate<View> visible) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 15_000;
        var found = new java.util.concurrent.atomic.AtomicBoolean();
        do {
            screen.onActivity(a -> found.set(visible.test(a.getWindow().getDecorView())));
            if (found.get()) return;
            Thread.sleep(50);
        } while (android.os.SystemClock.elapsedRealtime() < until);
        fail("Device selection screen did not advance");
    }

    @Test
    public void returningFromBrowserSelectsDeviceAndRetriesOnlyConnections() throws Exception {
        var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var panel = Panel.get(ctx);
        panel.vault.clear();
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        var posts = new java.util.concurrent.atomic.AtomicInteger();
        var readsAfterSelection = new java.util.concurrent.atomic.AtomicInteger();
        var acknowledge = new java.util.concurrent.CountDownLatch(1);
        var draw = MainActivity.class.getDeclaredMethod("draw");
        draw.setAccessible(true);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            panel.pair("VakaVPN");
            String binding = panel.state().getString("challenge");
            var list = new JSONObject().put("challenge", binding).put("devices", new JSONArray()
                    .put(new JSONObject().put("id", 7).put("name", "Телефон")));
            var bound = new JSONObject().put("challenge", binding).put("device", 7)
                    .put("name", "Телефон").put("selected", 9).put("connections", new JSONArray().put(new JSONObject()
                            .put("id",9).put("name","Личное").put("status","Active").put("protocol","1"))
                            .put(new JSONObject().put("id",10).put("name","Запасное")
                                    .put("status","Active").put("protocol","1")));
            var profiles = new java.util.concurrent.atomic.AtomicInteger();
            screen.onActivity(a -> {
                a.selectedProfile = (session, id) -> {
                    assertEquals(binding, session);
                    assertEquals(9, id);
                    if (profiles.incrementAndGet() == 1) throw new Panel.ProfileStatus("Ошибка панели при выдаче профиля (HTTP 500)");
                    var profile = new JSONObject().put("challenge", binding).put("connection", id)
                            .put("device", "Телефон").put("protocol", "1").put("route", new JSONArray().put("RU"));
                    panel.vault.save(panel.state().put("profile", profile));
                    return profile;
                };
                a.deviceApi = new DeviceBindingApi() {
                    public void workspaceAction(String session, String action, JSONObject args) throws Exception {
                        assertEquals(binding, session);
                        assertEquals("device", action);
                        assertEquals(7, args.getLong("device"));
                        posts.incrementAndGet();
                        assertTrue(acknowledge.await(15, java.util.concurrent.TimeUnit.SECONDS));
                    }
                    public JSONObject workspace() throws Exception {
                        if (posts.get() == 0) return list;
                        if (readsAfterSelection.incrementAndGet() == 1)
                            throw new java.io.IOException("Временная ошибка");
                        return bound;
                    }
                };
                try { draw.invoke(a); } catch (Exception e) { throw new AssertionError(e); }
            });
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            awaitScreen(screen, root -> item(root, "Телефон") != null);
            screen.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                item(root, "Телефон").performClick();
                assertNotNull(find(root, android.widget.ProgressBar.class, null));
                assertNotNull(find(root, android.widget.TextView.class, "Выбираем «Телефон»"));
                assertNull(item(root, "Телефон"));
            });
            acknowledge.countDown();
            awaitScreen(screen, root -> find(root, Button.class, "Повторить загрузку") != null);
            awaitScreen(screen, root -> item(root, "Личное") != null);
            screen.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                item(root, "Личное").performClick();
                View status = find(root, android.widget.TextView.class, "Переключаем…");
                assertNotNull(status);
                View row = (View) status.getParent().getParent();
                assertTrue(row.getBackground() instanceof SwitchGlow);
                assertNotNull(find(row, android.widget.TextView.class, "Личное"));
                assertTrue(find(row, Button.class, "Отменить").isEnabled());
                assertFalse(item(root, "Запасное").isEnabled());
            });
            awaitScreen(screen, root -> find(root, Button.class, "Повторить загрузку") != null);
            screen.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                assertFalse(item(root, "Личное").getBackground() instanceof SwitchGlow);
                assertNotNull(find(root, Button.class, "Отменить переключение"));
                find(root, Button.class, "Повторить загрузку").performClick();
            });
            awaitScreen(screen, root -> root.findViewById(R.id.orbit_dial) != null);
            assertEquals(2, profiles.get());
            assertEquals(1, posts.get());
            assertTrue(readsAfterSelection.get() >= 2);
        } finally {
            acknowledge.countDown();
            panel.vault.clear();
        }
    }

    @Test
    public void devicePickerUsesServerCapabilities() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        panel.pair("VakaVPN");
        JSONObject view =
                new JSONObject()
                        .put("challenge", panel.state().getString("challenge"))
                        .put(
                                "devices",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("id", 1)
                                                        .put("name", "Рабочий ПК")));
        var field = MainActivity.class.getDeclaredField("workspace");
        field.setAccessible(true);
        var draw = MainActivity.class.getDeclaredMethod("draw");
        draw.setAccessible(true);
        var openSheet = new java.util.concurrent.atomic.AtomicReference<PresetPicker>();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(
                    a -> {
                        try {
                            field.set(a, view);
                            draw.invoke(a);
                            View root = a.getWindow().getDecorView();
                            assertNotNull(item(root, "Рабочий ПК"));
                            assertNull(find(root, Button.class, "Создать устройство"));
                            view.put("can_create_device", true);
                            draw.invoke(a);
                            assertNotNull(find(root, Button.class, "Создать устройство"));
                            view.put("device", 1)
                                    .put("name", "Рабочий ПК")
                                    .put(
                                            "connections",
                                            new JSONArray()
                                                    .put(
                                                            new JSONObject()
                                                                    .put("id", 3)
                                                                    .put("name", "Офис")
                                                                    .put("protocol", "1")
                                                                    .put("status", "Active")));
                            draw.invoke(a);
                            assertNotNull(item(root, "Офис"));
                            view.getJSONArray("connections")
                                    .put(
                                            new JSONObject()
                                                    .put("id", 4)
                                                    .put("name", "Запасной")
                                                    .put("protocol", "1")
                                                    .put("status", "Active")
                                                    .put("available", false));
                            view.put("can_delete_connection", true);
                            draw.invoke(a);
                            View unavailable = item(root, "Запасной");
                            assertFalse(unavailable.isEnabled());
                            assertTrue(
                                    unavailable
                                            .getContentDescription()
                                            .toString()
                                            .contains("Недоступно"));
                            assertNull(find(root, Button.class, "Проверить с этого устройства"));
                            view.getJSONArray("connections").getJSONObject(1).put("probe_available", true);
                            draw.invoke(a);
                            View warning = item(root, "Запасной");
                            assertTrue(warning.isEnabled() && warning.isClickable());
                            assertTrue(warning.getContentDescription().toString().contains("Возможны перебои"));
                            assertTrue(find(root, Button.class, "Проверить с этого устройства").isEnabled());
                            boolean runningBeforeProbe = TunnelService.running;
                            try {
                                TunnelService.running = true;
                                find(root, Button.class, "Проверить с этого устройства").performClick();
                                assertNotNull(find(frontWindow(), Button.class, "Отключить и проверить"));
                                find(frontWindow(), Button.class, "Отмена").performClick();
                                assertTrue(TunnelService.running);
                            } finally {
                                TunnelService.running = runningBeforeProbe;
                            }
                            find(root, Button.class, "Удалить подключение").performClick();
                            item(frontWindow(), "Запасной").performClick();
                            find(frontWindow(), Button.class, "Отмена").performClick();
                            item(frontWindow(), "Закрыть").performClick();

                            view.put("can_create_connection", true)
                                    .put(
                                            "routes",
                                            new JSONArray()
                                                    .put(
                                                            new JSONObject()
                                                                    .put("name", "По умолчанию")
                                                                    .put("id", JSONObject.NULL)));
                            draw.invoke(a);
                            assertTrue(
                                    find(root, Button.class, "＋ Новое подключение").performClick());
                            var pickerField = MainActivity.class.getDeclaredField("picker");
                            pickerField.setAccessible(true);
                            PresetPicker sheet = (PresetPicker) pickerField.get(a);
                            assertTrue(sheet.isShowing());
                            View dialog = sheet.getWindow().getDecorView();
                            assertTrue(
                                    find(dialog, Button.class, "Создать подключение").isEnabled());
                            var country =
                                    new JSONObject()
                                            .put("id", "country")
                                            .put("name", "Страна")
                                            .put(
                                                    "values",
                                                    new JSONArray()
                                                            .put(
                                                                    new JSONObject()
                                                                            .put("id", "fr")
                                                                            .put("provider", "timeweb")
                                                                            .put(
                                                                                    "name",
                                                                                    "🇫🇷 Франция")));
                            view.getJSONArray("routes")
                                    .getJSONObject(0)
                                    .put("parameters", new JSONArray().put(country));
                            sheet.update(view);
                            assertFalse(
                                    find(dialog, Button.class, "Создать подключение").isEnabled());
                            android.widget.EditText filter = (android.widget.EditText) item(dialog, "Поиск · Страна");
                            find(dialog, Button.class, "Провайдер").performClick();
                            View provider = find(dialog, Button.class, "timeweb");
                            assertNotNull(provider);
                            assertFalse(provider.getParent().getParent() instanceof android.widget.ScrollView);
                            provider.performClick();
                            View france = item(dialog, "🇫🇷 Франция");
                            filter.setText("нет совпадений");
                            assertEquals(View.GONE, france.getVisibility());
                            filter.setText("фран");
                            assertEquals(View.VISIBLE, france.getVisibility());
                            france.performClick();
                            assertTrue(
                                    find(dialog, Button.class, "Создать подключение").isEnabled());
                            openSheet.set(sheet);

                        } catch (Exception ex) {
                            throw new AssertionError(ex);
                        }
                    });
            screen.onActivity(
                    a -> {
                        openSheet.get().cancel();
                        assertTrue(
                                find(
                                                a.getWindow().getDecorView(),
                                                Button.class,
                                                "＋ Новое подключение")
                                        .isShown());
                    });
        } finally {
            panel.vault.clear();
        }
    }

    @Test
    public void restartingPairingNeedsConfirmationAndClearsTheOldCode() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        panel.pair("Test phone");
        String challenge = panel.state().getString("challenge");
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(
                    a -> {
                        assertNotNull(a.findViewById(R.id.orbit_art));
                        android.widget.TextView code = a.findViewById(R.id.pairing_code);
                        assertEquals(
                                challenge.substring(0, 8).toUpperCase(java.util.Locale.ROOT),
                                code.getText().toString().replace(" ", ""));
                    });

            for (boolean reset : new boolean[] {false, true}) {
                screen.onActivity(
                        a ->
                                ((Button)
                                                find(
                                                        a.getWindow().getDecorView(),
                                                        Button.class,
                                                        "Начать заново"))
                                        .performClick());
                screen.onActivity(
                        a -> {
                            for (View root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                                if (root == a.getWindow().getDecorView()) continue;
                                Button action =
                                        (Button)
                                                find(
                                                        root,
                                                        Button.class,
                                                        reset ? "Начать заново" : "Отмена");
                                if (action != null) {
                                    action.performClick();
                                    return;
                                }
                            }
                            fail("Missing confirmation dialog");
                        });
                if (!reset) assertEquals(challenge, panel.state().getString("challenge"));
            }
            assertFalse(panel.state().has("challenge"));
            screen.onActivity(
                    a ->
                            assertNotNull(
                                    find(
                                            a.getWindow().getDecorView(),
                                            Button.class,
                                            "Продолжить в кабинете")));
        } finally {
            panel.vault.clear();
        }
    }

    @Test
    public void unreachableBackendOffersRecoveryAndKeepsTheManualAddress() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        String origin = "https://127.0.0.1:1";
        panel.vault.clear();
        panel.vault.setOrigin(origin);
        try {
            var health = ctx.getSharedPreferences("health", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            // Ignore an outage saved by a previous version after just one failed check.
            health.edit()
                    .clear()
                    .putString("origin", origin)
                    .putString("status", "down")
                    .putLong("checked", now)
                    .commit();
            assertEquals("checking", BackendHealth.status(ctx));
            BackendHealth.check(ctx, true);
            assertNotEquals("down", BackendHealth.status(ctx));

            health.edit().clear().commit();
            now = System.currentTimeMillis();
            BackendHealth.record(ctx, origin, "down", now - 62000, now - 62000);
            BackendHealth.record(ctx, origin, "down", now - 61000, now - 61000);
            assertEquals(1, health.getInt("failures", 0));
            BackendHealth.record(ctx, origin, "down", now - 31000, now - 31000);
            assertNotEquals("down", BackendHealth.status(ctx));
            BackendHealth.record(ctx, origin, "down", now, now);
            assertEquals("down", BackendHealth.status(ctx));
            try (ActivityScenario<MainActivity> screen =
                    ActivityScenario.launch(MainActivity.class)) {
                screen.onActivity(
                        a -> {
                            View root = a.getWindow().getDecorView();
                            assertEquals("VakaVPN", a.getString(R.string.app_name));
                            assertNotNull(root.findViewById(R.id.orbit_art));
                            assertNull(root.findViewById(R.id.check_connection));
                            assertTrue(root.findViewById(R.id.panel_status).performClick());
                            boolean found = false;
                            for (View sheet :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                                if (sheet.findViewById(R.id.check_connection) == null) continue;
                                assertNotNull(find(sheet, Button.class, "Указать новый адрес"));
                                found = true;
                            }
                            assertTrue("Recovery actions should open on demand", found);
                        });
            }
            assertEquals(origin, panel.vault.origin());
            BackendHealth.reachable(ctx, origin);
            BackendHealth.record(ctx, origin, "down", now - 1000, System.currentTimeMillis());
            assertEquals("up", BackendHealth.status(ctx));
            assertEquals(0, health.getInt("failures", -1));
            BackendHealth.record(ctx, origin, "offline", now, System.currentTimeMillis());
            assertEquals("offline", BackendHealth.status(ctx));
        } finally {
            panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
            ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        }
    }

    @Test
    public void newOriginMustProveItHasThePinnedSigningKey() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        String next = "https://moved.example", nonce = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("EC");
        gen.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
        java.security.KeyPair original = gen.generateKeyPair(), other = gen.generateKeyPair();
        panel.pair("Migration");
        panel.vault.save(
                panel.state()
                        .put(
                                "key",
                                android.util.Base64.encodeToString(
                                        original.getPublic().getEncoded(), 2)));
        JSONObject proof = new JSONObject().put("origin", next).put("nonce", nonce);
        try {
            for (java.security.KeyPair candidate : new java.security.KeyPair[] {other, original}) {
                java.security.Signature signer =
                        java.security.Signature.getInstance("SHA256withECDSA");
                signer.initSign(candidate.getPrivate());
                signer.update(
                        ("vpn-panel-health/v1\n" + next + "\n" + nonce)
                                .getBytes(StandardCharsets.UTF_8));
                proof.put("signature", android.util.Base64.encodeToString(signer.sign(), 2));
                assertEquals(candidate == original, panel.adopt(next, proof));
                assertEquals(candidate == original, next.equals(panel.state().getString("origin")));
            }
        } finally {
            panel.vault.clear();
        }
    }

    @Test
    public void listOfTenPresetsOpensOnDemandAndSelectionRequiresConfirmation() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        panel.vault.setOrigin("https://127.0.0.1:1");
        panel.pair("Demo Android");
        JSONObject data = panel.state();
        JSONArray presets = new JSONArray();
        for (int i = 0; i < 10; i++)
            presets.put(
                    new JSONObject()
                            .put("id", "option-" + i)
                            .put(
                                    "name",
                                    i == 0
                                            ? "Через Германию"
                                            : i == 1 ? "Через Нидерланды" : "Маршрут " + i)
                            .put("protocol", "1")
                            .put("active", i == 0)
                            .put(
                                    "route",
                                    new JSONArray().put("TW RU").put(i == 0 ? "OVH DE" : "TW NL")));
        JSONObject profile =
                new JSONObject()
                        .put("challenge", data.getString("challenge"))
                        .put("device", "Телефон")
                        .put("account", "Vaka")
                        .put("protocol", "1")
                        .put("connection", 4)
                        .put("presets", presets)
                        .put("can_switch", true)
                        .put("route", new JSONArray().put("TW RU").put("OVH DE"));
        panel.vault.save(data.put("profile", profile));
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(
                    a -> {
                        View main = a.getWindow().getDecorView();
                        var matches = new java.util.ArrayList<View>();
                        main.findViewsWithText(
                                matches, "Через Нидерланды", View.FIND_VIEWS_WITH_TEXT);
                        assertTrue(matches.isEmpty());
                        assertNotNull(
                                find(
                                        main,
                                        androidx.swiperefreshlayout.widget.SwipeRefreshLayout.class,
                                        null));
                        var pages = new java.util.ArrayList<View>();
                        main.findViewsWithText(
                                pages, "Сервисы", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                        assertFalse(pages.isEmpty());
                        pages.get(0).performClick();
                        main = a.getWindow().getDecorView();
                        assertNotNull(
                                find(main, android.widget.TextView.class, "Доступность сервисов"));
                        item(main, "VPN").performClick();
                        item(a.getWindow().getDecorView(), "Текущее подключение").performClick();
                        item(frontWindow(), "Выбрать другое подключение").performClick();
                        item(a.getWindow().getDecorView(), "VPN").performClick();
                        item(a.getWindow().getDecorView(), "Текущее подключение").performClick();
                        assertNull(item(frontWindow(), "Выбрать маршрут"));
                        item(frontWindow(), "Выбрать другое подключение").performClick();
                        a.openRouteCatalog();
                        main = a.getWindow().getDecorView();
                        Button apply = (Button) find(main, Button.class, "Готово");
                        assertTrue(apply.isEnabled());
                        EditText query = (EditText) find(main, EditText.class, null);
                        query.setText("нидер");
                        View row = item(main, "Через Нидерланды");
                        assertNotNull(row);
                        assertNull(item(main, "Через Германию"));
                        row.performClick();
                        assertEquals("Переключиться", apply.getText().toString());
                        assertTrue(apply.isEnabled());
                        apply.performClick();
                        main = a.getWindow().getDecorView();
                        assertTrue(find(main, Button.class, "Отменить").isShown());
                        item(main, "Текущее подключение").performClick();
                        assertNotNull(item(frontWindow(), "Выбрать другое подключение"));
                        assertNull(item(frontWindow(), "Выбрать маршрут"));
                        item(frontWindow(), "Выбрать другое подключение").performClick();
                        a.openRouteCatalog();
                        Button undo =
                                (Button)
                                        find(
                                                a.getWindow().getDecorView(),
                                                Button.class,
                                                "Отменить переключение");
                        assertTrue(undo.isEnabled());
                        undo.performClick();
                    });
            assertEquals(4, panel.state().getJSONObject("profile").getInt("connection"));
        } finally {
            panel.vault.clear();
            panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
        }
    }

    private static void stopTunnel(Context ctx) throws Exception {
        if (TunnelService.running)
            ctx.startService(new Intent(ctx, TunnelService.class).setAction("stop"));
        long until = android.os.SystemClock.elapsedRealtime() + 10000;
        while ((TunnelService.running || Panel.get(ctx).network(true) != null)
                && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        assertFalse("VPN still running after stop", TunnelService.running);
    }

    private static int trafficByte(String host) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, 8082), 1600);
            s.setSoTimeout(1800);
            s.getOutputStream().write(1);
            return s.getInputStream().read();
        } catch (java.io.IOException e) {
            return -1;
        }
    }

    private static void waitForTraffic(String host, int expected, long seconds) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + seconds * 1000;
        int got;
        do {
            got = trafficByte(host);
            if (got == expected) return;
            Thread.sleep(150);
        } while (android.os.SystemClock.elapsedRealtime() < until);
        assertEquals("Unexpected traffic path for " + host, expected, got);
    }

    @Test
    public void killSwitchKeepsExplicitExceptionWhenPeerDrops() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context fixture = InstrumentationRegistry.getInstrumentation().getContext();
        String offline =
                new String(
                                Panel.read(fixture.getAssets().open("tunnel.conf"), 8192),
                                StandardCharsets.UTF_8)
                        .replace("[Interface]", "[Interface]\nDNS = 1.1.1.1");
        Panel panel = Panel.get(ctx);
        var prefs = ctx.getSharedPreferences("traffic", Context.MODE_PRIVATE);
        String previous = prefs.getString("rules", null);
        panel.vault.setOrigin("https://127.0.0.1:1");
        try {
            panel.pair("Traffic test");
            JSONObject profile =
                    new JSONObject()
                            .put("format", "amneziawg-conf")
                            .put("protocol", "1")
                            .put("config", offline.replace(":51821", ":51820"))
                            .put("device", "Emulator")
                            .put("account", "Test")
                            .put("relays", new JSONArray());
            panel.vault.save(panel.state().put("profile", profile));
            prefs.edit()
                    .putString(
                            "rules",
                            new JSONObject()
                                    .put("split", true)
                                    .put("kill_switch", true)
                                    .put("sites", new JSONArray().put("10.0.2.2"))
                                    .put("site_action", "direct")
                                    .toString())
                    .commit();
            stopTunnel(ctx);
            try (ActivityScenario<MainActivity> screen =
                    ActivityScenario.launch(MainActivity.class)) {
                screen.onActivity(a -> a.routeConfirmed(profile, true));
                assertFalse("Undo started an idle VPN", TunnelService.running);
                screen.onActivity(a -> a.routeConfirmed(profile, false));
                waitForTraffic("10.77.0.1", 'T', 45);
            }
            waitForTraffic("10.0.2.2", 'D', 10);
            profile.put("config", offline);
            panel.vault.save(panel.state().put("profile", profile));
            ctx.startService(new Intent(ctx, TunnelService.class).setAction("reload"));
            waitForTraffic("10.77.0.1", -1, 35);
            for (int i = 0; i < 3; i++) {
                assertEquals('D', trafficByte("10.0.2.2"));
                assertEquals(-1, trafficByte("10.77.0.1"));
            }
            JSONObject appRules =
                    new JSONObject()
                            .put("split", true)
                            .put("kill_switch", true)
                            .put("app_action", "direct")
                            .put("android_apps", new JSONArray().put(ctx.getPackageName()));
            prefs.edit().putString("rules", appRules.toString()).commit();
            ctx.startService(new Intent(ctx, TunnelService.class).setAction("reload"));
            waitForTraffic("10.0.2.2", 'D', 20);
            appRules.put("android_apps", new JSONArray().put("com.example.someotherapp"));
            prefs.edit().putString("rules", appRules.toString()).commit();
            ctx.startService(new Intent(ctx, TunnelService.class).setAction("reload"));
            waitForTraffic("10.0.2.2", -1, 25);
            profile.put("config", offline.replace(":51821", ":51820"));
            panel.vault.save(panel.state().put("profile", profile));
            ctx.startService(new Intent(ctx, TunnelService.class).setAction("reload"));
            waitForTraffic("10.77.0.1", 'T', 45);
        } finally {
            stopTunnel(ctx);
            prefs.edit().putString("rules", previous).commit();
            panel.vault.clear();
            panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
        }
    }

    @Test
    public void lastConnectionStartsOnLaunchAndSurvivesTaskRemoval() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context fixture = InstrumentationRegistry.getInstrumentation().getContext();
        Panel panel = Panel.get(ctx);
        stopTunnel(ctx);
        String config =
                new String(
                                Panel.read(fixture.getAssets().open("tunnel.conf"), 8192),
                                StandardCharsets.UTF_8)
                        .replace(":51821", ":51820");
        boolean boot = ClientStartup.atBoot(ctx), connect = ClientStartup.autoConnect(ctx);
        try {
            ClientStartup.atBoot(ctx, false);
            ClientStartup.autoConnect(ctx, false);
            panel.vault.setOrigin("https://127.0.0.1:1");
            panel.pair("Startup test");
            panel.vault.save(
                    panel.state()
                            .put(
                                    "profile",
                                    new JSONObject()
                                            .put("format", "amneziawg-conf")
                                            .put("protocol", "1")
                                            .put("config", config)
                                            .put("device", "Startup test")
                                            .put("connection", 410)
                                            .put("account", "Test")
                                            .put("relays", new JSONArray())));
            try (var screen = ActivityScenario.launch(MainActivity.class)) {
                screen.onActivity(
                        a -> item(a.getWindow().getDecorView(), "Настройки").performClick());
                screen.onActivity(a -> item(frontWindow(), "Автозапуск").performClick());
                screen.onActivity(
                        a -> {
                            var motion = (android.widget.Switch) find(frontWindow(), android.widget.Switch.class, "Анимация подключения");
                            assertTrue(motion.isChecked());
                            motion.performClick();
                            assertFalse(a.getSharedPreferences("interface", 0).getBoolean("impulse", true));
                            motion.performClick();
                            find(frontWindow(), android.widget.Switch.class, "Запускать после")
                                    .performClick();
                            find(frontWindow(), android.widget.Switch.class, "Подключать последний")
                                    .performClick();
                        });
                assertTrue(ClientStartup.autoConnect(ctx));
                assertTrue(ClientStartup.atBoot(ctx));
                assertFalse(TunnelService.running);
            }
            try (var screen = ActivityScenario.launch(MainActivity.class)) {
                waitForTraffic("10.77.0.1", 'T', 45);
                screen.onActivity(MainActivity::finishAndRemoveTask);
            }
            assertTrue(TunnelService.running);
            waitForTraffic("10.77.0.1", 'T', 10);
            stopTunnel(ctx);
            assertFalse(AppUpdate.vpnRequested(ctx));
        } finally {
            ClientStartup.autoConnect(ctx, connect);
            ClientStartup.atBoot(ctx, boot);
            stopTunnel(ctx);
            panel.vault.clear();
            panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
        }
    }

    @Test
    public void cachedBackupCarriesTrafficAfterPrimaryFails() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        stopTunnel(ctx);
        Context fixture = InstrumentationRegistry.getInstrumentation().getContext();
        String config =
                new String(
                        Panel.read(fixture.getAssets().open("tunnel.conf"), 8192),
                        StandardCharsets.UTF_8);
        Panel panel = Panel.get(ctx);
        panel.vault.setOrigin("https://127.0.0.1:1");
        panel.pair("Emulator");
        JSONObject profile =
                new JSONObject()
                        .put("format", "amneziawg-conf")
                        .put("protocol", "1")
                        .put("config", config)
                        .put("device", "Emulator")
                        .put("account", "Test")
                        .put("relays", new JSONArray().put("10.0.2.2:51820"));
        panel.vault.save(panel.state().put("profile", profile));
        long now = System.currentTimeMillis();
        String origin = panel.vault.origin();
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().clear().commit();
        for (long offset : new long[] {62000, 31000, 0})
            BackendHealth.record(ctx, origin, "down", now - offset, now - offset);
        assertEquals("down", BackendHealth.status(ctx));
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            assertNull(VpnService.prepare(ctx));
            screen.onActivity(
                    a -> {
                        View root = a.getWindow().getDecorView();
                        View banner = root.findViewById(R.id.panel_status);
                        assertNotNull(banner);
                        assertTrue(
                                banner.getLayoutParams().height
                                        <= 48 * ctx.getResources().getDisplayMetrics().density);
                        assertNull(root.findViewById(R.id.check_connection));
                        Button dial = (Button) find(root, Button.class, "Подключить VPN");
                        a.renderNetwork(true, false);
                        View offline = find(root, android.widget.TextView.class, "Нет интернета даже без VPN");
                        assertTrue(offline.isShown() && dial.isEnabled());
                        a.renderNetwork(false, true);
                        assertTrue(find(root, Button.class, "Проверить без VPN").isShown());
                        a.renderNetwork(false, false);
                        assertFalse(offline.isShown());
                        assertTrue(dial.isShown() && dial.isEnabled() && dial.performClick());
                        assertTrue(a.findViewById(R.id.orbit_dial).isShown());
                        assertNull(find(a.getWindow().getDecorView(), ImpulseView.class, null));
                        a.openPage(1);
                        assertNotNull(find(a.getWindow().getDecorView(), ImpulseView.class, null));
                    });
            long until = android.os.SystemClock.elapsedRealtime() + 180000;
            boolean received = false;
            while (!received && android.os.SystemClock.elapsedRealtime() < until) {
                Thread.sleep(2000);
                Network vpn = panel.network(true);
                if (vpn == null) continue;
                try (Socket tcp = vpn.getSocketFactory().createSocket()) {
                    tcp.connect(new InetSocketAddress("10.77.0.1", 8081), 1000);
                    tcp.setSoTimeout(2000);
                    received = tcp.getInputStream().read() == 86;
                } catch (java.io.IOException ignored) {
                }
            }
            assertTrue("No response from the private peer through standby", received);
            var stopping = MainActivity.class.getDeclaredField("stoppingSince");
            stopping.setAccessible(true);
            screen.onActivity(a -> {
                try {
                    // Simulate a leftover animation timestamp from an earlier disconnect.
                    stopping.setLong(a, 1L);
                } catch (IllegalAccessException e) { throw new AssertionError(e); }
                View card = find(a.getWindow().getDecorView(), ImpulseView.class, null);
                View stop = find((View) card.getParent(), Button.class, "Отключить VPN");
                assertTrue(stop.isShown() && stop.isEnabled() && stop.performClick());
                assertFalse(TunnelService.running);
            });
        } finally {
            stopTunnel(ctx);
            panel.vault.clear();
            panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
        }
    }
}
