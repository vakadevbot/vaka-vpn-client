package com.velnovgr.vpn;

import android.app.Dialog;
import android.content.*;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.text.InputType;
import android.view.Window;
import android.widget.*;

import org.json.*;

import java.util.*;

final class TrafficSheet {
    private final MainActivity host;
    private final Dialog dialog;
    private final LinearLayout body;
    private final TextView message;
    private final JSONArray presets;
    private JSONArray personal, local;
    private final String binding;
    private final SharedPreferences storage;
    private JSONObject draft;
    private String tab = "sites";
    private EditText directEntries, vpnEntries;

    private final boolean killOnly;

    TrafficSheet(MainActivity host, boolean killOnly) throws Exception {
        this.killOnly = killOnly;
        this.host = host;
        draft = TrafficTunnel.settings(host);
        separate();
        JSONObject profile = Panel.get(host).state().optJSONObject("profile");
        binding = Panel.get(host).state().optString("challenge");
        storage = host.getSharedPreferences("traffic-templates", Context.MODE_PRIVATE);
        local = new JSONArray(storage.getString(binding, "[]"));
        personal = profile == null ? null : profile.optJSONArray("personal_templates");
        if (personal == null) personal = new JSONArray();
        presets = profile == null ? null : profile.optJSONArray("traffic_presets");
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle("Раздельное туннелирование");
        body = host.column(20);
        body.setBackground(host.shape(MainActivity.CARD, 22));
        message = new TextView(host);
        message.setTextColor(0xffffb3ac);
        render();
        host.showPage(dialog, body, "Настройки");
    }

