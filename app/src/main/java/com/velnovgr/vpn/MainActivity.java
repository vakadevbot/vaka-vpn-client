package com.velnovgr.vpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.*;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BG = 0xff100f18, CARD = 0xff1d1b28, BORDER = 0xff383544;
    private static final int MUTED = 0xffb4afc2, ACCENT = 0xffc7b5ff, INK = 0xff211730;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Panel panel;
    private LinearLayout root, card;
    private TextView status, code;
    private Button connect;
    private EditText name;
    private boolean resumed, checking, checkingHealth;
    private String displayedHealth = "";
    private long nextHealth;
    private TextView healthNote;
    private String update, draftName = "";
    private long nextPoll;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) draftName = saved.getString("draftName", "");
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        d.setStroke(dp(1), BORDER);
        return d;
    }

    private TextView label(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(8));
        parent.addView(t);
        return t;
    }

    private Button button(LinearLayout parent, String title, boolean primary, Runnable fn) {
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

    private EditText field(LinearLayout parent, String hint, String value) {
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

    private LinearLayout column(int padding) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return l;
    }

    private void draw() {
        if (name != null) draftName = name.getText().toString();
        displayedHealth = BackendHealth.status(this);
        healthNote = null;
        status = null;
        connect = null;
        name = null;
        code = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        root = column(22);
        scroll.addView(root);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 35)
            scroll.setOnApplyWindowInsetsListener(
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
        TextView v = new TextView(this);
        v.setText("V");
        v.setTextSize(25);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(Color.WHITE);
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setBackground(shape(Color.BLACK, 12));
        header.addView(v, dp(42), dp(42));
        TextView title = label(header, "   Личный кабинет", 20, Color.WHITE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = new Button(this);
        settings.setText("⚙");
        settings.setTextSize(22);
        settings.setContentDescription("Настройки");
        settings.setBackground(shape(CARD, 14));
        settings.setOnClickListener(w -> settings());
        header.addView(settings, dp(52), dp(48));
        card = column(22);
        card.setBackground(shape(CARD, 22));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(30);
        root.addView(card, lp);
        try {
            JSONObject data = panel.state();
            JSONObject profile = data.optJSONObject("profile");
            if (displayedHealth.equals("down")
                    || displayedHealth.equals("offline")
                    || displayedHealth.equals("rebind")) {
                outage(data);
            } else if (profile != null) {
                label(card, profile.getString("account"), 15, ACCENT, true);
                label(card, profile.getString("device"), 30, Color.WHITE, true);
                label(card, "AmneziaWG", 15, MUTED, false);
                status = label(card, TunnelService.status, 20, Color.WHITE, false);
                connect = button(card, "", true, this::toggle);
                showStatus();
            } else if (data.has("challenge")) {
                label(card, "Привязка устройства", 26, Color.WHITE, true);
                label(card, data.getString("name"), 18, MUTED, false);
                code =
                        label(
                                card,
                                data.getString("challenge")
                                        .substring(0, 8)
                                        .toUpperCase(java.util.Locale.ROOT),
                                32,
                                ACCENT,
                                true);
                label(
                        card,
                        "Сверьте этот код в кабинете и подтвердите подключение.",
                        16,
                        MUTED,
                        false);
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
                        () -> {
                            panel.vault.clear();
                            draw();
                        });
            } else {
                label(card, "Новое устройство", 28, Color.WHITE, true);
                label(card, "Под этим именем телефон появится в кабинете.", 16, MUTED, false);
                label(card, "Название устройства", 15, Color.WHITE, true);
                name = field(card, "Например, мой телефон", draftName);
                name.setFilters(
                        new android.text.InputFilter[] {
                            new android.text.InputFilter.LengthFilter(100)
                        });
                String system = Settings.Global.getString(getContentResolver(), "device_name");
                String suggested =
                        system == null || system.trim().isEmpty() ? Build.MODEL : system.trim();
                if (suggested != null && !suggested.isEmpty()) {
                    button(
                            card,
                            "Использовать «" + suggested + "»",
                            false,
                            () -> name.setText(suggested));
                }
                button(
                        card,
                        "Продолжить в кабинете",
                        true,
                        () -> {
                            if (name.getText().toString().trim().isEmpty()) {
                                name.setError("Введите или выберите имя");
                                return;
                            }
                            try {
                                Uri uri = panel.pair(name.getText().toString());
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
                    () -> {
                        panel.vault.clear();
                        draw();
                    });
        }
        if (update != null)
            button(root, "Установить обновление " + update, false, this::installUpdate);
    }

    private void outage(JSONObject data) {
        boolean offline = displayedHealth.equals("offline"),
                rebind = displayedHealth.equals("rebind");
        TextView mark = label(card, "!", 30, 0xffffcc83, true);
        mark.setGravity(Gravity.CENTER);
        mark.setPadding(0, 0, 0, 0);
        mark.setBackground(shape(0xff3b2b26, 18));
        mark.setLayoutParams(new LinearLayout.LayoutParams(dp(54), dp(54)));
        label(
                card,
                offline
                        ? "Нет подключения к сети"
                        : rebind ? "Подтвердите новый кабинет" : "Кабинет временно недоступен",
                28,
                Color.WHITE,
                true);
        label(card, panel.vault.origin(), 15, ACCENT, true);
        String explanation =
                offline
                        ? "Подключитесь к Wi-Fi или мобильной сети. Мы повторим проверку."
                        : rebind
                                ? "По этому адресу отвечает другая панель. Для неё понадобится"
                                      + " отдельный вход."
                                : "Не удалось связаться с сервером панели. Новый адрес можно"
                                      + " указать, если его прислал администратор.";
        label(card, explanation, 17, Color.WHITE, false);
        if (!offline)
            label(
                    card,
                    "Не знаете новый адрес? Оставьте текущий. Приложение проверит обновление от"
                        + " разработчиков.",
                    16,
                    MUTED,
                    false);
        healthNote = label(card, "", 14, MUTED, false);
        button(card, "Проверить ещё раз", true, () -> checkHealth(true));
        button(card, "Указать новый адрес", false, this::settings);
        if (rebind)
            button(
                    card,
                    "Привязать к новому кабинету",
                    false,
                    () ->
                            new AlertDialog.Builder(this)
                                    .setMessage(
                                            "Удалить сохранённый профиль с телефона и пройти"
                                                + " привязку?")
                                    .setNegativeButton("Отмена", null)
                                    .setPositiveButton(
                                            "Продолжить",
                                            (d, w) -> {
                                                stopService(new Intent(this, TunnelService.class));
                                                panel.vault.clear();
                                                checkHealth(true);
                                            })
                                    .show());
        if (data.has("profile")) {
            status = label(root, TunnelService.status, 16, MUTED, false);
            connect = button(root, "Подключить VPN", false, this::toggle);
            showStatus();
        }
    }

    private void checkHealth(boolean force) {
        if (checkingHealth) return;
        checkingHealth = true;
        if (healthNote != null) healthNote.setText("Проверяем связь…");
        BackendHealth.worker.execute(
                () -> {
                    BackendHealth.check(this, force);
                    runOnUiThread(
                            () -> {
                                checkingHealth = false;
                                if (isDestroyed()) return;
                                if (!BackendHealth.status(this).equals(displayedHealth)) draw();
                                else if (healthNote != null)
                                    healthNote.setText(
                                            "Последняя проверка · "
                                                    + java.text.DateFormat.getTimeInstance(
                                                                    java.text.DateFormat.SHORT)
                                                            .format(new java.util.Date()));
                            });
                });
    }

    private void browse(Uri uri) {
        startActivity(new Intent(Intent.ACTION_VIEW, uri));
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void toggle() {
        if (TunnelService.running) {
            stopService(new Intent(this, TunnelService.class));
            return;
        }
        Intent request = VpnService.prepare(this);
        if (request != null) startActivityForResult(request, 10);
        else startForegroundService(new Intent(this, TunnelService.class));
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 10 && result == RESULT_OK)
            startForegroundService(new Intent(this, TunnelService.class));
        if (request == 11 && getPackageManager().canRequestPackageInstalls()) installUpdate();
    }

    private void showStatus() {
        if (connect != null) {
            status.setText(TunnelService.status);
            connect.setText(TunnelService.running ? "Отключить VPN" : "Подключить VPN");
        }
    }

    private void settings() {
        LinearLayout box = column(16);
        label(box, "Адрес кабинета панели", 16, Color.WHITE, true);
        EditText url = field(box, "https://", panel.vault.origin());
        label(box, "При смене адреса понадобится привязать устройство заново.", 14, MUTED, false);
        button(box, "Адрес разработчиков", false, () -> url.setText(panel.vault.recommended()));
        button(
                box,
                "Проверить обновления",
                false,
                () -> {
                    checkHealth(true);
                    checkUpdates(true);
                });
        button(
                box,
                "Сбросить привязку",
                false,
                () ->
                        new AlertDialog.Builder(this)
                                .setMessage("Удалить сохранённый доступ с этого телефона?")
                                .setNegativeButton("Отмена", null)
                                .setPositiveButton(
                                        "Удалить",
                                        (d, w) -> {
                                            stopService(new Intent(this, TunnelService.class));
                                            panel.vault.clear();
                                            draw();
                                        })
                                .show());
        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle("Настройки")
                        .setView(box)
                        .setNegativeButton("Закрыть", null)
                        .setPositiveButton("Сохранить", null)
                        .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            try {
                                String address = Panel.origin(url.getText().toString());
                                if (address.equals(panel.vault.origin())) {
                                    dialog.dismiss();
                                    checkHealth(true);
                                    return;
                                }
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                                BackendHealth.worker.execute(
                                        () -> {
                                            try {
                                                JSONObject proof =
                                                        BackendHealth.probe(panel, address);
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
                                                                dialog.getButton(
                                                                                AlertDialog
                                                                                        .BUTTON_POSITIVE)
                                                                        .setEnabled(true);
                                                            }
                                                        });
                                            }
                                        });
                            } catch (Exception e) {
                                url.setError("Введите HTTPS-адрес кабинета");
                            }
                        });
    }

    private void checkUpdates(boolean explicit) {
        worker.execute(
                () -> {
                    try {
                        String version = Updates.latest(panel.network(false));
                        runOnUiThread(
                                () -> {
                                    if (isDestroyed()) return;
                                    if (version != null && !version.equals(update)) {
                                        update = version;
                                        draw();
                                    } else if (explicit)
                                        message(
                                                version == null
                                                        ? "Установлена последняя версия"
                                                        : "Обновление доступно на главном экране");
                                });
                    } catch (Exception e) {
                        if (explicit) runOnUiThread(() -> message("GitHub временно недоступен"));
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
        String version = update;
        message("Загружаем обновление…");
        worker.execute(
                () -> {
                    try {
                        File apk = Updates.download(this, panel.network(false), version);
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
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now >= nextHealth) {
                        nextHealth = now + 60_000;
                        checkHealth(false);
                    }
                    if (!BackendHealth.status(MainActivity.this).equals(displayedHealth)) draw();
                    if (!checking
                            && (code != null || connect != null)
                            && !TunnelService.running
                            && now >= nextPoll) {
                        checking = true;
                        nextPoll = now + (code != null ? 4000 : 120000);
                        worker.execute(
                                () -> {
                                    boolean redraw = false;
                                    try {
                                        panel.refresh();
                                        redraw = code != null;
                                    } catch (Panel.Denied e) {
                                        redraw = true;
                                    } catch (Exception ignored) {
                                    }
                                    boolean change = redraw;
                                    runOnUiThread(
                                            () -> {
                                                checking = false;
                                                if (change && !isDestroyed()) draw();
                                            });
                                });
                    }
                    ui.postDelayed(this, 1000);
                }
            };

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        nextPoll = 0;
        nextHealth = android.os.SystemClock.elapsedRealtime() + 60_000;
        checkHealth(true);
        ui.post(tick);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("draftName", name == null ? draftName : name.getText().toString());
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
