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
    private JSONArray presets;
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
        if (!killOnly && profile != null && !"edit".equals(profile.optString("traffic_access","edit"))) {
            if ("hidden".equals(profile.optString("traffic_access"))) return;
            host.label(body,"Правила трафика",24,Color.WHITE,true);
            host.label(body,draft.optString("name","Нет правила по умолчанию"),18,MainActivity.ACCENT,true);
            showLists(body,draft);
            host.showPage(dialog,body,"Настройки");
            return;
        }
        render();
        host.showPage(dialog, body, "Настройки", true, this::refreshTemplates);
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
        Switch sw = host.switchRow(body, title, draft.optBoolean(key));
        sw.setOnCheckedChangeListener(
                (b, on) -> {
                    capture();
                    put(key, on);
                    if (killOnly) save();
                    else render();
                });
    }

    private void render() {
        body.removeAllViews();
        directEntries = vpnEntries = null;
        host.label(body, killOnly ? "Kill Switch" : "Правила трафика", 24, Color.WHITE, true);
        if (!killOnly) host.button(body, "Применить", true, this::save);
        if (killOnly) toggle("Блокировка при обрыве", "kill_switch");
        else toggle("Раздельное туннелирование", "split");
        if (killOnly)
            host.label(
                    body,
                    "При обрыве VPN прямой доступ сохраняется для явных исключений.",
                    14,
                    MainActivity.MUTED,
                    false);
        if (!killOnly) {
            host.menuRow(
                    body,
                    "Шаблоны",
                    draft.optString("name", "Свои правила"),
                    R.drawable.orbita_log,
                    this::templates);
            LinearLayout tabs = new LinearLayout(host);
            body.addView(tabs);
            host.button(
                    tabs,
                    "Сайты и IP",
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
        host.compactAction(group, "＋ Из списка", () -> chooseEntry(field));
        return field;
    }

    private void equalWidth(LinearLayout row) {
        for (int i = 0; i < row.getChildCount(); i++)
            host.segment((Button) row.getChildAt(i), i == (tab.equals("sites") ? 0 : 1));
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

        host.showPage(pick, box, "Правила трафика");
    }

    private void templates() {
        capture();
        Dialog menu = new Dialog(host);
        LinearLayout box = host.column(20);
        box.setBackground(host.shape(MainActivity.CARD, 20));
        Runnable draw =
                () -> {
                    box.removeAllViews();
                    host.label(box, "Шаблоны", 25, Color.WHITE, true);
                    templateGroup(box, menu, "Встроенные", presets);
                    templateGroup(box, menu, "Личные в облаке", personal);
                    templateGroup(box, menu, "На устройстве", local);
                    host.button(box, "Сохранить текущие как шаблон", false, () -> localName(menu));
                };
        draw.run();
        host.showPage(
                menu,
                box,
                "Правила трафика",
                true,
                () -> {
                    refreshTemplates();
                    draw.run();
                });
    }

    private void refreshTemplates() {
        try {
            JSONObject state = Panel.get(host).state();
            if (!binding.equals(state.optString("challenge"))) return;
            JSONObject profile = state.optJSONObject("profile");
            if (profile != null) {
                capture();
                boolean builtin = TrafficTunnel.matches(draft, presets);
                boolean cloud = TrafficTunnel.matches(draft, personal);
                presets = profile.optJSONArray("traffic_presets");
                personal = profile.optJSONArray("personal_templates");
                JSONArray current = builtin ? presets : cloud ? personal : null;
                for (int i = 0; !killOnly && current != null && i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    if (!item.optString("id").equals(draft.optString("id"))) continue;
                    boolean kill = draft.optBoolean("kill_switch");
                    draft = new JSONObject(item.toString()).put("split", true).put("kill_switch", kill);
                    separate();
                    render();
                    break;
                }
            }
            if (personal == null) personal = new JSONArray();
        } catch (Exception e) {
            message.setText("Не удалось обновить шаблоны");
        }
    }

    private JSONObject namedCopy(JSONObject source, String title, JSONArray target)
            throws JSONException {
        JSONObject item = new JSONObject(source.toString());
        item.remove("split");
        item.remove("kill_switch");
        String id = UUID.randomUUID().toString();
        for (int i = 0; i < target.length(); i++) {
            JSONObject old = target.getJSONObject(i);
            if (title.equals(old.optString("name"))) {
                id = old.getString("id");
                break;
            }
        }
        return item.put("name", title).put("id", id);
    }

    private void replace(JSONArray target, JSONObject item) throws JSONException {
        int position = 0;
        while (position < target.length()
                && !target.getJSONObject(position).optString("id").equals(item.getString("id")))
            position++;
        target.put(position, item);
    }

    private void localName(Dialog library) {
        Dialog edit = new Dialog(host);
        LinearLayout box = host.column(0);
        host.label(box, "Локальный шаблон", 25, Color.WHITE, true);
        host.label(box, "Название", 13, MainActivity.MUTED, false);
        EditText name = host.field(box, "Например, для работы", draft.optString("name", ""));
        host.label(
                box,
                "Сохранится на этом устройстве. Позже шаблон можно добавить в личное облако.",
                13,
                MainActivity.MUTED,
                false);
        host.button(
                box,
                "Сохранить на устройстве",
                true,
                () -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty() || title.length() > 80) {
                        name.setError("Введите название до 80 символов");
                        return;
                    }
                    try {
                        JSONObject item = namedCopy(draft, title, local);
                        replace(local, item);
                        storage.edit().putString(binding, local.toString()).apply();
                        edit.dismiss();
                        library.dismiss();
                        templates();
                    } catch (JSONException invalid) {
                        name.setError("Не удалось сохранить шаблон");
                    }
                });
        host.showPage(edit, box, "Шаблоны");
    }

    private void publish(JSONObject source, Dialog preview, Dialog library, TextView status) {
        if (publishing) return;
        try {
            JSONObject copy = namedCopy(source, source.getString("name"), personal);
            publishing = true;
            status.setText("Публикуем…");
            new Thread(
                            () -> {
                                try {
                                    Panel.get(host)
                                            .workspaceAction(binding, "traffic-template", copy);
                                    syncCloudTemplates();
                                    host.runOnUiThread(
                                            () -> {
                                                publishing = false;
                                                try {
                                                    replace(personal, copy);
                                                } catch (JSONException e) {
                                                    status.setText("Обновите список шаблонов");
                                                    return;
                                                }
                                                if (preview.isShowing() && !host.isDestroyed()) {
                                                    preview.dismiss();
                                                    library.dismiss();
                                                    templates();
                                                }
                                            });
                                } catch (Exception e) {
                                    host.runOnUiThread(
                                            () -> {
                                                publishing = false;
                                                status.setText("Не удалось опубликовать шаблон");
                                            });
                                }
                            },
                            "publish-template")
                    .start();
        } catch (JSONException invalid) {
            status.setText("Не удалось прочитать шаблон");
        }
    }

    private void removeTemplate(
            JSONObject item, boolean cloud, Dialog preview, Dialog library, TextView error) {
        if (publishing) return;
        publishing = true;
        String id = item.optString("id");
        error.setText("Удаляем…");
        new Thread(
                        () -> {
                            try {
                                if (cloud)
                                    Panel.get(host)
                                            .workspaceAction(
                                                    binding,
                                                    "traffic-template/" + id + "/remove",
                                                    new JSONObject());
                                if (cloud) syncCloudTemplates();
                                host.runOnUiThread(
                                        () -> {
                                            publishing = false;
                                            JSONArray items = cloud ? personal : local;
                                            for (int i = items.length() - 1; i >= 0; i--) {
                                                JSONObject row = items.optJSONObject(i);
                                                if (row != null && id.equals(row.optString("id")))
                                                    items.remove(i);
                                            }
                                            if (!cloud)
                                                storage.edit()
                                                        .putString(binding, local.toString())
                                                        .apply();
                                            if (preview.isShowing() && !host.isDestroyed()) {
                                                preview.dismiss();
                                                library.dismiss();
                                                templates();
                                            }
                                        });
                            } catch (Exception e) {
                                host.runOnUiThread(
                                        () -> {
                                            publishing = false;
                                            error.setText(
                                                    "Не удалось удалить шаблон. Повторите"
                                                            + " попытку.");
                                        });
                            }
                        },
                        "remove-template")
                .start();
    }

    private void syncCloudTemplates() {
        try {
            var panel = Panel.get(host);
            if (binding.equals(panel.state().optString("challenge"))) panel.refresh();
        } catch (Exception ignored) {
            /* The mutation was accepted. The next profile refresh retries synchronization. */
        }
    }

    private boolean publishing;

    private void templateGroup(LinearLayout box, Dialog menu, String title, JSONArray items) {
        host.label(box, title, 15, MainActivity.ACCENT, true);
        if (items == null || items.length() == 0) {
            host.label(box, "Пока пусто", 14, MainActivity.MUTED, false);
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            host.menuRow(
                    box,
                    item.optString("name"),
                    items == presets
                            ? "Из панели управления"
                            : items == local ? "На этом устройстве" : "Личное облако",
                    items == local ? R.drawable.orbita_phone : R.drawable.orbita_log,
                    () -> {
                        Dialog preview = new Dialog(host);
                        LinearLayout content = host.column(0);
                        host.label(content, item.optString("name"), 25, Color.WHITE, true);
                        host.label(content, title, 13, MainActivity.MUTED, false);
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
                                        render();
                                    } catch (JSONException invalid) {
                                        message.setText("Не удалось открыть шаблон");
                                    }
                                });
                        showLists(content,item);
                        if (items == local) {
                            TextView status =
                                    host.label(content, "", 13, MainActivity.MUTED, false);
                            host.button(
                                    content,
                                    "Сохранить в моё облако",
                                    false,
                                    () -> publish(item, preview, menu, status));
                        }
                        if (items != presets) {
                            boolean cloud = items == personal;
                            TextView error = host.label(content, "", 13, MainActivity.MUTED, false);
                            host.destructiveButton(
                                    content,
                                    "Удалить шаблон",
                                    () ->
                                            host.confirmAction(
                                                    "Удалить «" + item.optString("name") + "»?",
                                                    cloud
                                                            ? "Шаблон исчезнет из личного облака на"
                                                                    + " всех устройствах."
                                                            : "Шаблон будет удалён с этого"
                                                                    + " устройства.",
                                                    "Удалить",
                                                    () ->
                                                            removeTemplate(
                                                                    item, cloud, preview, menu,
                                                                    error)));
                        }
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

    private void showLists(LinearLayout content, JSONObject item) {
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
                                JSONObject current = Panel.get(host).state();
                                JSONObject profile = current.optJSONObject("profile");
                                if (!binding.equals(current.optString("challenge")) || (!killOnly && profile != null
                                        && !"edit".equals(profile.optString("traffic_access","edit"))))
                                    throw new SecurityException();
                                if (TrafficTunnel.enabled(draft)) TrafficTunnel.validate(host, policy);
                                SharedPreferences.Editor change =
                                        host.getSharedPreferences("traffic", Context.MODE_PRIVATE).edit();
                                if (killOnly) change.putBoolean("kill_switch", draft.optBoolean("kill_switch"));
                                else {
                                    change.putString("rules", policy).putBoolean("custom_rules", true);
                                    TrafficTunnel.link(change, draft, presets, personal);
                                }
                                if (!change.commit()) throw new IllegalStateException();
                                boolean active = TunnelService.applySavedTraffic();
                                host.runOnUiThread(() -> {
                                    dialog.setCancelable(true);
                                    if (killOnly) { render(); return; }
                                    dialog.dismiss();
                                    host.trafficResult("Правила применены",active ? "VPN использует новые правила."
                                            : "Правила сохранены и вступят в силу при подключении.");
                                });
                            } catch (Exception e) {
                                String reason = e instanceof SecurityException ? "Изменились права или аккаунт."
                                        : e instanceof java.util.concurrent.TimeoutException ? "VPN не подтвердил применение за 30 секунд."
                                        : e instanceof java.util.concurrent.ExecutionException ? "Правила сохранены, но туннель не подтвердил их применение."
                                        : e instanceof IllegalStateException ? "Не удалось сохранить настройки на устройстве."
                                        : "Проверьте домены, IP-подсети и имена пакетов.";
                                host.runOnUiThread(() -> {
                                    dialog.setCancelable(true);
                                    if (killOnly) {
                                        put("kill_switch", !draft.optBoolean("kill_switch"));
                                        message.setText(reason);
                                        render();
                                    } else {
                                        dialog.dismiss();
                                        host.trafficResult("Не удалось применить правила",reason);
                                    }
                                });
                            }
                        },
                        "traffic-settings")
                .start();
    }
}
