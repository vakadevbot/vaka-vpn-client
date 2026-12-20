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

import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    static final int BG = 0xff111017, CARD = 0xff1b1922, BORDER = 0xff35313f;
    static final int MUTED = 0xffa9a4b5, ACCENT = 0xffd7b4ff, INK = 0xff211730;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService routeWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService updateWorker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Panel panel;
    DeviceBindingApi deviceApi;
    interface ProfileLoader { JSONObject load(String binding, long id) throws Exception; }
    ProfileLoader selectedProfile;
    private record ConnectionChoice(long id, String name, boolean connectAfter) {}
    private ConnectionChoice connectionChoice;
    private String selectionBinding, selectionStatus;
    private boolean selectionAccepted;
    private JSONObject retrySelection;
    private volatile boolean cancellingSelection;
    private long previousConnection;
    private boolean previousRunning, stoppedDuringSelection;
    private LinearLayout root, card;
    private TextView status, code;
    private Button connect;
    private OrbitDial orbit;
    private TextView tunnelTitle;
    private volatile JSONObject workspace;
    private boolean choosingConnection, workspaceBusy;
    private volatile boolean resumed;
    private boolean checking, checkingHealth, probingConnection;
    private final ExecutorService probeWorker = Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> backgroundProbe;
    private volatile long probeSequence;
    private long observedNetwork;
    private String displayedHealth = "";
    private long nextHealth;
    private Updates.Release update;
    private String updateMessage = "";
    private boolean checkingUpdate;
    private Button updateButton, updateBanner, checkButton;
    private long stoppingSince;
    private TextView updateStatus;
    private TextView latestVersion;
    private String checkedTag;

    private String latestTag() {
        JSONObject view = workspace;
        return Updates.latestTag(
                checkedTag, update == null ? null : update.tag(),
                view == null ? null : view.optString("client_release"),
                displayedProfile == null ? null : displayedProfile.optString("client_release"));
    }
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

    private boolean launchPending;
    private Switch startupConnect;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) visitId = saved.getString("noticeVisit", visitId);
        launchPending = saved == null;
        panel = Panel.get(this);
        deviceApi = panel;
        selectedProfile = (binding, id) -> panel.selectedProfile(binding, id, () -> cancellingSelection && id != previousConnection);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        BackendHealth.schedule(this);
        draw();
        checkUpdates(UpdateTrigger.STARTUP);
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
        b.setMinHeight(dp(44));
        b.setMinimumHeight(dp(44));
        b.setTextSize(15);
        b.setStateListAnimator(null);
        b.setTextColor(primary ? INK : Color.WHITE);
        b.setBackground(shape(primary ? ACCENT : CARD, 14));
        b.setOnClickListener(v -> fn.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        parent.addView(b, lp);
        return b;
    }

    void segment(Button chip, boolean selected) {
        chip.setPadding(dp(4), 0, dp(4), 0);
        chip.setTextSize(13);
        chip.setMinimumHeight(0);
        chip.setMinHeight(0);
        chip.setTextColor(selected ? 0xfff7e6ff : MUTED);
        chip.setSelected(selected);
        chip.setBackground(shape(selected ? 0xff493952 : 0xff1a171f, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1);
        lp.setMargins(dp(1), dp(5), dp(1), dp(5));
        chip.setLayoutParams(lp);
    }

    Button compactAction(LinearLayout parent, String title, Runnable action) {
        Button b = button(parent, title, false, action);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(13);
        b.setPadding(dp(9), 0, dp(9), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(38)));
        return b;
    }

    Button destructiveButton(LinearLayout parent, String title, Runnable action) {
        Button b = button(parent, title, false, action);
        b.setTextColor(0xffffb3ac);
        b.setBackground(shape(Color.TRANSPARENT, 12));
        b.setCompoundDrawablesWithIntrinsicBounds(R.drawable.orbita_trash, 0, 0, 0);
        b.setCompoundDrawablePadding(dp(8));
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return b;
    }

    EditText field(LinearLayout parent, String hint, String value) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setHint(hint);
        edit.setText(value);
        edit.setTextColor(Color.WHITE);
        edit.setHintTextColor(MUTED);
        edit.setTextSize(15);
        edit.setBackground(shape(0xff1a171f, 11));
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

    private final FirstRunGuide guide = new FirstRunGuide(this);

    int guideStep() {
        return guide.step();
    }

    private void guideProgress(int from, int to) {
        if (guide.step() == from) {
            guide.set(to);
            ui.post(this::draw);
        }
    }

    private void guideAction(int step) {
        switch (step) {
            case -2 -> draw();
            case 0 -> {
                guide.set(1);
                draw();
            }
            case 1 -> {
                if (workspace != null && workspace.has("device")) {
                    guide.set(2);
                    openPage(1);
                    draw();
                }
            }
            case 2 -> {
                if (workspace != null
                        && workspace.optBoolean("can_create_connection")
                        && workspace.optJSONArray("routes") != null
                        && workspace.optJSONArray("routes").length() > 0) {
                    showCreatePicker(workspace);
                } else if (displayedProfile != null) guideProgress(2, 3);
                else openPage(1);
            }
            case 3 -> trafficPage(false);
            case 4 -> startupPage();
            case 5 -> {
                if (displayedProfile == null || currentUnavailable()) openPage(1);
                else if (TunnelService.connectedSince > 0) guideProgress(5, 6);
                else {
                    openPage(0);
                    if (!TunnelService.running) connectTunnel();
                }
            }
            case 6 -> {
                if (displayedProfile != null) showRouteDetails(displayedProfile);
            }
            case 7 -> {
                openPage(2);
                if (page == 2 && displayedProfile != null) guideProgress(7, 8);
            }
            case 8 -> {
                guide.set(-1);
                draw();
            }
            default -> {}
        }
    }

    private String chosenRouteKey, routeQuery = "";
    private int page;
    private ScrollView connectionScroll;
    private long glowStarted, glowEnded;
    private long highlightedId, finishedId;
    private boolean catalogOpen;
    private final ServiceChecks serviceChecks = new ServiceChecks();

    void openRouteCatalog() {
        openPage(0);
        catalogOpen = true;
        draw();
    }

    private void enterPage(View view, int direction) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        view.animate().cancel();
        view.setTranslationX(dp(20) * direction);
        view.setAlpha(.45f);
        view.animate()
                .translationX(0)
                .alpha(1)
                .setDuration(250)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
    }

    private float downX, downY;
    private static final String[] PAGES = {"VPN", "Подключения", "Сервисы"};

    private void homeShortcut(ImageView mark, TextView label) {
        View.OnClickListener home =
                v -> {
                    closeDetails();
                    choosingConnection = false;
                    if (page == 0 && !catalogOpen) draw();
                    else openPage(0);
                };
        mark.setOnClickListener(home);
        label.setContentDescription("VakaVPN · На главный экран");
        label.setFocusable(true);
        label.setOnClickListener(home);
    }

    void openPage(int value) {
        if (value < 0 || value >= PAGES.length) return;
        if (page == value && !catalogOpen) return;
        catalogOpen = false;
        int direction = Integer.compare(value, page);
        chosenRouteKey = null;
        routeQuery = "";
        page = value;
        if (value == 1 && guide.step() == 1 && workspace != null && workspace.has("device"))
            guide.set(2);
        if (value == 2 && guide.step() == 7 && displayedProfile != null) guide.set(8);
        if (value == 2) serviceChecks.entered();
        choosingConnection = false;
        draw();
        enterPage(card, direction);
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
        } else if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP
                && displayedProfile != null) {
            float dx = event.getX() - downX, dy = event.getY() - downY;
            int next = page + (dx < 0 ? 1 : -1);
            if (Math.abs(dx) > dp(48)
                    && Math.abs(dx) > Math.abs(dy) * 1.6f
                    && next >= 0
                    && next < PAGES.length) {
                android.view.MotionEvent cancel = android.view.MotionEvent.obtain(event);
                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                openPage(next);
                return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private void navigation() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        root.addView(row);
        for (int i = 0; i < PAGES.length; i++) {
            int index = i;
            FrameLayout dot = new FrameLayout(this);
            dot.setContentDescription(PAGES[i]);
            dot.setFocusable(true);
            dot.setSelected(i == page);
            dot.setOnClickListener(v -> openPage(index));
            View indicator = new View(this);
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(i == page ? ACCENT : 0xff635e70);
            fill.setCornerRadius(dp(4));
            indicator.setBackground(fill);
            dot.addView(
                    indicator,
                    new FrameLayout.LayoutParams(dp(i == page ? 15 : 5), dp(5), Gravity.CENTER));
            row.addView(dot, dp(36), dp(44));
        }
    }

    private void draw() {
        displayedHealth = BackendHealth.status(this);
        displayedRevision = panel.revision;
        displayedProfile = null;
        cancelPreset = null;
        routeValue = null;
        routeCaption = null;
        orbit = null;
        tunnelTitle = null;
        status = null;
        connect = null;
        impulse = null;
        impulseAction = null;
        impulseStatus = null;
        code = null;
        ScrollView scroll = new ScrollView(this);
        if (page == 1 && connectionScroll != null) {
            int offset = connectionScroll.getScrollY();
            scroll.post(() -> scroll.scrollTo(0, offset));
        }
        connectionScroll = page == 1 ? scroll : null;
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        root = column(22);
        scroll.addView(root);
        FrameLayout screen = new FrameLayout(this);
        swipe = new SwipeRefreshLayout(this);
        swipe.setProgressBackgroundColorSchemeColor(CARD);
        swipe.setColorSchemeColors(ACCENT);
        swipe.addView(scroll);
        swipe.setOnRefreshListener(() -> {
            checkOnRefresh.run();
            refreshScreen(true);
        });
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
        v.setImageResource(R.drawable.orbita_mark);
        v.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(v, dp(24), dp(24));
        TextView title = label(header, getString(R.string.app_name), 17, Color.WHITE, true);
        title.setPadding(dp(12), 0, 0, 0);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton settings = new ImageButton(this);
        settings.setImageResource(R.drawable.orbita_gear);
        settings.setContentDescription("Настройки");
        settings.setPadding(dp(9), dp(9), dp(9), dp(9));
        settings.setBackground(shape(CARD, 12));
        settings.setOnClickListener(w -> settings(false));
        header.addView(settings, dp(40), dp(40));
        homeShortcut(v, title);
        card = column(22);
        card.setBackground(shape(CARD, 22));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(30);
        root.addView(card, lp);
        try {
            JSONObject data = panel.state();
            JSONObject profile = data.optJSONObject("profile");
            String previousAccess = trafficAccess();
            displayedProfile = profile;
            if (!previousAccess.equals(trafficAccess())) closeDetails();
            if ("hidden".equals(trafficAccess()) && guideStep()==3) guideProgress(3,4);
            if (workspace != null
                    && !data.optString("challenge").equals(workspace.optString("challenge")))
                workspace = null;
            JSONObject saved = profile != null && (page == 1 || page == 2 || choosingConnection)
                    ? panel.vault.screens(data) : new JSONObject();
            JSONObject visibleWorkspace = workspace != null ? workspace : saved.optJSONObject("view");
            if (selectionBinding != null && !selectionBinding.equals(data.optString("challenge")))
                clearSelection();
            if (picker != null && picker.isShowing()) picker.update(workspace);
            boolean unavailable =
                    displayedHealth.equals("down")
                            || displayedHealth.equals("offline")
                            || displayedHealth.equals("rebind");
            if (saved.has("updated") && (unavailable || workspace == null || !"up".equals(displayedHealth)))
                label(card, "Список обновлён " + java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(
                        new java.util.Date(saved.optLong("updated"))), 13, MUTED, false);
            if (unavailable) {
                String caption =
                        switch (displayedHealth) {
                            case "offline" -> "Нет сети";
                            case "rebind" -> "Проверьте адрес панели";
                            default -> getString(R.string.cabinet_unavailable);
                        };
                Button info = button(root, caption + "　›", false, this::outageDetails);
                info.setId(R.id.panel_status);
                info.setTextSize(14);
                info.setSingleLine(true);
                info.setMinHeight(dp(44));
                info.setMinimumHeight(dp(44));
                root.removeView(info);
                root.addView(
                        info, root.indexOfChild(card), new LinearLayout.LayoutParams(-1, dp(44)));
            }
            boolean inline = visibleWorkspace != null && (page == 1 || choosingConnection || profile == null)
                    && hasPendingRow(visibleWorkspace);
            if (connectionChoice != null && !inline) {
                LinearLayout banner = column(10);
                banner.setBackground(shape(CARD, 14));
                root.addView(banner, root.indexOfChild(card), new LinearLayout.LayoutParams(-1, -2));
                if (page == 1 || profile == null || choosingConnection) addImpulse(banner);
                else label(banner, selectionStatus, 14, MUTED, false);
                if (!workspaceBusy)
                    button(banner, "Повторить загрузку", false, () -> refreshScreen(true));
                if (!cancellingSelection)
                    button(banner, "Отменить переключение", false, this::cancelSelection);
            }
            if (selectionBinding != null && connectionChoice == null) {
                label(card, "Выбор устройства", 26, Color.WHITE, true);
                if (workspaceBusy) {
                    ProgressBar spinner = new ProgressBar(this);
                    spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ACCENT));
                    card.addView(spinner, dp(30), dp(30));
                }
                label(card, selectionStatus, 16, MUTED, false)
                        .setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                if (!workspaceBusy)
                    button(card, "Повторить загрузку", false, () -> refreshScreen(true));
            } else if (visibleWorkspace != null
                    && (page == 1 || choosingConnection || profile == null)) {
                lp.weight = 1;
                card.setLayoutParams(lp);
                card.setBackgroundColor(BG);
                card.setPadding(0, 0, 0, 0);
                if (connectionChoice == null || inline) addImpulse(card);
                deviceWorkspace(visibleWorkspace);
            } else if (profile != null) {
                lp.weight = 1;
                card.setLayoutParams(lp);
                card.setGravity(page == 0 ? Gravity.CENTER_VERTICAL : Gravity.TOP);
                if (page == 1) {
                    if (connectionChoice == null) addImpulse(card);
                    label(card, "Список подключений пока недоступен", 18, MUTED, false);
                }
                else connectionScreen(profile, visibleWorkspace, data, saved);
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
        guide.render(
                root,
                workspace,
                displayedProfile,
                page,
                this::guideAction,
                () -> {
                    guide.set(-1);
                    draw();
                });
        if (displayedProfile != null) navigation();
        updateBanner = null;
        if (update != null) {
            Button install =
                    button(
                            root,
                            "Установить обновление " + update.tag(),
                            false,
                            this::installUpdate);
            root.removeView(install);
            root.addView(install, 1);
            updateBanner = install;
            updateControls();
        }
    }

    private boolean selectable(String binding, JSONObject item) {
        return item.optBoolean("can_attempt", item.optBoolean("available", true) || item.optBoolean("probe_available"))
                && "Active".equals(item.optString("status"))
                && Panel.versions().contains(item.optString("protocol"));
    }

    private boolean currentUnavailable() {
        if (!"up".equals(displayedHealth) || workspace == null || displayedProfile == null)
            return false;
        org.json.JSONArray rows = workspace.optJSONArray("connections");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && row.optLong("id") == displayedProfile.optLong("connection"))
                return !selectable(workspace.optString("challenge"), row);
        }
        return false;
    }

    private boolean hasPendingRow(JSONObject view) {
        if (connectionChoice == null || !workspaceBusy || !view.has("device")) return false;
        JSONArray items = view.optJSONArray("connections");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null && item.optLong("id") == connectionChoice.id()) return true;
        }
        return false;
    }

    private void switchingRow(LinearLayout row) {
        row.setClickable(false);
        row.setFocusable(false);
        row.setContentDescription(null);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.removeViewAt(2);
        LinearLayout copy = (LinearLayout) row.getChildAt(1);
        while (copy.getChildCount() > 1) copy.removeViewAt(1);
        TextView state = label(copy, cancellingSelection ? "Отменяем…" : "Переключаем…", 13, 0xffead6ff, false);
        state.setPadding(0, dp(3), 0, 0);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!cancellingSelection) {
            Button cancel = button(row, "Отменить", false, this::cancelSelection);
            cancel.setContentDescription("Отменить переключение");
            cancel.setTextSize(13);
            cancel.setTextColor(0xffeedcff);
            cancel.setBackground(shape(0x99291a3d, 12));
            cancel.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        }
        if (motionEnabled()) SwitchGlow.attach(row, dp(14), dp(1), glowStarted);
        else row.setBackground(shape(0xff432561,14));
    }

    private void deviceWorkspace(JSONObject view) throws Exception {
        boolean bound = view.has("device");
        label(card, bound ? "Подключения" : "Мои устройства", 26, Color.WHITE, true);
        org.json.JSONArray items = view.getJSONArray(bound ? "connections" : "devices");
        if (bound) {
            Button device =
                    button(
                            card,
                            view.getString("name") + "  ⌄",
                            false,
                            () -> {
                                Dialog info = new Dialog(this);
                                LinearLayout content = column(0);
                                label(content, "Мои устройства", 25, Color.WHITE, true);
                                choiceRow(
                                        content,
                                        view.optString("name"),
                                        "Выбрано",
                                        true,
                                        R.drawable.orbita_phone,
                                        info::dismiss);
                                button(
                                        content,
                                        "Сменить устройство",
                                        false,
                                        () ->
                                                confirmReset(
                                                        false,
                                                        () -> {
                                                            info.dismiss();
                                                            resetBinding(null);
                                                        }));
                                showPage(info, content, "Подключения");
                            });
            device.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(42)));
        }
        if (bound) RouteReviews.rows(this, card, view.optJSONArray("reviews"));
        if (items.length() == 0
                && (view.optJSONArray("reviews") == null
                        || view.optJSONArray("reviews").length() == 0))
            label(card, bound ? "Пока нет подключений" : "Пока нет устройств", 16, MUTED, false);
        boolean switching = hasPendingRow(view);
        long now = SystemClock.elapsedRealtime();
        if (switching && highlightedId != connectionChoice.id()) {
            highlightedId = connectionChoice.id();
            glowStarted = now;
        } else if (!switching && highlightedId != 0) {
            finishedId = highlightedId;
            highlightedId = 0;
            glowEnded = now;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String key = bound ? "connection" : "device";
            JSONObject args = new JSONObject().put(key, item.getLong("id"));
            boolean selected = bound && item.optLong("id") == (connectionChoice != null
                    ? previousConnection : displayedProfile != null
                            ? displayedProfile.optLong("connection", view.optLong("selected")) : view.optLong("selected"));
            String path = PresetPicker.route(item);
            JSONArray hops = item.optJSONArray("route");
            if (hops != null && hops.length() > 2)
                path = hops.optString(0) + " → " + hops.optString(hops.length()-1);
            String subtitle =
                    bound
                            ? (path.isEmpty() ? Panel.protocolName(item.optString("protocol")) : path)
                            : "";
            boolean available = !bound || selectable(view.optString("challenge"), item);
            boolean verified = item.has("probe_expires_at") && panel.canUseGrant(view.optString("challenge"), item);
            boolean warning = bound && available && (!item.optBoolean("available", true)
                    || item.has("probe_expires_at") && !verified);
            if (available && verified) {
                java.util.Date expiry = new java.util.Date(item.optLong("probe_expires_at") * 1000);
                subtitle += " · Проверено до " + android.text.format.DateFormat.getTimeFormat(this).format(expiry);
            }
            View row =
                    choiceRow(
                            card,
                            item.getString("name"),
                            available ? subtitle : ("Revoked".equals(item.optString("status")) ? "Доступ отозван · " : "Недоступно · ") + subtitle,
                            selected && available,
                            bound ? R.drawable.orbita_link : R.drawable.orbita_phone,
                            () -> {
                                if (!available || workspaceBusy) return;
                                if (bound && !selectable(view.optString("challenge"), item)) {
                                    draw();
                                    return;
                                }
                                if (!bound) {
                                    chooseDevice(view, args, "Выбираем «" + item.optString("name") + "»…");
                                    return;
                                }
                                if (selected && displayedProfile != null
                                        && displayedProfile.optLong("connection") == item.optLong("id")) {
                                    openPage(0);
                                    return;
                                }
                                Runnable apply = () -> chooseConnection(view, args, item.optString("name"), false);
                                if (TunnelService.running)
                                    confirmConnection(item.optString("name"), apply);
                                else apply.run();
                            });
            if (switching && item.optLong("id") == highlightedId) {
                switchingRow((LinearLayout) row);
                continue;
            }
            if (warning) {
                String hint = "⚠︎  Возможны перебои";
                LinearLayout copy = (LinearLayout) ((LinearLayout) row).getChildAt(1);
                label(copy, hint, 12, 0xffffc65c, false).setPadding(0, dp(3), 0, 0);
                row.setContentDescription(row.getContentDescription() + ", " + hint);
            }
            row.setEnabled(!workspaceBusy && available);
            if (!available) {
                row.setClickable(false);
                row.setBackground(shape(0xff28282c, 14));
                row.setAlpha(0.72f);
            }
            boolean restoring = bound && !switching && glowEnded > 0 && now - glowEnded < 280;
            if (restoring && item.optLong("id") == finishedId) {
                GradientDrawable fade = shape(0x885e358f, 14);
                row.setForeground(fade);
                android.animation.ObjectAnimator.ofInt(fade, "alpha", 255, 0)
                        .setDuration(280 - (now - glowEnded)).start();
            } else if (switching || restoring) {
                float normal = row.getAlpha();
                long elapsed = now - (switching ? glowStarted : glowEnded);
                float progress = Math.min(1f, elapsed / 280f);
                row.setAlpha(normal * (switching ? 1f - .63f * progress : .37f + .63f * progress));
                if (progress < 1f)
                    row.animate().alpha(normal * (switching ? .37f : 1f)).setDuration(280 - elapsed).start();
            }
            if (item.optBoolean("probe_available") && "Active".equals(item.optString("status")))
                button((LinearLayout) ((LinearLayout) row).getChildAt(1), "Проверить с этого устройства", false,
                        () -> probeConnection(view.optString("challenge"), item))
                        .setEnabled(!workspaceBusy && !probingConnection);
        }
        if (view.optBoolean("can_delete_connection") && items.length() > 0)
            destructiveButton(card, "Удалить подключение", () -> removeConnections(view, items))
                    .setEnabled(!workspaceBusy);
        if (view.optBoolean("can_create_device"))
            button(
                            card,
                            "Создать устройство",
                            true,
                            () -> chooseDevice(view, new JSONObject(), "Создаём устройство…"))
                    .setEnabled(!workspaceBusy);
        if (view.optBoolean("can_create_connection")) {
            org.json.JSONArray routes = view.getJSONArray("routes");
            if (routes.length() > 0)
                button(card, "＋ Новое подключение", false, () -> showCreatePicker(view))
                        .setEnabled(!workspaceBusy);
        }
    }

    void confirmConnection(String name, Runnable apply) {
        confirmAction(
                "Переключиться на «" + name + "»?",
                "Во время переключения VPN ненадолго отключится и подключится снова автоматически.",
                "Переключить",
                apply);
    }

    private void removeConnections(JSONObject view, org.json.JSONArray items) {
        Dialog sheet = new Dialog(this);
        LinearLayout box = column(0);
        label(box, "Удалить подключение", 25, Color.WHITE, true);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name");
            choiceRow(
                    box,
                    name,
                    PresetPicker.route(item),
                    false,
                    R.drawable.orbita_link,
                    () ->
                            confirmAction(
                                    "Удалить «" + name + "»?",
                                    "Устройство «" + view.optString("name") + "». Подключение и его ключи будут удалены навсегда. Остальные подключения сохранятся.",
                                    "Удалить навсегда",
                                    () -> {
                                        sheet.dismiss();
                                        removeConnection(view, item.optLong("id"));
                                    }));
        }
        showPage(sheet, box, "Подключения");
    }

    void confirmAction(String title, String description, String action, Runnable apply) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = column(20);
        box.setBackground(shape(CARD, 18));
        label(box, title, 22, Color.WHITE, true);
        label(box, description, 15, MUTED, false);
        Runnable confirmed = () -> { dialog.dismiss(); apply.run(); };
        if ("Удалить навсегда".equals(action)) destructiveButton(box, action, confirmed);
        else button(box, action, true, confirmed);
        button(box, "Отмена", false, dialog::dismiss);
        showDialog(dialog, box);
    }

    private void showCreatePicker(JSONObject view) {
        if (picker != null && picker.isShowing() || workspaceBusy) return;
        picker =
                new PresetPicker(
                        this,
                        view,
                        route -> {
                            try {
                                JSONObject args =
                                        new JSONObject()
                                                .put("request", picker.requestId(route))
                                                .put("preset", route.get("id"));
                                args.put("parameters", route.optJSONObject("answers"));
                                args.put("name", picker.connectionName());
                                applyWorkspace(view, "connections", args);
                            } catch (org.json.JSONException invalid) {
                                message("Маршрут недоступен");
                            }
                        });
        picker.setOnDismissListener(d -> picker = null);
        picker.open();
    }

    private void cancelSelection() {
        if (connectionChoice == null || cancellingSelection) return;
        String binding = selectionBinding;
        ConnectionChoice choice = connectionChoice;
        long previous = previousConnection;
        boolean resume = previousRunning;
        cancellingSelection = workspaceBusy = true;
        selectionStatus = "Отменяем переключение…";
        draw();
        // The single worker serializes compensation after any in-flight selection POST.
        worker.execute(() -> {
            String error = null;
            try {
                if (previous > 0 && previous != choice.id()) {
                    deviceApi.workspaceAction(binding, "connection", new JSONObject().put("connection", previous));
                    JSONObject current = panel.state().optJSONObject("profile");
                    if (current == null || current.optLong("connection") != previous)
                        selectedProfile.load(binding, previous);
                }
            } catch (Exception e) {
                error = "Панель не подтвердила возврат. Проверьте выбранное подключение.";
            }
            String warning = error;
            runOnUiThread(() -> {
                if (isDestroyed() || choice != connectionChoice || !binding.equals(selectionBinding)) return;
                clearSelection();
                nextPoll = 0;
                draw();
                if (warning != null) message(warning);
                if (resume && !stoppedDuringSelection && !TunnelService.running && displayedProfile != null
                        && displayedProfile.optLong("connection") == previous) connectTunnel();
            });
        });
    }

    private void clearSelection() {
        cancellingSelection = false;
        selectionBinding = null;
        connectionChoice = null;
        selectionStatus = null;
        retrySelection = null;
        selectionAccepted = false;
        workspaceBusy = false;
    }

    private void chooseDevice(JSONObject view, JSONObject args, String status) {
        if (workspaceBusy || selectionBinding != null) return;
        selectionBinding = view.optString("challenge");
        selectionStatus = status;
        loadSelection(args);
    }

    private void chooseConnection(JSONObject view, JSONObject args, String name, boolean connectAfter) {
        if (workspaceBusy || selectionBinding != null) return;
        cancelBackgroundProbe();
        selectionBinding = view.optString("challenge");
        boolean pause = TunnelService.running;
        if (connectionScroll != null) connectionScroll.scrollTo(0,0);
        previousConnection = displayedProfile == null ? view.optLong("selected") : displayedProfile.optLong("connection");
        previousRunning = pause;
        stoppedDuringSelection = false;
        connectionChoice = new ConnectionChoice(args.optLong("connection"), name, connectAfter || pause);

        if (deviceApi == panel && panel.activateCached(selectionBinding, connectionChoice.id())) {
            ConnectionChoice cached = connectionChoice;
            finishSelection(cached, selectionBinding);
            nextPoll = 0;
            refreshScreen(false);
            return;
        }
        selectionAccepted = connectionChoice.id() == view.optLong("selected");
        selectionStatus = "Сохраняем выбор…";
        loadSelection(selectionAccepted ? null : args);
    }

    private void finishSelection(ConnectionChoice choice, String binding) {
        clearSelection();
        choosingConnection = false;
        if (page == 1 && displayedProfile == null) page = 0;
        if (workspace != null && binding.equals(workspace.optString("challenge"))) {
            try {
                workspace.put("selected", choice.id());
                nextPoll = SystemClock.elapsedRealtime() + 15_000;
            } catch (org.json.JSONException ignored) { nextPoll = 0; }
        } else nextPoll = 0;
        if (TunnelService.running)
            startService(new Intent(this, TunnelService.class).setAction("reload"));
        draw();
        if (!stoppedDuringSelection && choice.connectAfter() && !TunnelService.running) connectTunnel();
    }

    // After acknowledgement, retry only the read for this binding and selected connection.
    private void loadSelection(JSONObject selection) {
        String binding = selectionBinding;
        workspaceBusy = true;
        ConnectionChoice choice = connectionChoice;
        String loading = choice == null ? "Загружаем подключения…" : "Получаем и проверяем профиль VPN…";
        if (selection == null) selectionStatus = loading;
        draw();
        worker.execute(() -> {
            try {
                boolean loaded = false;
                if (selection != null) {
                    if (choice != null && deviceApi == panel)
                        loaded = panel.selectAndLoad(binding, selection, () -> cancellingSelection);
                    else deviceApi.workspaceAction(binding, choice == null ? "device" : "connection", selection);
                    runOnUiThread(() -> {
                        if (isDestroyed() || cancellingSelection || choice != connectionChoice || !binding.equals(selectionBinding)) return;
                        selectionAccepted = true;
                        retrySelection = null;
                        selectionStatus = choice == null ? "Устройство выбрано. Загружаем подключения…" : loading;
                        draw();
                    });
                }
                if (choice != null) {
                    if (cancellingSelection) return;
                    if (!loaded) selectedProfile.load(binding, choice.id());
                    runOnUiThread(() -> {
                        if (isDestroyed() || cancellingSelection || choice != connectionChoice || !binding.equals(selectionBinding)) return;
                        finishSelection(choice, binding);
                    });
                    return;
                }
                JSONObject fresh = deviceApi.workspace();
                if (fresh == null || !binding.equals(fresh.optString("challenge"))
                        || !fresh.has("device") || fresh.optJSONArray("connections") == null)
                    throw new java.io.IOException("Список подключений пока недоступен");
                runOnUiThread(() -> {
                    if (isDestroyed() || cancellingSelection || choice != connectionChoice || !binding.equals(selectionBinding)) return;
                    clearSelection();
                    workspace = fresh;
                    nextPoll = SystemClock.elapsedRealtime() + 15_000;
                    page = 1;
                    draw();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isDestroyed() || cancellingSelection || choice != connectionChoice || !binding.equals(selectionBinding)) return;
                    workspaceBusy = false;
                    if (choice != null && selection != null && !selectionAccepted && e instanceof Panel.ProfileStatus)
                        retrySelection = selection;
                    if (selectionAccepted || retrySelection != null) {
                        selectionStatus = choice == null
                                ? "Устройство выбрано. Не удалось загрузить подключения. Повторим автоматически."
                                : (e instanceof Panel.ProfileStatus ? e.getMessage()
                                    : e instanceof SecurityException ? "Не удалось проверить подлинность профиля"
                                    : e instanceof java.net.SocketTimeoutException ? "Панель не ответила вовремя"
                                    : e instanceof java.io.IOException ? "Не удалось загрузить профиль с панели"
                                    : "Не удалось обработать профиль VPN") + ". Повторим через 5 секунд.";
                        nextPoll = SystemClock.elapsedRealtime() + 5_000;
                    } else {
                        clearSelection();
                        nextPoll = 0;
                    }
                    draw();
                    if (choice != null && !stoppedDuringSelection && previousRunning && !selectionAccepted && displayedProfile != null
                            && !TunnelService.running) connectTunnel();
                    if (!selectionAccepted && retrySelection == null) message(e.getMessage() == null
                            ? "Не удалось сохранить выбор. Попробуйте ещё раз." : e.getMessage());
                });
            }
        });
    }

    private void removeConnection(JSONObject view, long id) {
        if (workspaceBusy || selectionBinding != null) return;
        workspaceBusy = true;
        draw();
        worker.execute(() -> {
            try {
                String binding = view.getString("challenge");
                JSONObject next = Panel.withoutConnection(view, id);
                deviceApi.workspaceAction(binding, "connections/" + id + "/remove", new JSONObject());
                // The server has committed cleanup. No second round trip before rendering.
                if (panel.acceptRemoval(next, id)) {
                    AppUpdate.enableVpn(this, false);
                    startService(new Intent(this, TunnelService.class).setAction("stop"));
                }
                runOnUiThread(() -> {
                    workspaceBusy = false;
                    if (isDestroyed()) return;
                    if (workspace == null || (binding.equals(workspace.optString("challenge"))
                            && workspace.optLong("device") == view.optLong("device"))) workspace = next;
                    draw();
                    message("Подключение удалено");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    workspaceBusy = false;
                    if (isDestroyed()) return;
                    draw();
                    message(e.getMessage() == null ? "Удаление не подтверждено" : e.getMessage());
                });
            }
        });
    }

    private void applyWorkspace(JSONObject view, String action, JSONObject args) {
        if (workspaceBusy) return;
        workspaceBusy = true;
        draw();
        worker.execute(
                () -> {
                    String error = null;
                    try {
                        String binding = view.getString("challenge");
                        panel.workspaceAction(binding, action, args);
                        workspace = panel.workspace();
                    } catch (Exception e) {
                        error =
                                e.getMessage() == null
                                        ? "Не удалось обновить подключение"
                                        : e.getMessage();
                    }
                    String problem = error;
                    runOnUiThread(
                            () -> {
                                workspaceBusy = false;
                                if (isDestroyed()) return;
                                if (problem == null && "connections".equals(action))
                                    guideProgress(2, 3);
                                if ("connections".equals(action) && picker != null)
                                    picker.finished(problem == null);
                                draw();
                                if (problem != null) message(problem);
                            });
                });
    }

    private void orbitHeader() {
        card.setBackgroundColor(BG);
        card.setPadding(0, 0, 0, 0);
        ImageView mark = new ImageView(this);
        mark.setId(R.id.orbit_art);
        mark.setImageResource(R.drawable.orbita_link);
        mark.setPadding(dp(12), dp(12), dp(12), dp(12));
        mark.setBackground(shape(CARD, 14));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(mark, dp(46), dp(46));
    }

    private void connectionScreen(JSONObject profile, JSONObject view, JSONObject data, JSONObject saved) {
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
        LinearLayout home = column(0);
        card.addView(home);
        home.setVisibility(page == 0 && !catalogOpen ? View.VISIBLE : View.GONE);
        networkCard = column(14);
        home.addView(networkCard);
        networkTitle = label(networkCard, "", 17, ACCENT, true);
        networkBody = label(networkCard, "", 14, Color.WHITE, false);
        networkButton = button(networkCard, "", false, this::checkNetworkNow);
        networkCard.setVisibility(View.GONE);
        orbit = new OrbitDial(this, this::toggle);
        orbit.setId(R.id.orbit_dial);
        home.addView(orbit, new LinearLayout.LayoutParams(-1, dp(284)));
        connect = orbit.button;
        LinearLayout details = column(10);
        home.addView(details);
        routeValue = label(details, routeText(profile), 22, Color.WHITE, true);
        routeValue.setGravity(Gravity.CENTER);
        tunnelTitle = label(details, "", 15, ACCENT, false);
        tunnelTitle.setGravity(Gravity.CENTER);
        tunnelTitle.setVisibility(View.GONE);
        status = label(details, "", 14, MUTED, false);
        status.setGravity(Gravity.CENTER);
        routeCaption = label(details, presetCaption(profile), 14, MUTED, false);
        routeCaption.setVisibility(View.GONE);
        routeLabel = null;
        deviceLabel = null;
        details.setContentDescription("Текущее подключение");
        details.setFocusable(true);
        details.setOnClickListener(v -> showRouteDetails(profile));
        if (catalogOpen) {
            compactAction(
                    card,
                    "‹ Текущее подключение",
                    () -> {
                        openPage(0);
                        showRouteDetails(profile);
                    });
            routeList(profile);
        } else if (page == 2)
            serviceChecks.show(
                    this, card, view == null ? null : view.optJSONArray("services"), panel.vault, data, saved);
        showStatus();
    }

    private static String routeText(JSONObject profile) {
        String route = PresetPicker.route(profile);
        return route.isEmpty() ? "По профилю кабинета" : route;
    }

    private static String presetCaption(JSONObject profile) {
        String protocol = Panel.protocolName(profile.optString("protocol"));
        var presets = profile.optJSONArray("presets");
        if (presets != null)
            for (int i = 0; i < presets.length(); i++) {
                JSONObject p = presets.optJSONObject(i);
                if (p != null && p.optBoolean("active"))
                    return p.optString("name") + "  ·  " + protocol;
            }
        return protocol;
    }

    TextView detailValue(LinearLayout parent, String title, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(43));
        parent.addView(row);
        TextView key = label(row, title, 12, MUTED, false);
        key.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView text = label(row, value, 12, Color.WHITE, false);
        text.setMaxWidth(getResources().getDisplayMetrics().widthPixels * 55 / 100);
        text.setGravity(Gravity.END);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        View line = new View(this);
        line.setBackgroundColor(BORDER);
        parent.addView(line, -1, dp(1));
        return text;
    }

    private void showRouteDetails(JSONObject profile) {
        guideProgress(6, 7);
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(0);
        label(body, "Текущее подключение", 25, Color.WHITE, true);
        View choose = menuRow(body, profile.optString("connectionName", profile.optString("device")),
                routeText(profile), R.drawable.orbita_link, () -> {
                    dialog.dismiss();
                    openPage(1);
                });
        choose.setContentDescription("Выбрать другое подключение");
        String entry = Panel.endpointWithPort(profile.optString("config"));
        if (TunnelService.running && !TunnelService.activeEndpoint.isEmpty())
            entry = TunnelService.activeEndpoint;
        detailValue(body, "Адрес входа", entry.isEmpty() ? "Нет данных" : entry);
        detailValue(
                body,
                "Адрес выхода",
                profile.isNull("exitAddress") ? "Нет данных" : profile.optString("exitAddress"));
        detailValue(body, "Протокол", Panel.protocolName(profile.optString("protocol")));
        RouteSession.attach(this, dialog, body, profile);
        showPage(dialog, body, "VPN");
    }

    private void updateRowSubtitle(View row, String title, String subtitle) {
        TextView value = (TextView) row.getTag();
        if (value != null) {
            value.setText(subtitle);
            row.setContentDescription(title + ", " + subtitle);
        }
    }

    View menuRow(LinearLayout parent, String name, String subtitle, int glyph, Runnable action) {
        LinearLayout row = (LinearLayout) choiceRow(parent, name, subtitle, false, glyph, action);
        ((TextView) row.getChildAt(row.getChildCount() - 1)).setText("›");
        return row;
    }

    View choiceRow(
            LinearLayout parent,
            String name,
            String subtitle,
            boolean selected,
            int glyph,
            Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(12), dp(9));
        GradientDrawable surface = shape(selected ? 0xff34283f : CARD, 14);
        surface.setStroke(dp(1), selected ? 0xffa574ce : BORDER);
        row.setBackground(surface);
        row.setMinimumHeight(dp(54));
        row.setFocusable(true);
        row.setSelected(selected);
        row.setContentDescription(name + (subtitle.isEmpty() ? "" : ", " + subtitle));
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-1, -2);
        bounds.topMargin = dp(6);
        parent.addView(row, bounds);
        ImageView icon = new ImageView(this);
        icon.setImageResource(glyph);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setPadding(dp(7), dp(7), dp(7), dp(7));
        icon.setBackground(shape(0xff302935, 9));
        row.addView(icon, dp(32), dp(32));
        LinearLayout copy = column(0);
        copy.setPadding(dp(10), 0, dp(8), 0);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        label(copy, name, 15, Color.WHITE, true).setPadding(0, 0, 0, 0);
        if (!subtitle.isEmpty()) {
            TextView value = label(copy, subtitle, 12, MUTED, false);
            value.setPadding(0, dp(3), 0, 0);
            row.setTag(value);
        }
        label(row, selected ? "✓" : "○", 17, selected ? ACCENT : MUTED, false)
                .setPadding(0, 0, 0, 0);
        return row;
    }

    private void routeList(JSONObject profile) {
        label(card, "Маршруты", 26, Color.WHITE, true);
        label(
                card,
                profile.has("connectionName")
                        ? profile.optString("connectionName") + " · " + profile.optString("device")
                        : profile.optString("device"),
                14,
                MUTED,
                false);
        JSONArray options = profile.optJSONArray("presets");
        if (options == null || options.length() == 0) {
            label(card, "Пока нет доступных маршрутов", 15, MUTED, false);
            return;
        }
        EditText search = options.length() > 5 ? field(card, "Поиск маршрутов", routeQuery) : null;
        LinearLayout list = column(0);
        card.addView(list);
        Button apply = button(card, "Переключиться", true, () -> {});
        Runnable render =
                new Runnable() {
                    public void run() {
                        list.removeAllViews();
                        JSONObject chosen = null;
                        for (int i = 0; i < options.length(); i++) {
                            JSONObject option = options.optJSONObject(i);
                            if (option == null
                                    || !Panel.versions()
                                            .contains(option.optString("protocol"))) continue;
                            String key = option.isNull("id") ? "default" : option.optString("id");
                            String name = option.optString("name"),
                                    path = PresetPicker.route(option);
                            boolean selected =
                                    chosenRouteKey == null
                                            ? option.optBoolean("active")
                                            : key.equals(chosenRouteKey);
                            if (!(name + " " + path)
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .contains(routeQuery.toLowerCase(java.util.Locale.ROOT)))
                                continue;
                            if (selected) chosen = option;
                            View row =
                                    choiceRow(
                                            list,
                                            name,
                                            path,
                                            selected,
                                            R.drawable.orbita_routes,
                                            () -> {
                                                chosenRouteKey = key;
                                                run();
                                            });
                            row.setEnabled(profile.optBoolean("can_switch"));
                        }
                        if (list.getChildCount() == 0)
                            label(list, "Маршруты не найдены", 14, MUTED, false);
                        JSONObject target = chosen;
                        boolean current =
                                target != null
                                        && target.optBoolean("active")
                                        && switchOperation == null;
                        apply.setText(current ? "Готово" : "Переключиться");
                        boolean enabled =
                                current
                                        || target != null
                                                && profile.optBoolean("can_switch")
                                                && canChooseRoute(target);
                        apply.setEnabled(enabled);
                        apply.setAlpha(enabled ? 1 : .45f);
                        apply.setOnClickListener(
                                v -> {
                                    if (current) {
                                        openPage(0);
                                        return;
                                    }
                                    if (target != null) {
                                        openPage(0);
                                        changePreset(
                                                profile.optString("challenge"),
                                                profile.optLong("connection"),
                                                target);
                                    }
                                });
                    }
                };
        render.run();
        if (search != null)
            search.addTextChangedListener(
                    new android.text.TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        public void afterTextChanged(android.text.Editable s) {}

                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {
                            routeQuery = s.toString();
                            render.run();
                        }
                    });
        cancelPreset =
                button(
                        card,
                        "Отменить переключение",
                        false,
                        () ->
                                changePreset(
                                        profile.optString("challenge"),
                                        profile.optLong("connection"),
                                        null));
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
        if (preset != null && !preset.has("answers") && preset.optJSONArray("parameters") != null) {
            Dialog sheet = new Dialog(this);
            LinearLayout content = column(0);
            label(content, preset.optString("name"), 24, Color.WHITE, true);
            LinearLayout fields = column(0);
            content.addView(fields);
            RouteAnswers form = new RouteAnswers();
            Button submit =
                    button(
                            content,
                            "Переключиться",
                            true,
                            () -> {
                                sheet.dismiss();
                                changePreset(challenge, current, form.answered(preset));
                            });
            Runnable render =
                    new Runnable() {
                        public void run() {
                            fields.removeAllViews();
                            submit.setEnabled(form.render(MainActivity.this, fields, preset, this));
                        }
                    };
            render.run();
            showPage(sheet, content, "Текущее подключение");
            return;
        }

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
        routeWorker.execute(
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
                                routeConfirmed(next, undo);
                            });
                });
    }

    void routeConfirmed(JSONObject profile, boolean undo) {
        if (undo) switchOperation = null;
        awaitingConnection = undo ? 0 : profile.optLong("connection");
        displayedProfile = profile;
        if (TunnelService.running)
            startService(new Intent(this, TunnelService.class).setAction("reload"));
        else if (!undo) connectTunnel();
        draw();
        if (undo) refreshNotice("Прежний маршрут восстановлен", false);
    }

    private void refreshScreen(boolean manual) {
        if (selectionBinding != null) {
            if (manual) swipe.setRefreshing(false);
            if (!workspaceBusy && (selectionAccepted || retrySelection != null)) loadSelection(retrySelection);
            return;
        }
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
                    boolean failed = false, loadedWorkspace = false;
                    try {
                        if (bound) {
                            JSONObject confirmed = panel.pendingSelection() ? panel.refresh() : null;
                            workspace = deviceApi.workspace();
                            loadedWorkspace = workspace != null;
                            JSONObject fresh =
                                    confirmed != null ? confirmed :
                                    workspace != null && workspace.isNull("selected") && displayedProfile == null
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
                        if (TunnelService.running) TunnelService.requestStop(this);
                        failed = true;
                        result = "Доступ отозван";
                    } catch (Panel.CatalogRefreshed e) {
                        result = e.getMessage();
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
                    boolean error = failed, freshWorkspace = loadedWorkspace;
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
                                Updates.Release hint = Updates.fromPanel(latestTag());
                                updateControls();
                                if (hint != null && (update == null || !hint.tag().equals(update.tag()))) {
                                    update = hint;
                                    updateMessage = "Доступно обновление " + hint.tag();
                                    updateControls();
                                    draw();
                                }
                                swipe.setRefreshing(false);
                                if (freshWorkspace) scheduleBackgroundProbe();
                                if (show && error) message(outcome);
                                else if (show) refreshNotice(outcome, false);
                            });
                });
    }

    private void outageDetails() {
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(20);
        body.setBackground(shape(CARD, 20));
        boolean offline = displayedHealth.equals("offline"),
                rebind = displayedHealth.equals("rebind");
        label(
                body,
                offline
                        ? "Нет сети"
                        : rebind
                                ? "Проверьте адрес панели"
                                : getString(R.string.cabinet_unavailable),
                22,
                Color.WHITE,
                true);
        if (displayedProfile != null)
            label(body, "Сохранённое подключение доступно в приложении.", 16, MUTED, false);
        label(
                body,
                offline
                        ? "Подключитесь к Wi-Fi или мобильной сети."
                        : rebind
                                ? "Ключ панели изменился. Уточните адрес у администратора."
                                : getString(R.string.cabinet_address_advice),
                15,
                MUTED,
                false);
        Button retry =
                button(
                        body,
                        getString(R.string.check_again),
                        true,
                        () -> {
                            dialog.dismiss();
                            checkHealth(true);
                        });
        retry.setId(R.id.check_connection);
        button(
                body,
                getString(R.string.change_address),
                false,
                () -> {
                    dialog.dismiss();
                    settings(true);
                });
        if (rebind)
            button(
                    body,
                    "Привязать к новой панели",
                    false,
                    () -> {
                        dialog.dismiss();
                        confirmReset(false, () -> resetBinding(null));
                    });
        button(body, "Закрыть", false, dialog::dismiss);
        showDialog(dialog, body);
    }

    private void checkHealth(boolean force) {
        if (checkingHealth) return;
        checkingHealth = true;
        BackendHealth.worker.execute(
                () -> {
                    BackendHealth.check(this, force);
                    runOnUiThread(
                            () -> {
                                checkingHealth = false;
                                if (isDestroyed()) return;
                                if (!BackendHealth.status(this).equals(displayedHealth)) draw();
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
    private boolean pollingInbox, reviewOpen;
    private final java.util.Set<String> shownReviews = new java.util.HashSet<>();

    private boolean reviewNews() {
        JSONObject view = workspace;
        if (reviewOpen) return true;
        if (view == null || !resumed || !hasWindowFocus() || workspaceBusy) return false;
        var decisions = view.optJSONArray("decisions");
        for (int i = 0; decisions != null && i < decisions.length(); i++) {
            JSONObject row = decisions.optJSONObject(i);
            if (row == null || row.optBoolean("seen") || !RouteReviews.visible(row)) continue;
            String binding = view.optString("challenge"),
                    path = "reviews/" + row.optLong("id") + "/seen";
            if (!shownReviews.add(binding + path)) continue;
            reviewOpen = true;
            Runnable tryIt = null;
            if ("approved".equals(row.optString("status")))
                tryIt =
                        () -> {
                            openPage(1);
                            org.json.JSONArray items = view.optJSONArray("connections");
                            for (int j = 0; items != null && j < items.length(); j++) {
                                JSONObject connection = items.optJSONObject(j);
                                if (connection != null
                                        && connection.optLong("id") == row.optLong("connection")
                                        && selectable(binding, connection)) {
                                    if (TunnelService.running)
                                        confirmConnection(
                                                connection.optString("name"),
                                                () -> applyReview(view, row));
                                    else applyReview(view, row);
                                    break;
                                }
                            }
                        };
            RouteReviews.show(this, row, tryIt, () -> reviewOpen = false);
            worker.execute(
                    () -> {
                        try {
                            panel.workspaceAction(binding, path, new JSONObject());
                        } catch (Exception ignored) {
                            /* Retried on next visit. */
                        }
                    });
            return true;
        }
        return false;
    }

    private void applyReview(JSONObject view, JSONObject row) {
        try {
            chooseConnection(view, new JSONObject().put("connection", row.getLong("connection")),
                    row.optString("name", "Подключение"), true);
        } catch (org.json.JSONException e) {
            message("Обновите список подключений");
        }
    }

    private Dialog announcement;

    private boolean checkReleaseNote(String binding) {
        String version = BuildConfig.VERSION_NAME;
        var store = getSharedPreferences("release-notes", MODE_PRIVATE);
        if (version.equals(store.getString("seen",""))) return false;
        try {
            Panel.Reply response = panel.feedback(binding, "release-notes",
                    new JSONObject().put("platform","android").put("version",version));
            if (response.status()!=200) return false;
            JSONObject note = new JSONObject(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8));
            if (!note.has("title") || !note.has("body")) return false;
            runOnUiThread(() -> {
                if (!resumed || isFinishing() || isDestroyed() || announcement!=null || errorDialog!=null
                        || displayedProfile==null || !binding.equals(displayedProfile.optString("challenge"))) return;
                Dialog dialog = new Dialog(this);
                announcement=dialog;
                LinearLayout body=column(20);
                body.setBackground(shape(CARD,20));
                noticeArt(body,false);
                label(body,"VakaVPN · "+version,14,ACCENT,true);
                label(body,note.optString("title"),24,Color.WHITE,true);
                label(body,note.optString("body"),16,MUTED,false);
                button(body,"Понятно",true,dialog::dismiss);
                dialog.setOnDismissListener(ignored -> {
                    announcement=null;
                    if(!isChangingConfigurations())store.edit().putString("seen",version).apply();
                    nextInbox=0;
                });
                showDialog(dialog,body);
            });
            return true;
        } catch(Exception ignored) {return false;}
    }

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
                        if (checkReleaseNote(binding)) return;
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
        if (tunnelFailure) {
            button(
                    body,
                    "Выбрать другое подключение",
                    true,
                    () -> {
                        dialog.dismiss();
                        openPage(1);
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
    private long consentSequence;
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
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        LinearLayout body = column(20);
        body.setBackground(shape(CARD, 20));
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(heading);
        label(heading, "Журнал", 25, Color.WHITE, true)
                .setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        compactAction(
                heading,
                "Экспорт",
                () -> {
                    Intent save =
                            new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TITLE, "VakaVPN-log.txt");
                    startActivityForResult(save, 14);
                });
        String[] events = {ClientJournal.text(this)};
        var clock = ClientJournal.displayClock(this, false);
        var detailClock = ClientJournal.displayClock(this, true);
        EditText search = field(body, "IP, путь API или Request ID", "");
        LinearLayout filters = new LinearLayout(this);
        body.addView(filters);
        String[] category = {"Все"};
        java.util.ArrayList<String> rows = new java.util.ArrayList<>();
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(BG));
        list.setDividerHeight(dp(6));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        body.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView empty = label(body, "Записей нет", 14, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        list.setEmptyView(empty);
        ArrayAdapter<String> adapter =
                new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, rows) {
                    @Override
                    public View getView(int position, View old, android.view.ViewGroup parent) {
                        String line = getItem(position);
                        String[] record = line.split("  ", 2);
                        String[] fields = record[record.length - 1].split(" · ");
                        boolean typed =
                                fields.length > 1
                                        && (fields[0].equals("API") || fields[0].equals("VPN"));
                        LinearLayout row = column(10);
                        row.setBackground(shape(CARD, 11));
                        int first = typed ? 1 : 0;
                        String result = first + 1 < fields.length ? fields[first + 1] : "";
                        if (result.startsWith("ID ") || result.endsWith(" мс")) result = "";
                        LinearLayout meta = new LinearLayout(MainActivity.this);
                        meta.setGravity(Gravity.CENTER_VERTICAL);
                        row.addView(meta);
                        String time =
                                record.length < 2
                                        ? ""
                                        : ClientJournal.localTime(
                                                        record[0],
                                                        java.time.ZoneId.systemDefault(),
                                                        clock)
                                                + " · ";
                        TextView stamp =
                                label(meta, time + (typed ? fields[0] : "VPN"), 12, MUTED, false);
                        stamp.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                        if (!result.isEmpty()) {
                            TextView status =
                                    label(
                                            meta,
                                            result,
                                            12,
                                            journalError(line) ? 0xffffb3bd : MUTED,
                                            false);
                            status.setMaxWidth(
                                    getResources().getDisplayMetrics().widthPixels * 2 / 5);
                        }
                        label(row, fields[first], 15, Color.WHITE, true);
                        for (int i = first + 1; i < fields.length; i++) {
                            if (fields[i].endsWith(" мс"))
                                label(row, fields[i], 12, MUTED, false)
                                        .setTypeface(Typeface.MONOSPACE);
                        }
                        return row;
                    }
                };
        list.setAdapter(adapter);
        list.setOnItemClickListener(
                (parent, clicked, index, id) -> {
                    Dialog detail = new Dialog(this);
                    LinearLayout content = column(20);
                    content.setBackground(shape(CARD, 20));
                    String[] record = rows.get(index).split("  ", 2);
                    String[] fields = record[record.length - 1].split(" · ");
                    boolean api = fields[0].equals("API");
                    int key = fields.length > 1 && (api || fields[0].equals("VPN")) ? 1 : 0;
                    label(content, api ? "Вызов API" : "Событие VPN", 25, Color.WHITE, true);
                    label(content, fields[key], 17, Color.WHITE, true).setTextIsSelectable(true);
                    if (record.length > 1)
                        detailValue(
                                content,
                                "Время",
                                ClientJournal.localTime(
                                        record[0], java.time.ZoneId.systemDefault(), detailClock));
                    if (api) {
                        String[] request = fields[key].split(" ", 2);
                        if (request.length == 2) {
                            detailValue(content, "Метод", request[0]);
                            detailValue(content, "Путь", request[1]);
                        }
                    }
                    for (int i = key + 1; i < fields.length; i++) {
                        String v = fields[i];
                        String label =
                                v.endsWith(" мс")
                                        ? "Длительность"
                                        : v.startsWith("ID ")
                                                ? "Request ID"
                                                : v.startsWith("попытка ")
                                                        ? "Попытка"
                                                        : i == key + 1
                                                                ? "Результат"
                                                                : "Подробности";
                        detailValue(content, label, v.replaceFirst("^(ID |попытка )", ""));
                    }
                    showPage(detail, content, "Журнал");
                });
        Runnable filter =
                () -> {
                    String q = search.getText().toString().toLowerCase(java.util.Locale.ROOT);
                    rows.clear();
                    for (String line : events[0].split("\n")) {
                        String lower = line.toLowerCase(java.util.Locale.ROOT);
                        boolean api = line.contains("  API · ");
                        boolean error = journalError(lower);
                        boolean match =
                                switch (category[0]) {
                                    case "API" -> api;
                                    case "VPN" -> !api;
                                    case "Ошибки" -> error;
                                    default -> true;
                                };
                        if (line.isEmpty() || !match) continue;
                        if (!lower.contains(q)) {
                            int split = line.indexOf("  ");
                            if (split < 0
                                    || !ClientJournal.localTime(
                                                    line.substring(0, split),
                                                    java.time.ZoneId.systemDefault(),
                                                    clock)
                                            .toLowerCase(java.util.Locale.ROOT)
                                            .contains(q)) continue;
                        }
                        rows.add(line);
                    }
                    java.util.Collections.reverse(rows);
                    adapter.notifyDataSetChanged();
                };
        for (String tag : new String[] {"Все", "VPN", "API", "Ошибки"}) {
            Button chip =
                    button(
                            filters,
                            tag,
                            false,
                            () -> {
                                category[0] = tag;
                                for (int n = 0; n < filters.getChildCount(); n++) {
                                    Button other = (Button) filters.getChildAt(n);
                                    segment(other, tag.contentEquals(other.getText()));
                                }
                                filter.run();
                            });
            segment(chip, tag.equals("Все"));
        }
        search.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void afterTextChanged(android.text.Editable s) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        filter.run();
                    }
                });
        filter.run();
        showPage(
                dialog,
                body,
                "Настройки",
                false,
                () -> {
                    events[0] = ClientJournal.text(this);
                    filter.run();
                });
    }

    private static boolean journalError(String text) {
        String value = text.toLowerCase(java.util.Locale.ROOT);
        return value.contains("ошиб")
                || value.contains("недоступ")
                || value.contains("не удалось")
                || value.matches(".*http [45][0-9]{2}.*");
    }

    private ImpulseView impulse;
    private TextView impulseStatus;
    private Button impulseAction;
    private long stageSince;
    private String stageKey = "";

    private boolean motionEnabled() {
        return getSharedPreferences("interface", MODE_PRIVATE).getBoolean("impulse", true);
    }

    private void addImpulse(LinearLayout parent) {
        boolean loading = connectionChoice != null;
        if (!loading && displayedProfile == null) return;
        LinearLayout box = column(12);
        box.setBackground(shape(CARD, 18));
        parent.addView(box, new LinearLayout.LayoutParams(-1,-2));
        String title = loading ? connectionChoice.name()
                : displayedProfile.optString("connectionName", "VPN");
        label(box, title, 17, Color.WHITE, true);
        JSONArray route = loading ? null : displayedProfile.optJSONArray("route");
        int count = route == null ? 0 : route.length();
        impulse = new ImpulseView(this, displayedProfile == null ? "Телефон"
                : displayedProfile.optString("device","Телефон"),
                loading ? "Панель" : count == 0 ? "VPN" : route.optString(0),
                count < 2 ? null : route.optString(count-1), motionEnabled());
        box.addView(impulse,-1,dp(79));
        impulseStatus = label(box,"",14,MUTED,false);
        impulseStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        impulseAction = button(box,"Подключить VPN",false,this::toggle);
        updateImpulse();
    }

    private void updateImpulse() {
        if (impulse == null) return;
        long now = SystemClock.elapsedRealtime();
        boolean running = TunnelService.running;
        if (running) startRequestedUntil = 0;
        boolean requested = awaitingConsent || startRequestedUntil > now;
        boolean loading = connectionChoice != null;
        ImpulseView.Stage stage;
        String text;
        if (loading) {
            stage = cancellingSelection ? ImpulseView.Stage.STOPPING
                    : workspaceBusy ? ImpulseView.Stage.OPENING : ImpulseView.Stage.ERROR;
            text = cancellingSelection ? "Отменяем переключение…"
                    : workspaceBusy ? "Запрашиваем профиль у панели…"
                    : selectionStatus;
        } else if (stoppingSince != 0 && now - stoppingSince < 450) {
            stage = ImpulseView.Stage.STOPPING;
            text = "Отключаем VPN…";
        } else if (!running && !requested) {
            stage = ImpulseView.Stage.OFF;
            text = currentUnavailable() ? "Подключение недоступно" : "VPN выключен";
        } else if (running && TunnelService.connectedSince > 0
                && TunnelService.verifiedConnection == displayedProfile.optLong("connection")
                && TunnelService.routeKey(displayedProfile).equals(TunnelService.verifiedRoute)) {
            stage = ImpulseView.Stage.ONLINE;
            text = "VPN подключён · Интернет доступен";
        } else if (running && TunnelService.issue != null) {
            stage = ImpulseView.Stage.ERROR;
            text = TunnelService.issue;
        } else if (running && TunnelService.appliedConnection == displayedProfile.optLong("connection")
                && !TunnelService.activeEndpoint.isEmpty()) {
            stage = ImpulseView.Stage.CHECKING;
            text = "Проверяем доступ в интернет через VPN…";
        } else {
            stage = ImpulseView.Stage.OPENING;
            text = awaitingConsent ? "Ожидаем разрешения на VPN…" : "Запускаем VPN…";
        }
        String key = stage.name() + (loading ? connectionChoice.id() : displayedProfile.optLong("connection"));
        if (!key.equals(stageKey)) {
            stageKey = key;
            stageSince = now;
        }
        impulse.update(stage, stageSince);
        if (!text.contentEquals(impulseStatus.getText())) impulseStatus.setText(text);
        impulseStatus.setTextColor(stage == ImpulseView.Stage.ERROR ? 0xffff97a8
                : stage == ImpulseView.Stage.ONLINE ? 0xff70ebc2 : MUTED);
        if (impulseAction != null) {
            impulseAction.setVisibility(!loading || running ? View.VISIBLE : View.GONE);
            impulseAction.setEnabled(running || (!loading && !requested
                    && stage != ImpulseView.Stage.STOPPING && !currentUnavailable()));
            impulseAction.setText(running ? "Отключить VPN" : "Подключить VPN");
        }
    }


    private void toggle() {
        // A live tunnel always takes precedence over pending navigation and animations.
        if (TunnelService.running) {
            stoppedDuringSelection = true;
            ++switchSequence;
            switchOperation = null;
            switching = undoing = awaitingConsent = false;
            awaitingConnection = startRequestedUntil = 0;
            stoppingSince = SystemClock.elapsedRealtime();
            TunnelService.requestStop(this);
            showStatus();
            ui.postDelayed(this::showStatus, 450);
            return;
        }
        if (switchOperation != null && !undoing && displayedProfile != null) {
            changePreset(
                    displayedProfile.optString("challenge"),
                    displayedProfile.optLong("connection"),
                    null);
            return;
        }
        if (awaitingConsent
                || (!TunnelService.running
                        && startRequestedUntil > android.os.SystemClock.elapsedRealtime())) return;
        if (!currentUnavailable()) connectTunnel();
    }

    private static JSONObject connectionIn(JSONObject view, long id) {
        JSONArray rows = view == null ? null : view.optJSONArray("connections");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && row.optLong("id") == id) return row;
        }
        return null;
    }

    private void cancelBackgroundProbe() {
        probeSequence++;
        if (backgroundProbe != null) {
            backgroundProbe.cancel(true);
            backgroundProbe = null;
        }
    }

    private void scheduleBackgroundProbe() {
        JSONObject view = workspace;
        if (!resumed || TunnelService.running || probingConnection || workspaceBusy || selectionBinding != null
                || awaitingConsent || SystemClock.elapsedRealtime() < startRequestedUntil
                || backgroundProbe != null || view == null) return;
        long network = panel.physicalNetwork();
        String binding = view.optString("challenge");
        JSONArray rows = view.optJSONArray("connections");
        if (network == 0 || binding.isEmpty() || rows == null) return;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !row.optBoolean("probe_confirmable") || !row.optBoolean("probe_available")
                    || !"Active".equals(row.optString("status")) || (row.optBoolean("available") && panel.canUseGrant(binding, row))) continue;
            var path = new Panel.ProbePath(binding, row.optLong("id"), network);
            if (!panel.probeHistory.start(path, SystemClock.elapsedRealtime(), false)) continue;
            long sequence = ++probeSequence;
            backgroundProbe = probeWorker.submit(() -> {
                Panel.ProbeResult result = null;
                try {
                    result = panel.probeConnection(path, () -> resumed && sequence == probeSequence);
                    if (resumed && sequence == probeSequence) logProbe(path.connection(), result.text());
                } catch (Exception ignored) {
                    // Automatic checks never interrupt the current screen.
                }
                Panel.ProbeResult finished = result;
                runOnUiThread(() -> {
                    if (sequence != probeSequence || isDestroyed()) return;
                    backgroundProbe = null;
                    if (resumed && !TunnelService.running && network == panel.physicalNetwork()
                            && finished != null && finished.workspace() != null
                            && workspace != null && binding.equals(workspace.optString("challenge"))) {
                        workspace = finished.workspace();
                        draw();
                    }
                    scheduleBackgroundProbe();
                });
            });
            return;
        }
    }

    private void logProbe(long id, String text) {
        ClientJournal.add(this, "Проверка подключения " + id + " · " + text.replace("\n\n", " | ").replace('\n', ' '));
    }

    private java.util.function.Consumer<String> liveProbe(TextView label, Dialog dialog) {
        String[] snapshot = {"TCP ◌ · TLS ◌ · HTTPS ◌"};
        Runnable frames = new Runnable() {
            int index;
            public void run() {
                if (!dialog.isShowing() || !probingConnection || isDestroyed()) return;
                label.setText(snapshot[0].replace('◌', "◐◓◑◒".charAt(index++ % 4)));
                ui.postDelayed(this, 100);
            }
        };
        ui.post(frames);
        return text -> runOnUiThread(() -> snapshot[0] = text);
    }

    private void probeConnection(String binding, JSONObject item) {
        if (probingConnection) return;
        if (TunnelService.running) {
            confirmAction("Отключить VPN на время проверки?",
                    "Проверим «" + item.optString("name") + "». Во время проверки трафик может идти без VPN. Затем автоматически восстановим текущее подключение.",
                    "Отключить и проверить", () -> {
                        if (probingConnection || !TunnelService.running) return;
                        cancelBackgroundProbe();
                        probingConnection = true;
                        Dialog progress = new Dialog(this);
                        LinearLayout content = column(20);
                        content.setBackground(shape(CARD, 20));
                        label(content, item.optString("name"), 22, Color.WHITE, true);
                        TextView status = label(content, "Проверяем подключение…", 16, MUTED, false);
                        Button close = button(content, "Закрыть", false, progress::dismiss);
                        close.setVisibility(View.GONE);
                        showDialog(progress, content);
                        TunnelService.checkWithPause(binding, item.optLong("id"), liveProbe(status,progress), result ->
                            runOnUiThread(() -> {
                                probingConnection = false;
                                if (isDestroyed()) return;
                                logProbe(item.optLong("id"), result.text());
                                if (result.workspace() != null && workspace != null
                                        && binding.equals(workspace.optString("challenge")))
                                    workspace = result.workspace();
                                status.setText(result.text() + "\n\nVPN · " + TunnelService.status);
                                close.setVisibility(View.VISIBLE);
                                draw();
                            }));
                    });
            return;
        }
        cancelBackgroundProbe();
        long sequence = probeSequence;
        long id = item.optLong("id");
        var path = new Panel.ProbePath(binding, id, panel.physicalNetwork());
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(20);
        body.setBackground(shape(CARD, 20));
        label(body, item.optString("name"), 22, Color.WHITE, true);
        TextView message = label(body, "Проверяем TCP, TLS и HTTPS через выбранное подключение…", 16, MUTED, false);
        Button use = button(body, "Подключиться", true, () -> {
            JSONObject view = workspace;
            JSONObject row = connectionIn(view, id);
            if (TunnelService.running || view == null || !binding.equals(view.optString("challenge"))
                    || panel.physicalNetwork() != path.network() || row == null || !selectable(binding, row)) {
                message.append("\n\nСеть или доступ изменились. Повторите проверку.");
                return;
            }
            try {
                JSONObject args = new JSONObject().put("connection", id);
                dialog.dismiss();
                chooseConnection(view, args, row.optString("name"), true);
            } catch (org.json.JSONException e) { message("Подключение недоступно"); }
        });
        use.setVisibility(View.GONE);
        button(body, "Закрыть", false, dialog::dismiss);
        showDialog(dialog, body);
        probingConnection = true;
        var progress = liveProbe(message,dialog);
        panel.probeHistory.start(path, SystemClock.elapsedRealtime(), true);
        worker.execute(() -> {
            Panel.ProbeResult outcome;
            try {
                outcome = panel.probeConnection(path, () -> resumed && sequence == probeSequence, progress);
            } catch (Exception e) {
                outcome = new Panel.ProbeResult("Проверка не завершена: " +
                        (e instanceof java.io.IOException ? e.getMessage() : "ошибка профиля"), null);
            }
            Panel.ProbeResult finished = outcome;
            logProbe(id, finished.text());
            runOnUiThread(() -> {
                probingConnection = false;
                if (isDestroyed()) return;
                JSONObject fresh = finished.workspace();
                if (fresh != null && sequence == probeSequence && workspace != null
                        && binding.equals(workspace.optString("challenge"))
                        && !TunnelService.running && path.network() == panel.physicalNetwork())
                    workspace = fresh;
                draw();
                if (dialog.isShowing()) {
                    message.setText(finished.text());
                    JSONObject row = connectionIn(workspace, id);
                    if (workspace != null && binding.equals(workspace.optString("challenge")) && row != null && selectable(binding, row))
                        use.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void connectTunnel() {
        if (probingConnection) return;
        cancelBackgroundProbe();
        consentSequence = switchSequence;
        if (awaitingConsent || startRequestedUntil > SystemClock.elapsedRealtime()) return;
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
                        ClientJournal.export(this)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception failure) {
                message("Не удалось сохранить журнал");
            }
        }
        if (request == 10) {
            awaitingConsent = false;
            if (result == RESULT_OK && consentSequence == switchSequence) startTunnel();
            else if (awaitingConnection != 0) {
                switchOperation = null;
                awaitingConnection = 0;
                message("Маршрут сохранён. Для включения VPN требуется разрешение Android.");
            }
            showStatus();
        }
        if (request == 15) {
            boolean allowed = result == RESULT_OK && VpnService.prepare(this) == null;
            ClientStartup.autoConnect(this, allowed);
            if (startupConnect != null) startupConnect.setChecked(allowed);
        }
        if (request == 11 && getPackageManager().canRequestPackageInstalls()) installUpdate();
    }

    private final ExecutorService networkWorker = Executors.newSingleThreadExecutor();
    private LinearLayout networkCard;
    private Button networkButton;
    private TextView networkTitle, networkBody;
    private boolean directFailed, directBusy, checkingPaused;
    private long nextDirect, directNetwork = -1, networkEpoch;
    private String pausedResult;

    private void networkTick(boolean active) {
        if (networkCard == null || isDestroyed()) return;
        if (active) {
            directFailed = false;
            nextDirect = 0;
            networkEpoch++;
            if (TunnelService.connectedSince > 0) pausedResult = null;
        } else {
            pausedResult = null;
            long network = panel.physicalNetwork();
            if (directNetwork != network) {
                directNetwork = network;
                directFailed = false;
                nextDirect = 0;
                networkEpoch++;
            }
            if (resumed && page == 0 && !catalogOpen && !directBusy
                    && SystemClock.elapsedRealtime() >= nextDirect && panel.network(true) == null) {
                directBusy = true;
                long epoch = networkEpoch;
                networkWorker.execute(() -> {
                    boolean online = TunnelService.checkInternet(null);
                    ui.post(() -> {
                        directBusy = false;
                        if (isDestroyed() || !resumed || TunnelService.running || epoch != networkEpoch
                                || network != panel.physicalNetwork() || panel.network(true) != null) return;
                        directFailed = !online;
                        nextDirect = SystemClock.elapsedRealtime() + 15000;
                        showStatus();
                    });
                });
            }
        }
        renderNetwork(directFailed, TunnelService.running && TunnelService.internetFailed);
    }

    void renderNetwork(boolean offline, boolean tunnel) {
        boolean result = pausedResult != null;
        networkCard.setVisibility(offline || tunnel || checkingPaused || result ? View.VISIBLE : View.GONE);
        if (networkCard.getVisibility() == View.GONE) return;
        int color = offline ? 0xffffbf6e : ACCENT;
        networkCard.setBackground(shape(offline ? 0xff28201c : 0xff26202f, 16));
        networkTitle.setTextColor(color);
        networkTitle.setText(offline ? "Нет интернета даже без VPN"
                : checkingPaused ? "Проверяем сеть…" : result ? "Результат проверки" : "Через VPN нет интернета");
        networkBody.setText(offline ? "Проверьте подключение к сети или смените сеть."
                : checkingPaused ? "После проверки VPN восстановится автоматически."
                : result ? pausedResult : "Чтобы проверить саму сеть, нужно временно отключить VPN.");
        networkButton.setTextColor(color);
        networkButton.setEnabled(!checkingPaused && !directBusy);
        long seconds = Math.max(0, (nextDirect - SystemClock.elapsedRealtime() + 999) / 1000);
        networkButton.setText(offline ? directBusy ? "Проверяем…" : "Проверить снова · повтор через " + seconds + " с"
                : checkingPaused ? "Проверяем…" : "Проверить без VPN");
    }

    private void checkNetworkNow() {
        if (directFailed) {
            nextDirect = 0;
            showStatus();
            return;
        }
        if (!TunnelService.running || checkingPaused || probingConnection) return;
        if (displayedProfile == null) return;
        String binding = displayedProfile.optString("challenge");
        long sequence = switchSequence;
        confirmAction("Отключить VPN на время проверки?",
                "Трафик временно может идти без VPN. После проверки восстановим подключение.",
                "Отключить и проверить", () -> {
                    if (checkingPaused || probingConnection || !TunnelService.running || sequence != switchSequence) return;
                    checkingPaused = true;
                    showStatus();
                    TunnelService.checkWithPause(binding, 0, ignored -> {}, report -> ui.post(() -> {
                        checkingPaused = false;
                        if (isDestroyed()) return;
                        if (TunnelService.running && sequence == switchSequence) pausedResult = report.text();
                        showStatus();
                    }));
                });
    }

    private void showStatus() {
        boolean stopping = stoppingSince != 0 && !TunnelService.running
                && SystemClock.elapsedRealtime() - stoppingSince < 450;
        if (!stopping) stoppingSince = 0;
        updateImpulse();
        if (connect != null) {
            if (TunnelService.running) startRequestedUntil = 0;
            boolean requested =
                    awaitingConsent
                            || startRequestedUntil > android.os.SystemClock.elapsedRealtime();
            boolean active = TunnelService.running || requested;
            networkTick(active || switching || stopping);
            long since = TunnelService.connectedSince;
            if (since > 0
                    && displayedProfile != null
                    && TunnelService.verifiedConnection == displayedProfile.optLong("connection"))
                guideProgress(5, 6);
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
                if (active) refreshNotice("Маршрут изменён", false);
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
                routeLabel.setText(changing ? "Выбранный маршрут" : "Текущее подключение");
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
            boolean verified = active && since > 0 && !changing && !stopping;
            if (orbit != null) {
                orbit.stopping(stopping);
                orbit.state(active || changing || stopping, verified);
                tunnelTitle.setText(
                        changing
                                ? targetName
                                : verified
                                        ? "VPN подключён"
                                        : active ? "Подключение VPN" : "VPN выключен");
            }
            String name =
                    displayedProfile == null
                            ? ""
                            : displayedProfile.optString(
                                    "connectionName", displayedProfile.optString("device"));
            String stateText =
                    changing
                            ? "Переключаем на «" + targetName + "»"
                            : active ? "Подключаемся…" : "Отключён";
            if (verified) {
                long seconds = (android.os.SystemClock.elapsedRealtime() - since) / 1000;
                status.setText(
                        "Подключён · "
                                + android.text.format.DateUtils.formatElapsedTime(seconds)
                                + " · "
                                + name
                                + (TunnelService.speed.isEmpty()
                                        ? ""
                                        : "\n" + TunnelService.speed));
            } else status.setText((stopping ? "Отключаемся…" : stateText) + " · " + name);
            boolean unavailable = !active && !changing && currentUnavailable();
            if (unavailable) status.setText("Подключение недоступно");
            connect.setEnabled(TunnelService.running || (connectionChoice == null && !stopping && !unavailable));
            connect.setText(
                    stopping
                            ? "Отключаем…"
                            : changing && switchOperation != null && !TunnelService.running
                                    ? "Отменить"
                                    : TunnelService.running
                                            ? "Отключить VPN"
                                            : requested ? "Подключаем…" : "Подключить VPN");
        }
    }

    private void resetBinding(Dialog settings) {
        closeDetails();
        if (settings != null) settings.dismiss();
        AppUpdate.enableVpn(this, false);
        if (TunnelService.running || startRequestedUntil > SystemClock.elapsedRealtime())
            startService(new Intent(this, TunnelService.class).setAction("stop"));
        workspace = null;
        if (selectionBinding != null) clearSelection();
        choosingConnection = false;
        page = 0;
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

    void showDialog(Dialog dialog, LinearLayout body) {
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

    private final java.util.ArrayList<Dialog> openDetails = new java.util.ArrayList<>();

    private void closeDetails() {
        for (int i = openDetails.size() - 1; i >= 0; i--) {
            Dialog detail = openDetails.remove(i);
            if (detail.isShowing()) detail.dismiss();
        }
    }

    void showPage(Dialog dialog, LinearLayout body, String back) {
        showPage(dialog, body, back, true, null);
    }

    void showPage(
            Dialog dialog, LinearLayout body, String back, boolean scrollPage, Runnable refreshed) {
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ProgressBar loading =
                new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setIndeterminate(true);
        loading.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        loading.setVisibility(View.INVISIBLE);
        LinearLayout shell =
                new RefreshPage(
                        this,
                        () -> {
                            if (loading.getVisibility() == View.VISIBLE) return;
                            loading.setVisibility(View.VISIBLE);
                            checkOnRefresh.run();
                            worker.execute(
                                    () -> {
                                        String error = null;
                                        try {
                                            if (panel.state().optJSONObject("profile") != null)
                                                panel.refresh();
                                            else BackendHealth.check(this, false);
                                        } catch (Panel.CatalogRefreshed done) {
                                        } catch (Exception e) {
                                            error = "Не удалось обновить данные панели";
                                        }
                                        final String message = error;
                                        runOnUiThread(
                                                () -> {
                                                    if (isDestroyed() || !dialog.isShowing())
                                                        return;
                                                    loading.setVisibility(View.INVISIBLE);
                                                    if (refreshed != null) refreshed.run();
                                                    if (message != null) message(message);
                                                });
                                    });
                        });
        shell.setFocusableInTouchMode(true);
        shell.setPadding(dp(20), dp(16), dp(20), dp(8));
        shell.setBackgroundColor(BG);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        shell.addView(header, -1, -2);
        shell.addView(loading, -1, dp(2));
        if (updateButton == null || updateButton.getParent() != body) {
            Button offer = button(shell, "", false, this::installUpdate);
            offer.setTag("releaseOffer");
            offer.setVisibility(View.GONE);
        }
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.orbita_mark);
        header.addView(mark, dp(24), dp(24));
        TextView brand = label(header, "VakaVPN", 17, Color.WHITE, true);
        brand.setPadding(dp(9), 0, 0, 0);
        homeShortcut(mark, brand);
        brand.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        openDetails.removeIf(page -> !page.isShowing());
        openDetails.add(dialog);
        ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.orbita_close);
        close.setBackground(shape(CARD, 12));
        close.setOnClickListener(v -> closeDetails());
        header.addView(close);
        close.setContentDescription("Закрыть");
        close.setPadding(dp(9), dp(9), dp(9), dp(9));
        close.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout inner = column(0);
        inner.setPadding(0, dp(18), 0, 0);
        if (scrollPage) {
            ScrollView scroll = new ScrollView(this);
            scroll.addView(inner);
            shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            shell.addView(inner, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        if (!back.isEmpty()) {
            Button crumb = button(inner, "‹  " + back, false, dialog::dismiss);
            crumb.setTextSize(12);
            crumb.setMinHeight(0);
            crumb.setMinimumHeight(0);
            crumb.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(34)));
        }
        body.setPadding(0, dp(6), 0, 0);
        body.setBackgroundColor(BG);
        if (scrollPage) inner.addView(body);
        else inner.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(shell);
        dialog.getWindow()
                .setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        shell.requestFocus();
        dialog.show();
        var win = dialog.getWindow();
        win.setBackgroundDrawable(new ColorDrawable(BG));
        win.setStatusBarColor(BG);
        win.setNavigationBarColor(BG);
        win.setLayout(-1, -1);
        updateControls();
        enterPage(inner, 1);
    }

    private void settings(boolean addressOnly) {
        Dialog dialog = new Dialog(this);
        LinearLayout box = column(0);
        if (!addressOnly) {
            label(box, "Настройки", 25, Color.WHITE, true);
            JSONObject rules;
            try {
                rules = TrafficTunnel.settings(this);
            } catch (Exception e) {
                rules = new JSONObject();
            }
            View trafficRow =
                    menuRow(
                            box,
                            "Правила трафика",
                            rules.optString("name", "Свои правила"),
                            R.drawable.orbita_routes,
                            () -> trafficPage(false));
            if ("hidden".equals(trafficAccess())) trafficRow.setVisibility(View.GONE);
            if (displayedProfile != null && displayedProfile.optBoolean("can_switch"))
                menuRow(box, "Маршруты", "Выбрать маршрут", R.drawable.orbita_routes, () -> {
                    dialog.dismiss();
                    openRouteCatalog();
                });
            View killRow =
                    menuRow(
                            box,
                            "Kill Switch",
                            rules.optBoolean("kill_switch") ? "Включён" : "Выключен",
                            R.drawable.orbita_shield,
                            () -> trafficPage(true));
            menuRow(
                    box,
                    "Журнал клиента",
                    "Туннель, сеть и API",
                    R.drawable.orbita_log,
                    this::journal);
            menuRow(
                    box,
                    "Обновления",
                    "VakaVPN " + BuildConfig.VERSION_NAME,
                    R.drawable.orbita_refresh,
                    this::updatesPage);
            menuRow(
                    box,
                    "Панель управления",
                    Uri.parse(panel.vault.origin()).getHost(),
                    R.drawable.orbita_link,
                    () -> settings(true));
            menuRow(
                    box,
                    "Автозапуск",
                    "Приложение и VPN",
                    R.drawable.orbita_refresh,
                    this::startupPage);
            if (workspace != null || displayedProfile != null || code != null)
                menuRow(
                        box,
                        "Выйти из аккаунта",
                        "",
                        R.drawable.orbita_link,
                        () ->
                                confirmAction(
                                        "Выйти из аккаунта?",
                                        "VPN отключится. Устройства и подключения сохранятся в"
                                                + " аккаунте.",
                                        "Выйти",
                                        () -> {
                                            try {
                                                JSONObject previous = panel.state();
                                                resetBinding(dialog);
                                                worker.execute(
                                                        () -> {
                                                            try {
                                                                panel.logout(previous);
                                                            } catch (Exception e) {
                                                                runOnUiThread(
                                                                        () ->
                                                                                message(
                                                                                        "Вы вышли"
                                                                                            + " на этом"
                                                                                            + " устройстве."
                                                                                            + " Панель"
                                                                                            + " пока"
                                                                                            + " не подтвердила"
                                                                                            + " завершение"
                                                                                            + " сеанса."));
                                                            }
                                                        });
                                            } catch (Exception e) {
                                                message("Не удалось завершить сеанс");
                                            }
                                        }));
            showPage(dialog, box, "");
            box.getViewTreeObserver()
                    .addOnWindowFocusChangeListener(
                            focused -> {
                                if (!focused) return;
                                try {
                                    JSONObject current = TrafficTunnel.settings(this);
                                    updateRowSubtitle(
                                            trafficRow,
                                            "Правила трафика",
                                            current.optString("name", "Свои правила"));
                                    updateRowSubtitle(
                                            killRow,
                                            "Kill Switch",
                                            current.optBoolean("kill_switch")
                                                    ? "Включён"
                                                    : "Выключен");
                                } catch (Exception ignored) {
                                }
                            });
            return;
        }
        label(box, "Панель управления", 25, Color.WHITE, true);
        TextView addressHeading =
                label(box, "HTTPS-адрес панели управления", 15, Color.WHITE, true);
        addressHeading.setPadding(0, dp(18), 0, dp(8));
        EditText url = field(box, "https://", panel.vault.origin());
        Button save = button(box, "Сохранить", true, () -> {});
        compactAction(box, "Адрес разработчиков", () -> url.setText(panel.vault.recommended()));
        compactAction(
                box, "Сбросить привязку", () -> confirmReset(false, () -> resetBinding(dialog)));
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
        showPage(dialog, box, "Настройки");
    }

    private String trafficAccess() {
        return displayedProfile == null ? "edit" : displayedProfile.optString("traffic_access","edit");
    }

    void trafficResult(String title, String text) {
        if (isFinishing() || isDestroyed()) return;
        Dialog result = new Dialog(this);
        LinearLayout content = column(20);
        content.setBackground(shape(CARD,20));
        label(content,title,21,Color.WHITE,true);
        label(content,text,15,MUTED,false);
        button(content,"Понятно",true,result::dismiss);
        showDialog(result,content);
    }

    private void trafficPage(boolean kill) {
        if (!kill && "hidden".equals(trafficAccess())) {
            guideProgress(3,4);
            return;
        }
        try {
            new TrafficSheet(this, kill);
            if (!kill) guideProgress(3, 4);
        } catch (Exception e) {
            message("Не удалось открыть правила трафика");
        }
    }

    Switch switchRow(LinearLayout body, String title, boolean checked) {
        Switch sw = new Switch(this);
        sw.setText(title);
        sw.setTextSize(15);
        sw.setBackground(shape(MainActivity.CARD, 12));
        var colors =
                new android.content.res.ColorStateList(
                        new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
                        new int[] {0xff9267bc, 0xff504a59});
        sw.setTrackTintList(colors);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(0xfff4f1fa));
        sw.setTextColor(Color.WHITE);
        sw.setPadding(dp(12), dp(12), dp(12), dp(12));
        sw.setChecked(checked);
        body.addView(sw);
        return sw;
    }

    private void startupPage() {
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(0);
        label(body, "Автозапуск", 25, Color.WHITE, true);
        Switch boot =
                switchRow(
                        body, "Запускать после перезагрузки телефона", ClientStartup.atBoot(this));
        boot.setOnCheckedChangeListener((b, on) -> ClientStartup.atBoot(this, on));
        Switch connect =
                switchRow(
                        body,
                        "Подключать последний VPN при запуске",
                        ClientStartup.autoConnect(this));
        Switch motion = switchRow(body, "Анимация подключения", motionEnabled());
        motion.setOnCheckedChangeListener((b, enabled) -> {
            getSharedPreferences("interface", MODE_PRIVATE).edit().putBoolean("impulse", enabled).apply();
            if (page == 1) draw();
        });
        startupConnect = connect;
        connect.setOnClickListener(
                v -> {
                    boolean enable = connect.isChecked();
                    Intent permission = enable ? VpnService.prepare(this) : null;
                    if (permission == null) ClientStartup.autoConnect(this, enable);
                    else {
                        connect.setChecked(false);
                        startActivityForResult(permission, 15);
                    }
                });
        dialog.setOnDismissListener(
                d -> {
                    if (startupConnect == connect) startupConnect = null;
                });
        guideProgress(4, 5);
        showPage(dialog, body, "Настройки");
    }

    private void updatesPage() {
        Dialog dialog = new Dialog(this);
        LinearLayout body = column(0);
        label(body, "Обновления", 25, Color.WHITE, true);
        detailValue(body, "Установлена", BuildConfig.VERSION_NAME);
        latestVersion = detailValue(body, "Последняя доступная версия", "");
        updateButton = button(body, "Установить обновление", true, this::installUpdate);
        checkButton = button(body, "Проверить обновления", false, () -> checkUpdates(UpdateTrigger.CHECK));
        if (!getPackageManager().canRequestPackageInstalls())
            compactAction(
                    body,
                    "Разрешить установку в Android",
                    () ->
                            startActivity(
                                    new Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:" + getPackageName()))));
        updateStatus = label(body, "", 14, MUTED, false);
        updateControls();
        dialog.setOnDismissListener(
                ignored -> {
                    updateButton = null;
                    checkButton = null;
                    updateStatus = null;
                    latestVersion = null;
                });
        showPage(dialog, body, "Настройки");
    }

    private void updateSpinner(Button button) {
        if (button.getCompoundDrawables()[0] != null) return;
        var icon = new ProgressBar(this).getIndeterminateDrawable().mutate();
        icon.setBounds(0, 0, dp(16), dp(16));
        icon.setTint(ACCENT);
        button.setCompoundDrawables(icon, null, null, null);
        if (icon instanceof android.graphics.drawable.Animatable motion) motion.start();
    }

    private int shownPercent = -1;
    private final Runnable paintDownload = this::updateControls;

    private void updateControls() {
        ui.removeCallbacks(paintDownload);
        boolean downloading = AppUpdate.downloading && AppUpdate.status.startsWith("Загрузка");
        if (downloading && (shownPercent < 0 || shownPercent > AppUpdate.progress)) shownPercent = -1;
        if (shownPercent < AppUpdate.progress && (downloading || AppUpdate.progress == 100 && shownPercent >= 0))
            shownPercent++;
        boolean finishing = shownPercent >= 0 && shownPercent < AppUpdate.progress && AppUpdate.progress == 100;
        if (resumed && (downloading || finishing)) ui.postDelayed(paintDownload, 17);
        var buttons = new java.util.ArrayList<Button>();
        if (updateBanner != null) buttons.add(updateBanner);
        if (updateButton != null) buttons.add(updateButton);
        for (Dialog page : openDetails) {
            if (!page.isShowing()) continue;
            Button offer = page.getWindow().getDecorView().findViewWithTag("releaseOffer");
            if (offer == null) continue;
            offer.setVisibility(update == null ? View.GONE : View.VISIBLE);
            if (update != null) buttons.add(offer);
        }
        if (buttons.isEmpty()) return;
        boolean installing = AppUpdate.downloading || AppUpdate.pending(this);
        boolean confirm = installing && AppUpdate.awaitsConfirmation(this);
        boolean older = confirm && AppUpdate.awaitingOlder(this, update);
        if (checkButton != null) {
            checkButton.setEnabled(!checkingUpdate && (!installing || confirm));
            checkButton.setText(checkingUpdate ? "Проверяем GitHub…" : "Проверить обновления");
            updateButton.setVisibility(update == null ? View.GONE : View.VISIBLE);
        }
        String installText =
                (downloading || finishing) && shownPercent >= 0
                        ? "Загрузка · " + shownPercent + "%"
                        : confirm
                                ? "Подтвердите установку"
                                : AppUpdate.status.isEmpty() ? "Установка…" : AppUpdate.status;
        for (Button b : buttons)
            if (b != null) {
                b.setEnabled(!checkingUpdate && (confirm || !installing));
                if ((installing && !older) || checkingUpdate) {
                    b.setText(checkingUpdate ? "Проверяем GitHub…" : installText);
                    if (!confirm) updateSpinner(b);
                    else b.setCompoundDrawables(null, null, null, null);
                } else {
                    b.setCompoundDrawables(null, null, null, null);
                    b.setText(
                            update == null
                                    ? "Проверить обновления"
                                    : "Установить обновление " + update.tag());
                }
            }
        if (updateButton == null) return;
        String tag = latestTag();
        latestVersion.setText(tag != null ? tag.substring(1)
                : checkingUpdate ? "Проверяем…" : "Не удалось узнать");
        updateStatus.setText(updateMessage);
        updateStatus.setVisibility(
                updateMessage.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    void showUpdateCheck(Updates.Check check) {
        checkedTag = Updates.latestTag(checkedTag, check.tag());
        String tag = latestTag();
        Updates.Release release = check.tag().equals(tag) ? check.update() : Updates.fromPanel(tag);
        boolean changed = !java.util.Objects.equals(update, release);
        update = release;
        updateMessage = release == null
                ? "Обновлений нет"
                : "Доступно обновление " + release.tag();
        updateControls();
        if (changed) draw();
    }

    // A data refresh should offer a release without launching the installer or interrupting a form.
    private enum UpdateTrigger { STARTUP, REFRESH, CHECK, INSTALL }
    Runnable checkOnRefresh = () -> checkUpdates(UpdateTrigger.REFRESH);

    private void checkUpdates(UpdateTrigger trigger) {
        boolean install = trigger == UpdateTrigger.INSTALL;
        if (checkingUpdate) return;
        checkingUpdate = true;
        updateMessage = "";
        updateControls();
        updateWorker.execute(
                () -> {
                    try {
                        Updates.Check check = Updates.check(Updates::open);
                        runOnUiThread(
                                () -> {
                                    if (isDestroyed()) return;
                                    checkingUpdate = false;
                                    showUpdateCheck(check);
                                    if (install && update != null) {
                                        AppUpdate.continueInstallation(this, update);
                                    } else if (trigger == UpdateTrigger.STARTUP && check.update() != null
                                            && check.update().equals(update)
                                            && getPackageManager().canRequestPackageInstalls())
                                        AppUpdate.start(this, check.update());
                                    updateControls();
                                });
                    } catch (Exception e) {
                        runOnUiThread(
                                () -> {
                                    if (isDestroyed()) return;
                                    checkingUpdate = false;
                                    updateMessage = Updates.error(e);
                                    if (install || trigger == UpdateTrigger.CHECK) message(updateMessage);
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
        checkUpdates(UpdateTrigger.INSTALL);
    }

    private final Runnable tick =
            new Runnable() {
                public void run() {
                    if (!resumed) return;
                    showStatus();
                    updateControls();
                    if (!reviewNews()) inbox();
                    long now = android.os.SystemClock.elapsedRealtime();
                    long network = panel.physicalNetwork();
                    if (observedNetwork != network) {
                        observedNetwork = network;
                        cancelBackgroundProbe();
                        nextPoll = 0;
                        if (workspace != null) draw();
                    }
                    if (now >= nextHealth) {
                        nextHealth = now + 60_000;
                        checkHealth(false);
                    }
                    if (displayedRevision != panel.revision
                            || (page == 2 && serviceChecks.changed(displayedProfile))
                            || !BackendHealth.status(MainActivity.this).equals(displayedHealth))
                        draw();
                    if (!checking
                            && !switching
                            && !workspaceBusy
                            && (workspace != null || selectionBinding != null || code != null || connect != null)
                            && now >= nextPoll) refreshScreen(false);
                    ui.postDelayed(this, 1000);
                }
            };

    @Override
    protected void onResume() {
        super.onResume();
        if (page == 2) {
            serviceChecks.entered();
            if (card != null) draw();
        }
        resumed = true;
        observedNetwork = panel.physicalNetwork();
        AppUpdate.foreground = this;
        boolean resuming = AppUpdate.resumeVpn(this);
        if (launchPending) {
            launchPending = false;
            if (!resuming) ClientStartup.connectIfEnabled(this);
        }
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
        cancelBackgroundProbe();
        if (AppUpdate.foreground == this) AppUpdate.foreground = null;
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
        closeDetails();
        networkWorker.shutdownNow();
        probeWorker.shutdownNow();
        routeWorker.shutdownNow();
        worker.shutdownNow();
        updateWorker.shutdownNow();
        serviceChecks.close();
        super.onDestroy();
    }
}