    private void put(String key, Object value) {
        try {
            draft.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String lines(JSONArray a) {
        List<String> s = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) s.add(a.optString(i));
        return String.join("\n", s);
    }

    private void separate() {
        for (String key : new String[] {"sites", "android_apps", "windows_apps"}) {
            if (!"vpn".equals(draft.optString(key.equals("sites") ? "site_action" : "app_action")))
                continue;
            JSONArray existing = draft.optJSONArray("vpn_" + key);
            if (existing == null) existing = new JSONArray();
            JSONArray previous = draft.optJSONArray(key);
            if (previous != null)
                for (int i = 0; i < previous.length(); i++) existing.put(previous.optString(i));
            put("vpn_" + key, existing);
            put(key, new JSONArray());
        }
        put("site_action", "direct");
        put("app_action", "direct");
    }

    private void capture() {
        captureField(tab, directEntries);
        captureField("vpn_" + tab, vpnEntries);
    }

    private void captureField(String key, EditText entries) {
        if (entries == null) return;
        Set<String> seen = new LinkedHashSet<>();
        for (String line : entries.getText().toString().split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            if (tab.equals("sites") && !s.contains("/") && !s.contains(":")) {
                boolean wild = s.startsWith("*.");
                try {
                    s =
                            (wild ? "*." : "")
                                    + java.net
                                            .IDN
                                            .toASCII(wild ? s.substring(2) : s)
                                            .toLowerCase(Locale.ROOT);
                } catch (IllegalArgumentException ignored) {
                }
            }
            seen.add(s);
        }
        put(key, new JSONArray(seen));
    }

    private void toggle(String title, String key) {
        Switch sw = new Switch(host);
        sw.setText(title);
        sw.setTextSize(17);
        sw.setTextColor(Color.WHITE);
        sw.setPadding(0, host.dp(10), 0, host.dp(10));
        sw.setChecked(draft.optBoolean(key));
        body.addView(sw);
        sw.setOnCheckedChangeListener(
                (b, on) -> {
                    capture();
                    put(key, on);
                    render();
                });
    }

    private void render() {
        body.removeAllViews();
        directEntries = vpnEntries = null;
        host.label(body, killOnly ? "Kill Switch" : "Правила трафика", 24, Color.WHITE, true);
        if (killOnly) toggle("Блокировка при обрыве", "kill_switch");
        else toggle("Раздельное туннелирование", "split");
        if (killOnly)
            host.label(
                    body,
                    "При обрыве VPN прямой доступ сохраняется для явных исключений.",
                    14,
                    MainActivity.MUTED,
                    false);
        if (!killOnly && draft.optBoolean("split")) {
            host.button(
                    body,
                    "Шаблоны · " + draft.optString("name", "Свои правила"),
                    false,
                    this::templates);
            LinearLayout tabs = new LinearLayout(host);
            body.addView(tabs);
            host.button(
                    tabs,
                    "Сайты",
                    tab.equals("sites"),
                    () -> {
                        capture();
                        tab = "sites";
                        render();
                    });
            host.button(
                    tabs,
                    "Приложения",
                    !tab.equals("sites"),
                    () -> {
                        capture();
                        tab = "android_apps";
                        render();
                    });
            equalWidth(tabs);
            directEntries = ruleEditor("В обход VPN", tab);
            vpnEntries = ruleEditor("Через VPN", "vpn_" + tab);
        }
        body.addView(message);
        host.button(body, "Сохранить", true, this::save);
        host.button(body, "Отмена", false, dialog::dismiss);
    }

    private EditText ruleEditor(String title, String key) {
        LinearLayout group = host.column(10);
        group.setBackground(host.shape(MainActivity.CARD, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = host.dp(8);
        body.addView(group, lp);
        host.label(group, title, 17, Color.WHITE, true);
        EditText field =
                host.field(
                        group,
                        tab.equals("sites") ? "*.ru · 192.0.2.0/24" : "com.android.chrome",
                        lines(draft.optJSONArray(key)));
        field.setSingleLine(false);
        field.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setMinLines(2);
        field.setMaxLines(5);
        field.setContentDescription(title + ", по одному правилу в строке");
        host.button(group, "＋ Из списка", false, () -> chooseEntry(field));
        return field;
    }

    private void equalWidth(LinearLayout row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(0, host.dp(8), host.dp(4), 0);
            row.getChildAt(i).setLayoutParams(lp);
        }
    }

    private void picker(
            String title, Map<String, String> items, java.util.function.Consumer<String> select) {
        Dialog pick = new Dialog(host);
        pick.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = host.column(18);
        box.setBackground(host.shape(MainActivity.CARD, 20));
        host.label(box, title, 22, Color.WHITE, true);
        EditText search = host.field(box, "Найти…", "");
        LinearLayout results = host.column(0);
        box.addView(results);
        Runnable filter =
                () -> {
                    results.removeAllViews();
                    String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                    for (var item : items.entrySet())
                        if ((item.getKey() + " " + item.getValue())
                                .toLowerCase(Locale.ROOT)
                                .contains(q))
                            host.button(
                                    results,
                                    item.getKey(),
                                    false,
                                    () -> {
                                        pick.dismiss();
                                        select.accept(item.getValue());
                                    });
                    if (results.getChildCount() == 0)
                        host.label(results, "Совпадений нет", 15, MainActivity.MUTED, false);
                };
        search.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        filter.run();
                    }

                    public void afterTextChanged(android.text.Editable s) {}
                });
        filter.run();
        host.button(box, "Закрыть", false, pick::dismiss);
        host.showPage(pick, box, "Правила трафика");
    }

    private void templates() {
        capture();
        Dialog menu = new Dialog(host);
        LinearLayout box = host.column(20);
        box.setBackground(host.shape(MainActivity.CARD, 20));
        host.label(box, "Шаблоны трафика", 24, Color.WHITE, true);
        templateGroup(box, menu, "Встроенные", presets);
        templateGroup(box, menu, "Личные в облаке", personal);
        templateGroup(box, menu, "На этом устройстве", local);
        EditText name = host.field(box, "Название шаблона", draft.optString("name", ""));
        TextView error = host.label(box, "", 14, MainActivity.ACCENT, false);
        for (boolean cloud : new boolean[] {false, true}) {
            host.button(
                    box,
                    cloud ? "Опубликовать в облаке" : "Сохранить на устройстве",
                    false,
                    () -> {
                        String title = name.getText().toString().trim();
                        if (title.isEmpty() || title.length() > 80) {
                            error.setText("Введите название до 80 символов");
                            return;
                        }
                        JSONArray store = cloud ? personal : local;
                        try {
                            JSONObject item = new JSONObject(draft.toString());
                            item.remove("split");
                            item.remove("kill_switch");
                            int index = store.length();
                            for (int i = 0; i < store.length(); i++)
                                if (title.equals(store.getJSONObject(i).optString("name"))) {
                                    index = i;
                                    break;
                                }
                            item.put("name", title);
                            item.put(
                                    "id",
                                    index < store.length()
                                            ? store.getJSONObject(index).getString("id")
                                            : UUID.randomUUID().toString());
                            int position = index;
                            if (!cloud) {
                                local.put(position, item);
                                storage.edit().putString(binding, local.toString()).apply();
                                menu.dismiss();
                                put("name", title);
                                render();
                                return;
                            }
                            if (publishing) return;
                            publishing = true;
                            error.setText("Публикуем…");
                            new Thread(
                                            () -> {
                                                try {
                                                    Panel.get(host)
                                                            .workspaceAction(
                                                                    binding,
                                                                    "traffic-template",
                                                                    item);
                                                    host.runOnUiThread(
                                                            () -> {
                                                                publishing = false;
                                                                try {
                                                                    personal.put(position, item);
                                                                } catch (JSONException ignored) {
                                                                }
                                                                menu.dismiss();
                                                                put("name", title);
                                                                render();
                                                            });
                                                } catch (Exception failure) {
                                                    host.runOnUiThread(
                                                            () -> {
                                                                publishing = false;
                                                                error.setText(
                                                                        "Не удалось опубликовать"
                                                                                + " шаблон");
                                                            });
                                                }
                                            },
                                            "publish-template")
                                    .start();
                        } catch (JSONException invalid) {
                            error.setText("Не удалось сохранить шаблон");
                        }
                    });
        }
        host.button(box, "Закрыть", false, menu::dismiss);
        menu.setOnDismissListener(d -> render());
        host.showPage(menu, box, "Правила трафика");
    }

    private boolean publishing;

    private void templateGroup(LinearLayout box, Dialog menu, String title, JSONArray items) {
        host.label(box, title, 15, MainActivity.ACCENT, true);
        if (items == null || items.length() == 0) {
            host.label(box, "Нет шаблонов", 14, MainActivity.MUTED, false);
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            host.menuRow(
                    box,
                    item.optString("name"),
                    title,
                    R.drawable.orbita_routes,
                    () -> {
                        Dialog preview = new Dialog(host);
                        LinearLayout content = host.column(0);
                        host.label(content, item.optString("name"), 25, Color.WHITE, true);
                        host.label(content, title, 13, MainActivity.MUTED, false);
                        String[] keys = {
                            "sites",
                            "vpn_sites",
                            "android_apps",
                            "vpn_android_apps",
                            "windows_apps",
                            "vpn_windows_apps"
                        };
                        String[] labels = {
                            "В обход VPN",
                            "Через VPN",
                            "Android · в обход",
                            "Android · через VPN",
                            "Windows · в обход",
                            "Windows · через VPN"
                        };
                        for (int n = 0; n < keys.length; n++) {
                            String value = lines(item.optJSONArray(keys[n]));
                            host.detailValue(content, labels[n], value.isEmpty() ? "—" : value);
                        }
                        host.button(
                                content,
                                "Использовать правила",
                                true,
                                () -> {
                                    try {
                                        boolean kill = draft.optBoolean("kill_switch");
                                        draft = new JSONObject(item.toString());
                                        separate();
                                        put("split", true);
                                        put("kill_switch", kill);
                                        preview.dismiss();
                                        menu.dismiss();
                                    } catch (JSONException invalid) {
                                        message.setText("Не удалось открыть шаблон");
                                    }
                                });
                        host.showPage(preview, content, "Шаблоны");
                    });
        }
    }

    private void chooseEntry(EditText entries) {
        Map<String, String> choices = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (tab.equals("sites")) {
            for (JSONArray group : new JSONArray[] {presets, personal, local}) {
                if (group == null) continue;
                for (int i = 0; i < group.length(); i++) {
                    JSONObject p = group.optJSONObject(i);
                    if (p == null) continue;
                    for (String key : new String[] {"sites", "vpn_sites"}) {
                        JSONArray values = p.optJSONArray(key);
                        if (values != null)
                            for (int j = 0; j < values.length(); j++)
                                choices.put(values.optString(j), values.optString(j));
                    }
                }
            }
        } else {
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo info : host.getPackageManager().queryIntentActivities(launcher, 0)) {
                String pkg = info.activityInfo.packageName;
                choices.put(info.loadLabel(host.getPackageManager()) + " · " + pkg, pkg);
            }
        }
        picker(
                tab.equals("sites") ? "Выберите сайт" : "Выберите приложение",
                choices,
                v -> {
                    String text = entries.getText().toString().trim();
                    if (!Arrays.asList(text.split("\n")).contains(v))
                        entries.setText(text.isEmpty() ? v : text + "\n" + v);
                });
    }

    private void save() {
        capture();
        put("site_action", draft.optString("site_action", "direct"));
        put("app_action", draft.optString("app_action", "direct"));
        String policy = draft.toString();
        body.removeAllViews();
        host.label(body, "Сохраняем правила…", 20, Color.WHITE, true);
        dialog.setCancelable(false);
        new Thread(
                        () -> {
                            try {
                                if (TrafficTunnel.enabled(draft))
                                    TrafficTunnel.validate(host, policy);
                                if (!host.getSharedPreferences("traffic", Context.MODE_PRIVATE)
                                        .edit()
                                        .putString("rules", policy)
                                        .commit()) throw new java.io.IOException();
                                host.runOnUiThread(
                                        () -> {
                                            dialog.dismiss();
                                            if (TunnelService.running)
                                                host.startService(
                                                        new Intent(host, TunnelService.class)
                                                                .setAction("reload"));
                                        });
                            } catch (Exception e) {
                                host.runOnUiThread(
                                        () -> {
                                            dialog.setCancelable(true);
                                            message.setText(
                                                    "Проверьте домены, IP-подсети и имена"
                                                            + " пакетов.");
                                            render();
                                        });
                            }
                        },
                        "traffic-settings")
                .start();
    }
}
