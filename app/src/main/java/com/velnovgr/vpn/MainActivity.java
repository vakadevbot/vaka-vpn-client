package com.velnovgr.vpn;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import androidx.core.content.FileProvider;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    static final int BG = 0xff100f18, CARD = 0xff1d1b28, BORDER = 0xff383544;
    static final int MUTED = 0xffb4afc2, ACCENT = 0xffc7b5ff, INK = 0xff211730;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService updateWorker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Panel panel;
    private LinearLayout root, card;
    private TextView status, code;
    private Button connect;
    private OrbitDial orbit;
    private TextView tunnelTitle;
    private volatile JSONObject workspace;
    private boolean choosingConnection, workspaceBusy;
    private volatile boolean resumed;
    private boolean checking, checkingHealth;
    private String displayedHealth = "";
    private long nextHealth;
    private Button retryConnection;
    private Updates.Release update;
    private String updateMessage = "";
    private boolean checkingUpdate;
    private Button updateButton;
    private TextView updateStatus;
    private long nextPoll, displayedRevision, awaitingConnection;
    private JSONObject displayedProfile;
    private PresetPicker picker;
    private SwipeRefreshLayout swipe;
    private TextView feedback, routeValue, routeCaption;
    private View wash;
    private boolean manualRefresh, queuedSwipe, switching;
    private String targetRoute, targetName;
    private TextView routeLabel, deviceLabel;
    private long noticeSequence;
    private Button cancelPreset;
    private String switchOperation, sentOperation;
    private volatile long switchSequence;
    private boolean undoing;

    boolean canChooseRoute(JSONObject preset) {
        return !preset.optBoolean("active") || switchOperation != null;
    }

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) visitId = saved.getString("noticeVisit", visitId);
        panel = Panel.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        BackendHealth.schedule(this);
        draw();
        checkUpdates(false);
        if (Build.VERSION.SDK_INT >= 33
                && !getPreferences(MODE_PRIVATE).getBoolean("askedAlerts", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedAlerts", true).apply();
            requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 12);
        }
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        d.setStroke(dp(1), BORDER);
        return d;
    }

    TextView label(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(8));
        parent.addView(t);
        return t;
    }

    Button button(LinearLayout parent, String title, boolean primary, Runnable fn) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        b.setMinHeight(dp(50));
        b.setTextColor(primary ? INK : Color.WHITE);
        b.setBackground(shape(primary ? ACCENT : CARD, 14));
        b.setOnClickListener(v -> fn.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        parent.addView(b, lp);
        return b;
    }

    EditText field(LinearLayout parent, String hint, String value) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setHint(hint);
        edit.setText(value);
        edit.setTextColor(Color.WHITE);
        edit.setHintTextColor(MUTED);
        edit.setBackground(shape(BG, 12));
        edit.setPadding(dp(14), dp(12), dp(14), dp(12));
        parent.addView(edit);
        return edit;
    }

    LinearLayout column(int padding) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return l;
    }

    private void draw() {
        displayedHealth = BackendHealth.status(this);
        displayedRevision = panel.revision;
        displayedProfile = null;
        cancelPreset = null;
        routeValue = null;
        routeCaption = null;
        retryConnection = null;
        orbit = null;
        tunnelTitle = null;
        status = null;
        connect = null;
        code = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        root = column(22);
        scroll.addView(root);
        FrameLayout screen = new FrameLayout(this);
        swipe = new SwipeRefreshLayout(this);
        swipe.setProgressBackgroundColorSchemeColor(CARD);
        swipe.setColorSchemeColors(ACCENT);
        swipe.addView(scroll);
        swipe.setOnRefreshListener(() -> refreshScreen(true));
        swipe.setRefreshing(manualRefresh);
        screen.addView(swipe);
        wash = new View(this);
        wash.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        wash.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x664c306c, Color.TRANSPARENT}));
        wash.setAlpha(manualRefresh ? 1f : 0f);
        screen.addView(wash, new FrameLayout.LayoutParams(-1, dp(135)));
        feedback = new TextView(this);
        feedback.setTextSize(13);
        feedback.setTextColor(Color.WHITE);
        feedback.setBackground(shape(0xff372a44, 16));
        feedback.setPadding(dp(13), dp(5), dp(13), dp(5));
        feedback.setVisibility(View.GONE);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams pill =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pill.topMargin = dp(72);
        screen.addView(feedback, pill);
        setContentView(screen);
        if (manualRefresh) refreshNotice("Обновляем…", true);
        if (Build.VERSION.SDK_INT >= 35)
            screen.setOnApplyWindowInsetsListener(
                    (v, insets) -> {
                        android.graphics.Insets bars =
                                insets.getInsets(android.view.WindowInsets.Type.systemBars());
                        v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                        return insets;
                    });
        root.setFocusableInTouchMode(true);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header);
        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.brand);
        v.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(v, dp(42), dp(42));
        TextView title = label(header, getString(R.string.app_name), 20, Color.WHITE, true);
        title.setPadding(dp(12), 0, 0, 0);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = new Button(this);
        settings.setText("⚙");
        settings.setTextSize(22);
        settings.setContentDescription("Настройки");
        settings.setBackground(shape(CARD, 14));
        settings.setOnClickListener(w -> settings(false));
        header.addView(settings, dp(52), dp(48));
        card = column(22);
        card.setBackground(shape(CARD, 22));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(30);
        root.addView(card, lp);
        try {
            JSONObject data = panel.state();
            JSONObject profile = data.optJSONObject("profile");
            displayedProfile = profile;
            if (workspace != null
                    && !data.optString("challenge").equals(workspace.optString("challenge")))
                workspace = null;
            if (picker != null && picker.isShowing()) picker.update(profile);
            if (displayedHealth.equals("down")
                    || displayedHealth.equals("offline")
                    || displayedHealth.equals("rebind")) {
                orbitHeader();
                outage(data);
            } else if (workspace != null && (choosingConnection || profile == null)) {
                deviceWorkspace(workspace);
            } else if (profile != null) {
                lp.weight = 1;
                card.setLayoutParams(lp);
                card.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
                connectionScreen(profile);
            } else if (data.has("challenge")) {
                orbitHeader();
                label(card, "Сверьте код", 30, Color.WHITE, true);
                label(card, "Откройте кабинет и подтвердите вход.", 16, MUTED, false);
                String digits =
                        data.getString("challenge")
                                .substring(0, 8)
                                .toUpperCase(java.util.Locale.ROOT);
                code =
                        label(
                                card,
                                digits.substring(0, 4) + "  " + digits.substring(4),
                                31,
                                ACCENT,
                                true);
                code.setId(R.id.pairing_code);
                code.setContentDescription("Код для сверки: " + digits);
                code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                code.setLetterSpacing(0.06f);
                code.setGravity(Gravity.CENTER);
                code.setPadding(dp(6), dp(12), dp(6), dp(12));
                code.setBackground(shape(BG, 14));
                button(
                        card,
                        "Открыть кабинет",
                        true,
                        () -> {
                            try {
                                if (System.currentTimeMillis() / 1000 - data.getLong("created")
                                        >= 600) {
                                    Uri uri = panel.pair(data.getString("name"));
                                    draw();
                                    browse(uri);
                                } else browse(Panel.pairUri(data));
                            } catch (Exception e) {
                                message("Не удалось открыть кабинет");
                            }
                        });
                button(
                        card,
                        "Начать заново",
                        false,
                        () -> confirmReset(true, () -> resetBinding(null)));
            } else {
                orbitHeader();
                label(card, "Войти в VakaVPN", 28, Color.WHITE, true);
                label(
                        card,
                        "Войдите в браузере, затем выберите устройство в приложении.",
                        16,
                        MUTED,
                        false);
                button(
                        card,
                        "Продолжить в кабинете",
                        true,
                        () -> {
                            try {
                                Uri uri = panel.pair("VakaVPN");
                                draw();
                                browse(uri);
                            } catch (Exception e) {
                                message("Не удалось начать привязку");
                            }
                        });
            }
        } catch (Exception e) {
            label(card, "Не удалось открыть сохранённый доступ", 20, Color.WHITE, true);
            button(
                    card,
                    "Привязать заново",
                    true,
                    () -> confirmReset(false, () -> resetBinding(null)));
        }
        if (update != null)
            button(root, "Установить обновление " + update.tag(), false, this::installUpdate);
    }

    private void deviceWorkspace(JSONObject view) throws Exception {
        boolean bound = view.has("device");
        label(card, bound ? view.getString("name") : "Выберите устройство", 26, Color.WHITE, true);
        org.json.JSONArray items = view.getJSONArray(bound ? "connections" : "devices");
        if (bound) label(card, "Подключения", 16, MUTED, false);
        if (items.length() == 0)
            label(card, bound ? "Пока нет подключений" : "Пока нет устройств", 16, MUTED, false);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String key = bound ? "connection" : "device";
            JSONObject args = new JSONObject().put(key, item.getLong("id"));
            button(card, item.getString("name"), false, () -> applyWorkspace(view, key, args))
                    .setEnabled(
                            !workspaceBusy
                                    && (!bound
                                            || ("Active".equals(item.optString("status"))
                                                    && com.velnovgr.vpn.Engines.vpn
                                                            .versions()
                                                            .contains(
                                                                    item.optString("protocol")))));
        }
        if (view.optBoolean("can_create_device"))
            button(
                            card,
                            "Создать устройство",
                            true,
                            () -> applyWorkspace(view, "device", new JSONObject()))
                    .setEnabled(!workspaceBusy);
        if (view.optBoolean("can_create_connection")) {
            org.json.JSONArray routes = view.getJSONArray("routes");
            if (routes.length() > 0)
                button(
                                card,
                                "Создать подключение",
                                true,
                                () -> {
                                    String[] names = new String[routes.length()];
                                    for (int i = 0; i < names.length; i++)
                                        names[i] = routes.optJSONObject(i).optString("name");
                                    new android.app.AlertDialog.Builder(this)
                                            .setTitle("Выберите маршрут")
                                            .setItems(
                                                    names,
                                                    (dialog, index) -> {
                                                        try {
                                                            JSONObject args =
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "request",
                                                                                    java.util
                                                                                            .UUID
                                                                                            .randomUUID()
                                                                                            .toString())
                                                                            .put(
                                                                                    "preset",
                                                                                    routes.getJSONObject(
                                                                                                    index)
                                                                                            .get(
                                                                                                    "id"));
                                                            applyWorkspace(
                                                                    view, "connections", args);
                                                        } catch (Exception e) {
                                                            message("Маршрут недоступен");
                                                        }
                                                    })
                                            .show();
                                })
                        .setEnabled(!workspaceBusy);
        }
        if (displayedProfile != null)
            button(
                    card,
                    "Назад",
                    false,
                    () -> {
                        choosingConnection = false;
                        draw();
                    });
    }

    private void applyWorkspace(JSONObject view, String action, JSONObject args) {
        if (workspaceBusy) return;
        if ("connection".equals(action) && TunnelService.running) {
            message("Отключите VPN перед выбором другого подключения");
            return;
        }
        workspaceBusy = true;
        draw();
        worker.execute(
                () -> {
                    String error = null;
                    boolean selected = false;
                    try {
                        panel.workspaceAction(view.getString("challenge"), action, args);
                        workspace = panel.workspace();
                        if ("connection".equals(action)) {
                            panel.refresh();
                            selected = true;
                        }
                    } catch (Exception e) {
                        error = e.getMessage();
                    }
                    String problem = error;
                    boolean done = selected;
                    runOnUiThread(
                            () -> {
                                workspaceBusy = false;
                                if (done) choosingConnection = false;
                                draw();
                                if (problem != null) message(problem);
                            });
                });
    }

    private void orbitHeader() {
        LinearLayout shell = card;
        shell.setPadding(0, 0, 0, 0);
        shell.setClipToOutline(true);
        ImageView art = new ImageView(this);
        art.setId(R.id.orbit_art);
        art.setImageResource(R.drawable.orbit_field);
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        art.setBackgroundColor(0xff17131d);
        art.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shell.addView(art, new LinearLayout.LayoutParams(-1, dp(135)));
        card = column(20);
        shell.addView(card);
    }

    private void connectionScreen(JSONObject profile) {
        card.setBackgroundColor(BG);
        card.setPadding(0, 0, 0, 0);
        String notice = panel.entryNotice();
        if (!notice.isEmpty()) {
            LinearLayout banner = column(14);
            banner.setBackground(shape(0xff30263e, 14));
            card.addView(banner);
            label(banner, "Адрес входа обновлён", 17, Color.WHITE, true);
            label(banner, notice, 14, MUTED, false);
            button(
                    banner,
                    "Понятно",
                    false,
                    () -> {
                        panel.dismissEntryNotice(notice);
                        draw();
                    });
        }
        deviceLabel =
                label(
                        card,
                        profile.optString("device") + "  ·  " + profile.optString("account"),
                        14,
                        MUTED,
                        false);
        deviceLabel.setGravity(Gravity.CENTER);
        tunnelTitle = label(card, "", 31, Color.WHITE, true);
        tunnelTitle.setGravity(Gravity.CENTER);
        status = label(card, "", 14, ACCENT, false);
        status.setGravity(Gravity.CENTER);
        orbit = new OrbitDial(this, this::toggle);
        orbit.setId(R.id.orbit_dial);
        card.addView(orbit, new LinearLayout.LayoutParams(-1, dp(284)));
        connect = orbit.button;
        card.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout details = column(16);
        details.setBackground(shape(CARD, 16));
        card.addView(details);
        routeLabel = label(details, "Текущий маршрут", 12, MUTED, false);
        routeValue = label(details, routeText(profile), 19, Color.WHITE, true);
        routeCaption = label(details, presetCaption(profile), 14, MUTED, false);
        TextView entryAddress = label(details, "", 15, ACCENT, false);
        entryAddress.setVisibility(View.GONE);
        details.setFocusable(true);
        details.setOnClickListener(
                v -> {
                    String address = TunnelService.activeEndpoint;
                    if (address.isEmpty()) address = Panel.endpoint(profile.optString("config"));
                    entryAddress.setText(
                            address.isEmpty()
                                    ? "Адрес входа неизвестен"
                                    : "Адрес входа · " + address);
                    entryAddress.setVisibility(
                            entryAddress.getVisibility() == View.VISIBLE
                                    ? View.GONE
                                    : View.VISIBLE);
                });
        if (profile.has("presets")) {
            button(details, "Сменить маршрут", false, this::openPresets);
            cancelPreset =
                    button(
                            details,
                            "Отменить переключение",
                            false,
                            () ->
                                    changePreset(
                                            profile.optString("challenge"),
                                            profile.optLong("connection"),
                                            null));
        }
        if (workspace != null)
            button(
                    card,
                    "Мои подключения",
                    false,
                    () -> {
                        choosingConnection = true;
                        draw();
                        refreshScreen(false);
                    });
        button(card, "Журнал клиента", false, this::journal);
        showStatus();
    }

    private static String routeText(JSONObject profile) {
        String route = PresetPicker.route(profile);
        return route.isEmpty() ? "По профилю кабинета" : route;
    }

    private static String presetCaption(JSONObject profile) {
        String protocol = "AmneziaWG " + profile.optString("protocol");
        var presets = profile.optJSONArray("presets");
        if (presets != null)
            for (int i = 0; i < presets.length(); i++) {
                JSONObject p = presets.optJSONObject(i);
                if (p != null && p.optBoolean("active"))
                    return p.optString("name") + "  ·  " + protocol;
            }
        return protocol;
    }

    private void openPresets() {
        if (displayedProfile == null) return;
        picker = new PresetPicker(this, displayedProfile);
        picker.setOnDismissListener(d -> picker = null);
        picker.open();
    }

    private void refreshNotice(String text, boolean ongoing) {
        long seq = ++noticeSequence;
        feedback.setText(text);
        feedback.setVisibility(View.VISIBLE);
        wash.animate().cancel();
        wash.setAlpha(1f);
        if (!ongoing) {
            if (ValueAnimator.areAnimatorsEnabled())
                wash.animate().alpha(0f).setDuration(850).start();
            else wash.setAlpha(0f);
            ui.postDelayed(
                    () -> {
                        if (seq == noticeSequence && !isDestroyed())
                            feedback.setVisibility(View.GONE);
                    },
                    5000);
        }
    }

    void changePreset(String challenge, long current, JSONObject preset) {
        if (displayedProfile == null || !displayedProfile.optBoolean("can_switch")) return;
        boolean undo = preset == null;
        if (undo && switchOperation == null) return;
        if (switchOperation == null) switchOperation = java.util.UUID.randomUUID().toString();
        String operation = switchOperation;
        long sequence = ++switchSequence;
        awaitingConnection = 0;
        undoing = undo;
        targetName = undo ? "Возвращаем прежний маршрут" : preset.optString("name");
        targetRoute = undo ? "" : PresetPicker.route(preset);
        switching = true;
        showStatus();
        worker.execute(
                () -> {
                    JSONObject result = null;
                    String failure = null;
                    try {
                        if (sequence != switchSequence) return;
                        if (undo && !operation.equals(sentOperation)) result = panel.refresh();
                        else {
                            sentOperation = operation;
                            result = panel.switchPreset(challenge, current, preset, operation);
                        }
                    } catch (Exception e) {
                        failure =
                                e instanceof java.io.IOException
                                                && e.getMessage() != null
                                                && e.getMessage().matches("(?s).*[А-Яа-яЁё].*")
                                        ? e.getMessage()
                                        : "Не удалось подтвердить смену маршрута. Проверьте связь и"
                                                + " обновите экран.";
                    }
                    JSONObject next = result;
                    String error = failure;
                    runOnUiThread(
                            () -> {
                                if (isDestroyed() || sequence != switchSequence) return;
                                switching = false;
                                undoing = false;
                                if (error != null) {
                                    nextPoll = 0;
                                    draw();
                                    message(error);
                                    return;
                                }
                                if (!TunnelService.running || undo) switchOperation = null;
                                if (TunnelService.running) {
                                    awaitingConnection = undo ? 0 : next.optLong("connection");
                                    startService(
                                            new Intent(this, TunnelService.class)
                                                    .setAction("reload"));
                                }
                                draw();
                                if (undo) refreshNotice("Прежний маршрут восстановлен", false);
                                else if (!TunnelService.running)
                                    refreshNotice("Маршрут изменён", false);
                            });
                });
    }

    private void refreshScreen(boolean manual) {
        if (manual) {
            if (manualRefresh) return;
            manualRefresh = true;
            queuedSwipe = checking;
            swipe.setRefreshing(true);
            refreshNotice("Обновляем…", true);
        }
        if (checking) return;
        checking = true;
        boolean bound = displayedProfile != null || code != null || workspace != null;
        JSONObject beforeWorkspace = workspace;
        nextPoll = SystemClock.elapsedRealtime() + (code != null ? 4_000 : 15_000);
        worker.execute(
                () -> {
                    String result;
                    boolean failed = false;
                    try {
                        if (bound) {
                            workspace = panel.workspace();
                            JSONObject fresh =
                                    workspace != null && workspace.isNull("selected")
                                            ? workspace
                                            : panel.refresh();
                            result =
                                    fresh.has("presets")
                                            ? "Маршруты обновлены"
                                            : "Профиль обновлён";
                        } else {
                            BackendHealth.check(this, true);
                            result =
                                    switch (BackendHealth.status(this)) {
                                        case "up" -> "Панель доступна";
                                        case "offline" -> "Нет сети";
                                        default -> "Связь пока не подтверждена";
                                    };
                        }
                    } catch (Panel.Pending e) {
                        result = "Ожидаем подтверждения привязки";
                    } catch (Panel.Denied e) {
                        failed = true;
                        result = "Доступ отозван";
                    } catch (Panel.ProfileStatus e) {
                        failed = true;
                        result = e.getMessage();
                    } catch (java.net.SocketTimeoutException e) {
                        failed = true;
                        result = "Панель не успела ответить. Повторите обновление.";
                    } catch (java.security.GeneralSecurityException
                            | SecurityException
                            | javax.net.ssl.SSLException e) {
                        failed = true;
                        result = "Не удалось подтвердить подлинность ответа панели";
                    } catch (java.io.IOException e) {
                        failed = true;
                        result = "Не удалось получить профиль VPN. Проверьте связь с панелью.";
                    } catch (Exception e) {
                        failed = true;
                        result = "Не удалось прочитать профиль VPN";
                    }
                    String outcome = result;
                    boolean error = failed;
                    runOnUiThread(
                            () -> {
                                checking = false;
                                if (isDestroyed()) return;
                                if (queuedSwipe) {
                                    queuedSwipe = false;
                                    manualRefresh = false;
                                    refreshScreen(true);
                                    return;
                                }
                                boolean show = manualRefresh;
                                manualRefresh = false;
                                if (!String.valueOf(beforeWorkspace)
                                                .equals(String.valueOf(workspace))
                                        || displayedRevision != panel.revision
                                        || !displayedHealth.equals(BackendHealth.status(this)))
                                    draw();
                                swipe.setRefreshing(false);
                                if (show && error) message(outcome);
                                else if (show) refreshNotice(outcome, false);
                            });
                });
    }

    private void outage(JSONObject data) {
        boolean offline = displayedHealth.equals("offline"),
                rebind = displayedHealth.equals("rebind");
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(heading);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.connection_off);
        mark.setBackground(shape(0xff30283f, 16));
        mark.setPadding(dp(9), dp(9), dp(9), dp(9));
        mark.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        heading.addView(mark, dp(44), dp(44));
        TextView title =
                label(
                        heading,
                        offline
                                ? "Нет сети"
                                : rebind
                                        ? "Подтвердите кабинет"
                                        : getString(R.string.cabinet_unavailable),
                        24,
                        Color.WHITE,
                        true);
        title.setPadding(dp(12), 0, 0, 0);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView advice =
                label(
                        card,
                        offline
                                ? "Подключитесь к Wi-Fi или мобильной сети."
                                : rebind
                                        ? "У нового кабинета другой ключ. Подтвердите вход, если"
                                                + " узнали адрес у администратора."
                                        : getString(R.string.cabinet_address_advice),
                        16,
                        MUTED,
                        false);
        advice.setPadding(0, dp(16), 0, dp(8));
        advice.setLineSpacing(dp(2), 1f);
        retryConnection =
                button(card, getString(R.string.check_again), true, () -> checkHealth(true));
        retryConnection.setId(R.id.check_connection);
        showCheckState();
        Button address =
                button(card, getString(R.string.change_address), false, () -> settings(true));
        address.setTextColor(ACCENT);
        android.util.TypedValue selectable = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, selectable, true);
        address.setBackgroundResource(selectable.resourceId);
        if (rebind)
            button(
                    card,
                    "Привязать к новому кабинету",
                    false,
                    () -> confirmReset(false, () -> resetBinding(null)));
        JSONObject cached = data.optJSONObject("profile");
        if (cached != null) {
            card = column(0);
            root.addView(card);
            connectionScreen(cached);
        }
    }

    private void showCheckState() {
        if (retryConnection == null) return;
        retryConnection.setText(
                checkingHealth ? R.string.checking_connection : R.string.check_again);
        retryConnection.setEnabled(!checkingHealth);
    }

    private void checkHealth(boolean force) {
        if (checkingHealth) return;
        checkingHealth = true;
        showCheckState();
        BackendHealth.worker.execute(
                () -> {
                    BackendHealth.check(this, force);
                    runOnUiThread(
                            () -> {
                                checkingHealth = false;
                                if (isDestroyed()) return;
                                if (!BackendHealth.status(this).equals(displayedHealth)) draw();
                                else showCheckState();
                            });
                });
    }

    private void browse(Uri uri) {
        startActivity(new Intent(Intent.ACTION_VIEW, uri));
    }

    private void message(String text) {
        ClientErrors.report(this, text);
    }

    private String visitId = java.util.UUID.randomUUID().toString();
    private long nextInbox;
    private boolean pollingInbox;
    private Dialog announcement;

    private void inbox() {
        if (pollingInbox
                || displayedProfile == null
                || announcement != null
                || errorDialog != null
                || SystemClock.elapsedRealtime() < nextInbox) return;
        String binding = displayedProfile.optString("challenge");
        if (binding.isEmpty()) return;
        pollingInbox = true;
        nextInbox = SystemClock.elapsedRealtime() + 60_000;
        updateWorker.execute(
                () -> {
                    try {
                        JSONObject visit =
                                new JSONObject().put("session", visitId).put("platform", "android");
                        Panel.Reply reply = panel.feedback(binding, "notices", visit);
                        if (reply.status() != 200) return;
                        String json =
                                new String(reply.body(), java.nio.charset.StandardCharsets.UTF_8);
                        if (json.equals("null")) return;
                        JSONObject n = new JSONObject(json);
                        if (!resumed || isDestroyed()) return;
                        String path = "notices/" + n.getInt("id");
                        Panel.Reply show = panel.feedback(binding, path + "/show", visit);
                        if (show.status() != 200
                                || !new JSONObject(
                                                new String(
                                                        show.body(),
                                                        java.nio.charset.StandardCharsets.UTF_8))
                                        .optBoolean("show")) return;
                        runOnUiThread(
                                () -> {
                                    if (!resumed
                                            || isDestroyed()
                                            || displayedProfile == null
                                            || !binding.equals(
                                                    displayedProfile.optString("challenge")))
                                        return;
                                    Dialog dialog = new Dialog(this);
                                    announcement = dialog;
                                    LinearLayout body = column(22);
                                    body.setBackground(shape(CARD, 20));
                                    noticeArt(body, false);
                                    label(body, "Сообщение администратора", 13, ACCENT, true);
                                    label(body, n.optString("title"), 24, Color.WHITE, true);
                                    label(body, n.optString("body"), 16, MUTED, false);
                                    button(
                                            body,
                                            "Прочитано",
                                            true,
                                            () -> {
                                                ClientFeedback.enqueue(
                                                        this, binding, path + "/read", visit);
                                                dialog.dismiss();
                                            });
                                    dialog.setOnDismissListener(
                                            ignored -> {
                                                announcement = null;
                                                nextInbox = 0;
                                            });
                                    showDialog(dialog, body);
                                    var win = dialog.getWindow();
                                    if (win != null) {
                                        win.setGravity(Gravity.BOTTOM);
                                        win.setLayout(-1, -2);
                                    }
                                });
                    } catch (Exception ignored) {
                    } finally {
                        runOnUiThread(() -> pollingInbox = false);
                    }
                });
    }

    private void noticeArt(LinearLayout body, boolean failure) {
        ImageView art = new ImageView(this);
        art.setImageResource(failure ? R.drawable.notice_failure : R.drawable.notice_bell);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        body.addView(art, new LinearLayout.LayoutParams(-1, dp(100)));
    }

    private boolean hasAlternativeRoute() {
        if (displayedProfile == null || !displayedProfile.optBoolean("can_switch")) return false;
        var choices = displayedProfile.optJSONArray("presets");
        if (choices != null)
            for (int i = 0; i < choices.length(); i++) {
                var p = choices.optJSONObject(i);
                if (p != null
                        && !p.optBoolean("active")
                        && Engines.vpn.versions().contains(p.optString("protocol"))) return true;
            }
        return false;
    }

    private Dialog errorDialog;
    private TextView errorText;
    private boolean errorIsTunnelFailure;

    void showClientError(String text) {
        boolean tunnelFailure = text.startsWith("Извините, не удалось подключиться");
        if (errorDialog != null && errorDialog.isShowing()) {
            if (tunnelFailure == errorIsTunnelFailure) {
                errorText.setText(text);
                return;
            }
            errorDialog.setOnDismissListener(null);
            errorDialog.dismiss();
        }
        errorIsTunnelFailure = tunnelFailure;
        Dialog dialog = new Dialog(this);
        errorDialog = dialog;
        LinearLayout body = column(22);
        body.setBackground(shape(CARD, 20));
        noticeArt(body, true);
        label(body, "VakaVPN", 13, ACCENT, true);
        label(
                body,
                tunnelFailure ? "Не удалось подключиться" : "Не удалось выполнить действие",
                23,
                Color.WHITE,
                true);
        errorText = label(body, text, 16, MUTED, false);
        if (tunnelFailure && hasAlternativeRoute()) {
            button(
                    body,
                    "Выбрать маршрут",
                    true,
                    () -> {
                        dialog.dismiss();
                        openPresets();
                    });
            button(body, "Закрыть", false, dialog::dismiss);
        } else button(body, "Понятно", true, dialog::dismiss);
        dialog.setOnDismissListener(
                ignored -> {
                    if (errorDialog == dialog) {
                        if (resumed) ClientErrors.dismiss(this);
                        errorDialog = null;
                        errorText = null;
                    }
                });
        showDialog(dialog, body);
    }

    private boolean awaitingConsent;
    private long startRequestedUntil;

    private void startTunnel() {
        startRequestedUntil = android.os.SystemClock.elapsedRealtime() + 10_000;
        try {
            startForegroundService(new Intent(this, TunnelService.class));
        } catch (RuntimeException failure) {
            startRequestedUntil = 0;
            showStatus();
            message("Не удалось запустить VPN");
        }
    }

    private void journal() {
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(20);
        body.setBackground(shape(CARD, 20));
        label(body, "Журнал клиента", 23, Color.WHITE, true);
        button(
                body,
                "Экспортировать журнал",
                true,
                () -> {
                    Intent save =
                            new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TITLE, "VakaVPN-log.txt");
                    startActivityForResult(save, 14);
                });
        String events = ClientJournal.text(this);
        label(body, events.isEmpty() ? "Пока нет событий" : events, 14, MUTED, false);
        button(body, "Закрыть", false, dialog::dismiss);
        showDialog(dialog, body);
    }

    private void toggle() {
        if (awaitingConsent
                || (!TunnelService.running
                        && startRequestedUntil > android.os.SystemClock.elapsedRealtime())) return;
        if (TunnelService.running) {
            stopService(new Intent(this, TunnelService.class));
            return;
        }
        ClientJournal.add(this, "Запрошено подключение VPN");
        Intent request = VpnService.prepare(this);
        if (orbit != null) orbit.state(true, false);
        if (request != null) {
            awaitingConsent = true;
            startActivityForResult(request, 10);
        } else startTunnel();
        showStatus();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 14 && result == RESULT_OK && data != null && data.getData() != null) {
            try (var stream = getContentResolver().openOutputStream(data.getData(), "wt")) {
                if (stream == null) throw new java.io.IOException();
                stream.write(
                        ClientJournal.text(this).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception failure) {
                message("Не удалось сохранить журнал");
            }
        }
        if (request == 10) {
            awaitingConsent = false;
            if (result == RESULT_OK) startTunnel();
            showStatus();
        }
        if (request == 11 && getPackageManager().canRequestPackageInstalls()) installUpdate();
    }

    private void showStatus() {
        if (connect != null) {
            if (TunnelService.running) startRequestedUntil = 0;
            boolean requested =
                    awaitingConsent
                            || startRequestedUntil > android.os.SystemClock.elapsedRealtime();
            boolean active = TunnelService.running || requested;
            long since = TunnelService.connectedSince;
            boolean waiting =
                    awaitingConnection != 0
                            && active
                            && (TunnelService.verifiedConnection != awaitingConnection
                                    || (displayedProfile != null
                                            && !TunnelService.routeKey(displayedProfile)
                                                    .equals(TunnelService.verifiedRoute))
                                    || since == 0);
            if (awaitingConnection != 0 && !waiting) {
                switchOperation = null;
                awaitingConnection = 0;
                if (displayedProfile != null && routeValue != null) {
                    routeValue.setText(routeText(displayedProfile));
                    routeCaption.setText(presetCaption(displayedProfile));
                }
                refreshNotice("Маршрут изменён", false);
            }
            if ((switching || waiting) && routeValue != null && targetName != null) {
                routeValue.setText(
                        waiting && displayedProfile != null
                                ? routeText(displayedProfile)
                                : targetRoute.isEmpty() ? targetName : targetRoute);
                routeCaption.setText(targetName);
            }
            boolean changing = switching || waiting;
            if (routeLabel != null)
                routeLabel.setText(changing ? "Выбранный маршрут" : "Текущий маршрут");
            if (cancelPreset != null) {
                cancelPreset.setVisibility(switchOperation != null ? View.VISIBLE : View.GONE);
                cancelPreset.setEnabled(!undoing);
            }
            if (deviceLabel != null && displayedProfile != null)
                deviceLabel.setText(
                        changing
                                ? "Переключаем маршрут"
                                : displayedProfile.optString("device")
                                        + "  ·  "
                                        + displayedProfile.optString("account"));
            boolean verified = active && since > 0 && !changing;
            if (orbit != null) {
                orbit.state(active || changing, verified);
                tunnelTitle.setText(
                        changing
                                ? targetName
                                : verified
                                        ? "VPN подключён"
                                        : active ? "Подключение VPN" : "VPN выключен");
            }
            if (verified && orbit != null) {
                long seconds = (android.os.SystemClock.elapsedRealtime() - since) / 1000;
                status.setText(
                        android.text.format.DateUtils.formatElapsedTime(seconds)
                                + "  ·  "
                                + TunnelService.status);
            } else
                status.setText(
                        changing
                                ? (waiting && TunnelService.appliedConnection == awaitingConnection
                                        ? "Проверяем интернет через VPN…"
                                        : "Устанавливаем соединение…")
                                : !active && orbit != null
                                        ? "Готов к подключению"
                                        : requested ? "Запускаем VPN…" : TunnelService.status);
            connect.setText(
                    TunnelService.running
                            ? "Отключить VPN"
                            : requested ? "Подключаем…" : "Подключить VPN");
        }
    }

    private void resetBinding(Dialog settings) {
        if (settings != null) settings.dismiss();
        stopService(new Intent(this, TunnelService.class));
        ++switchSequence;
        switchOperation = null;
        awaitingConnection = 0;
        undoing = switching = false;
        synchronized (panel) {
            panel.vault.clear();
        }
        nextPoll = 0;
        draw();
        checkHealth(true);
    }

    private void confirmReset(boolean pending, Runnable confirm) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout body = column(24);
        body.setBackground(shape(CARD, 20));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_restart);
        icon.setPadding(dp(10), dp(10), dp(10), dp(10));
        icon.setBackground(shape(0xff373044, 14));
        icon.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(icon, dp(44), dp(44));
        String title = pending ? "Начать привязку заново?" : "Сбросить привязку?";
        dialog.setTitle(title);
        TextView heading = label(body, title, 23, Color.WHITE, true);
        heading.setPadding(0, dp(16), 0, dp(6));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        label(
                body,
                pending
                        ? "Текущий код перестанет использоваться. Вы сможете подтвердить новый код"
                                + " в кабинете."
                        : "Сохранённый профиль будет удалён с этого устройства. Активный VPN"
                                + " отключится.",
                16,
                MUTED,
                false);
        button(
                body,
                pending ? "Начать заново" : "Сбросить привязку",
                true,
                () -> {
                    dialog.dismiss();
                    confirm.run();
                });
        button(body, "Отмена", false, dialog::dismiss);
        showDialog(dialog, body);
    }

    private void showDialog(Dialog dialog, LinearLayout body) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        dialog.setContentView(scroll);
        android.view.Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        int width = getWindow().getDecorView().getWidth();
        window.setLayout(Math.min(dp(392), width - dp(32)), -2);
    }

    private void settings(boolean addressOnly) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = column(22);
        box.setFocusableInTouchMode(true);
        box.setBackground(shape(CARD, 20));
        String title = addressOnly ? "Новый адрес" : "Настройки";
        dialog.setTitle(title);
        label(box, title, 26, Color.WHITE, true);
        label(box, "VakaVPN · Версия " + BuildConfig.VERSION_NAME, 15, ACCENT, true);
        if (!addressOnly) {
            updateButton =
                    button(
                            box,
                            "Проверить обновления",
                            false,
                            () -> {
                                if (update != null) installUpdate();
                                else checkUpdates(true);
                            });
            updateStatus = label(box, "", 14, MUTED, false);
            updateStatus.setAccessibilityLiveRegion(
                    android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            updateControls();
            dialog.setOnDismissListener(
                    ignored -> {
                        updateButton = null;
                        updateStatus = null;
                    });
        }
        TextView addressHeading =
                label(box, "HTTPS-адрес панели управления", 15, Color.WHITE, true);
        addressHeading.setPadding(0, dp(18), 0, dp(8));
        EditText url = field(box, "https://", panel.vault.origin());
        button(box, "Адрес разработчиков", false, () -> url.setText(panel.vault.recommended()));
        if (!addressOnly)
            button(
                    box,
                    "Сбросить привязку",
                    false,
                    () -> confirmReset(false, () -> resetBinding(dialog)));
        Button save = button(box, "Сохранить", true, () -> {});
        button(box, "Закрыть", false, dialog::dismiss);
        save.setOnClickListener(
                v -> {
                    try {
                        String address = Panel.origin(url.getText().toString());
                        if (address.equals(panel.vault.origin())) {
                            dialog.dismiss();
                            checkHealth(true);
                            return;
                        }
                        save.setEnabled(false);
                        BackendHealth.worker.execute(
                                () -> {
                                    try {
                                        JSONObject proof = BackendHealth.probe(panel, address);
                                        synchronized (panel) {
                                            panel.vault.setOrigin(address);
                                            panel.adopt(address, proof);
                                        }
                                        runOnUiThread(
                                                () -> {
                                                    if (!isDestroyed()) {
                                                        dialog.dismiss();
                                                        checkHealth(true);
                                                    }
                                                });
                                    } catch (Exception e) {
                                        runOnUiThread(
                                                () -> {
                                                    if (!isDestroyed()) {
                                                        url.setError(
                                                                "Панель по этому адресу не"
                                                                        + " ответила");
                                                        save.setEnabled(true);
                                                    }
                                                });
                                    }
                                });
                    } catch (Exception e) {
                        url.setError("Введите HTTPS-адрес панели управления");
                    }
                });
        showDialog(dialog, box);
    }

    private void updateControls() {
        if (updateButton == null) return;
        updateButton.setEnabled(!checkingUpdate);
        updateButton.setText(
                checkingUpdate
                        ? "Проверяем GitHub…"
                        : update == null ? "Проверить обновления" : "Установить " + update.tag());
        updateStatus.setText(updateMessage);
        updateStatus.setVisibility(
                updateMessage.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void checkUpdates(boolean manual) {
        if (checkingUpdate) return;
        checkingUpdate = true;
        updateMessage = "";
        updateControls();
        updateWorker.execute(
                () -> {
                    try {
                        Updates.Release release = Updates.latest(Updates::open);
                        runOnUiThread(
                                () -> {
                                    if (isDestroyed()) return;
                                    checkingUpdate = false;
                                    boolean changed = !java.util.Objects.equals(update, release);
                                    update = release;
                                    updateMessage =
                                            release == null
                                                    ? "Установлена последняя версия"
                                                    : "Доступно обновление " + release.tag();
                                    updateControls();
                                    if (changed) draw();
                                });
                    } catch (Exception e) {
                        runOnUiThread(
                                () -> {
                                    if (isDestroyed()) return;
                                    checkingUpdate = false;
                                    updateMessage = Updates.error(e);
                                    if (manual) message(updateMessage);
                                    updateControls();
                                });
                    }
                });
    }

    private void installUpdate() {
        if (update == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            startActivityForResult(
                    new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())),
                    11);
            return;
        }
        Updates.Release release = update;
        updateMessage = "Загружаем обновление…";
        updateControls();
        updateWorker.execute(
                () -> {
                    try {
                        File apk = Updates.download(this, release);
                        Uri uri =
                                FileProvider.getUriForFile(
                                        this, getPackageName() + ".updates", apk);
                        runOnUiThread(
                                () ->
                                        startActivity(
                                                new Intent(Intent.ACTION_VIEW)
                                                        .setDataAndType(
                                                                uri,
                                                                "application/vnd.android.package-archive")
                                                        .addFlags(
                                                                Intent
                                                                        .FLAG_GRANT_READ_URI_PERMISSION)));
                    } catch (Exception e) {
                        runOnUiThread(() -> message("Не удалось загрузить и проверить APK"));
                    }
                });
    }

    private final Runnable tick =
            new Runnable() {
                public void run() {
                    if (!resumed) return;
                    showStatus();
                    inbox();
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now >= nextHealth) {
                        nextHealth = now + 60_000;
                        checkHealth(false);
                    }
                    if (displayedRevision != panel.revision
                            || !BackendHealth.status(MainActivity.this).equals(displayedHealth))
                        draw();
                    if (!checking
                            && !switching
                            && (code != null || connect != null)
                            && now >= nextPoll) refreshScreen(false);
                    ui.postDelayed(this, 1000);
                }
            };

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        ClientErrors.resume(this);
        ClientFeedback.flush(this);
        TunnelService.foregroundPolling = true;
        nextPoll = 0;
        nextHealth = android.os.SystemClock.elapsedRealtime() + 60_000;
        checkHealth(true);
        ui.post(tick);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("noticeVisit", visitId);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ClientErrors.pause(this);
        if (errorDialog != null && errorDialog.isShowing()) {
            String pending = errorText.getText().toString();
            errorDialog.dismiss();
            ClientErrors.report(this, pending);
        }
        TunnelService.foregroundPolling = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        updateWorker.shutdownNow();
        super.onDestroy();
    }
}
