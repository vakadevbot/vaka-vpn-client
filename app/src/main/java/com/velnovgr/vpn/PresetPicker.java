package com.velnovgr.vpn;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class PresetPicker extends Dialog {
    private final MainActivity host;
    private final java.util.function.Consumer<JSONObject> create;
    private final long connection, device;
    private final String challenge;
    private final TextView count, empty, note;
    private final EditText search;
    private final Button apply;
    private final List<JSONObject> visible = new ArrayList<>();
    private final BaseAdapter adapter;
    private JSONObject profile;
    private String selected;

    PresetPicker(MainActivity host, JSONObject profile) {
        this(host, profile, null);
    }

    PresetPicker(
            MainActivity host, JSONObject profile, java.util.function.Consumer<JSONObject> create) {
        super(host);
        this.create = create;
        this.host = host;
        this.connection = profile.optLong("connection");
        this.device = profile.optLong("device", -1);
        this.challenge = profile.optString("challenge");
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle("Выберите маршрут");
        LinearLayout box = host.column(16);
        box.setFocusableInTouchMode(true);
        box.setBackground(host.shape(MainActivity.CARD, 22));
        View grip = new View(host);
        grip.setBackground(host.shape(0xff675c72, 4));
        LinearLayout.LayoutParams gripSize = new LinearLayout.LayoutParams(host.dp(34), host.dp(4));
        gripSize.gravity = Gravity.CENTER;
        box.addView(grip, gripSize);
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(header);
        host.label(
                header, create == null ? "Маршруты" : "Новое подключение", 23, Color.WHITE, true);
        count = host.label(header, "", 13, MainActivity.MUTED, false);
        count.setPadding(host.dp(9), 0, 0, 0);
        header.addView(new View(host), new LinearLayout.LayoutParams(0, 1, 1));
        Button close = new Button(host);
        close.setText("×");
        close.setTextColor(MainActivity.MUTED);
        close.setTextSize(21);
        close.setContentDescription("Закрыть список");
        close.setPadding(0, 0, 0, 0);
        close.setBackground(host.shape(MainActivity.BG, 20));
        close.setOnClickListener(v -> dismiss());
        header.addView(close, host.dp(44), host.dp(44));
        if (create != null) {
            nameField = host.field(box, "Название подключения", "");
            nameField.setFilters(
                    new android.text.InputFilter[] {
                        new android.text.InputFilter.LengthFilter(100)
                    });
        }
        search = host.field(box, "Поиск по названию или маршруту", "");
        ListView list = new ListView(host);
        list.setDivider(null);
        list.setContentDescription("Маршруты кабинета");
        box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = host.label(box, "Маршруты не найдены", 15, MainActivity.MUTED, false);
        list.setEmptyView(empty);
        note = host.label(box, "", 13, MainActivity.MUTED, false);
        apply =
                host.button(
                        box,
                        create == null ? "Переключиться" : "Создать подключение",
                        true,
                        this::confirm);
        adapter =
                new BaseAdapter() {
                    public int getCount() {
                        return visible.size();
                    }

                    public JSONObject getItem(int position) {
                        return visible.get(position);
                    }

                    public long getItemId(int position) {
                        return position;
                    }

                    public View getView(int i, View convert, ViewGroup parent) {
                        return row(getItem(i));
                    }
                };
        list.setAdapter(adapter);
        list.setOnItemClickListener(
                (parent, v, index, id) -> {
                    selected = key(visible.get(index));
                    updateControls();
                    adapter.notifyDataSetChanged();
                });
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        filter();
                    }

                    public void afterTextChanged(Editable s) {}
                });
        setContentView(box);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        window.setWindowAnimations(android.R.style.Animation_InputMethod);
        window.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        update(profile);
    }

    private EditText nameField;

    String connectionName() {
        return nameField == null ? "" : nameField.getText().toString().trim();
    }

    boolean creating() {
        return create != null;
    }

    void select(JSONObject option) {
        selected = key(option);
        updateControls();
        adapter.notifyDataSetChanged();
    }

    void open() {
        show();
        int height = host.getWindow().getDecorView().getHeight();
        getWindow()
                .setLayout(
                        Math.min(host.dp(480), host.getWindow().getDecorView().getWidth()),
                        Math.min(host.dp(610), Math.round(height * .77f)));
    }

    void update(JSONObject next) {
        if (next == null
                || next.optLong("connection") != connection
                || (create != null && next.optLong("device", -1) != device)
                || !challenge.equals(next.optString("challenge"))) {
            dismiss();
            return;
        }
        profile = next;
        JSONArray items = profile.optJSONArray(create == null ? "presets" : "routes");
        if (selected == null && items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject p = items.optJSONObject(i);
                if (p != null
                        && (p.optBoolean("active") || (create != null && items.length() == 1))) {
                    selected = key(p);
                    break;
                }
            }
        }
        filter();
    }

    private static String key(JSONObject p) {
        return p.isNull("id") ? "default" : p.optString("id");
    }

    static String route(JSONObject p) {
        JSONArray hops = p.optJSONArray("route");
        List<String> names = new ArrayList<>();
        if (hops != null) for (int i = 0; i < hops.length(); i++) names.add(hops.optString(i));
        return String.join(" → ", names);
    }

    private void filter() {
        visible.clear();
        JSONArray items = profile.optJSONArray(create == null ? "presets" : "routes");
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        int total = 0;
        if (items != null)
            for (int i = 0; i < items.length(); i++) {
                JSONObject p = items.optJSONObject(i);
                if (p == null
                        || (create == null
                                && !Engines.vpn.versions().contains(p.optString("protocol"))))
                    continue;
                total++;
                if ((p.optString("name") + " " + route(p)).toLowerCase(Locale.ROOT).contains(query))
                    visible.add(p);
            }
        count.setText(String.valueOf(total));
        empty.setText(
                total == 0 ? "Пока нет маршрутов для этого приложения" : "Маршруты не найдены");
        adapter.notifyDataSetChanged();
        updateControls();
    }

    private JSONObject chosen() {
        for (JSONObject p : visible) if (key(p).equals(selected)) return p;
        return null;
    }

    private void updateControls() {
        JSONObject p = chosen();
        boolean permitted =
                profile.optBoolean(create == null ? "can_switch" : "can_create_connection");
        boolean enable = permitted && p != null && (create != null || host.canChooseRoute(p));
        apply.setEnabled(enable);
        apply.setAlpha(enable ? 1 : .45f);
        note.setText(
                !permitted
                        ? "Смену маршрута разрешает администратор."
                        : TunnelService.running
                                ? "VPN ненадолго переподключится."
                                : "Подключение и ключи сохранятся.");
        note.setVisibility(create == null && (!permitted || enable) ? View.VISIBLE : View.GONE);
    }

    private void confirm() {
        JSONObject p = chosen();
        if (p == null || !apply.isEnabled()) return;
        if (create != null) create.accept(p);
        else host.changePreset(challenge, connection, p);
        dismiss();
    }

    private LinearLayout row(JSONObject p) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(host.dp(60));
        row.setPadding(host.dp(9), host.dp(5), host.dp(7), host.dp(5));
        boolean picked = key(p).equals(selected);
        row.setBackground(host.shape(picked ? 0xff392c48 : MainActivity.CARD, 12));
        ImageView icon = new ImageView(host);
        icon.setImageResource(R.drawable.ic_preset_route);
        icon.setBackground(host.shape(0xff30263b, 11));
        icon.setPadding(host.dp(7), host.dp(7), host.dp(7), host.dp(7));
        row.addView(icon, host.dp(34), host.dp(34));
        LinearLayout copy = host.column(0);
        copy.setPadding(host.dp(10), 0, 0, 0);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        TextView title = host.label(copy, p.optString("name"), 15, Color.WHITE, true);
        title.setPadding(0, 0, 0, 0);
        String route = route(p);
        TextView desc =
                host.label(
                        copy,
                        route.isEmpty() ? "AmneziaWG " + p.optString("protocol") : route,
                        12,
                        MainActivity.MUTED,
                        false);
        desc.setPadding(0, 0, 0, 0);
        if (route.isEmpty() && !p.has("protocol")) desc.setVisibility(View.GONE);
        if (p.optBoolean("active")) {
            TextView active = host.label(row, "Активен", 11, 0xffa7ddc2, true);
            active.setBackground(host.shape(0xff27362e, 6));
            active.setPadding(host.dp(4), 0, host.dp(4), 0);
        }
        RadioButton radio = new RadioButton(host);
        radio.setClickable(false);
        radio.setFocusable(false);
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        radio.setButtonTintList(
                ColorStateList.valueOf(picked ? MainActivity.ACCENT : MainActivity.MUTED));
        radio.setChecked(picked);
        row.addView(radio);
        return row;
    }
}
