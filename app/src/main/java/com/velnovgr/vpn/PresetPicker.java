package com.velnovgr.vpn;

import android.app.Dialog;
import android.graphics.Color;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Device-scoped creation form. A refreshed workspace keeps its draft while the binding is valid.
 */
final class PresetPicker extends Dialog {
    private final MainActivity host;
    private final Consumer<JSONObject> create;
    private final String challenge;
    private final long device;
    private final LinearLayout body, rows;
    private final EditText name, search;
    private final android.widget.ProgressBar sending;
    private String suggested = "", lastInput = "", request;
    private boolean submitting;
    private final Button submit;
    private String selected;
    private final RouteAnswers answers = new RouteAnswers();
    private JSONObject workspace;

    PresetPicker(MainActivity host, JSONObject view, Consumer<JSONObject> create) {
        super(host);
        this.host = host;
        this.create = create;
        challenge = view.optString("challenge");
        device = view.optLong("device", -1);
        body = host.column(0);
        host.label(body, "Новое подключение", 25, Color.WHITE, true);
        if (host.guideStep() == 2)
            host.label(body, FirstRunGuide.ROUTES, 14, MainActivity.MUTED, false);
        name = host.field(body, "Название подключения", "");
        name.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(100)});
        host.label(body, "Маршрут для нового подключения", 13, MainActivity.MUTED, false);
        search = host.field(body, "Поиск маршрута", "");
        rows = host.column(0);
        body.addView(rows);
        sending =
                new android.widget.ProgressBar(
                        host, null, android.R.attr.progressBarStyleHorizontal);
        sending.setIndeterminate(true);
        sending.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(MainActivity.ACCENT));
        sending.setVisibility(android.view.View.GONE);
        body.addView(sending);
        submit = host.button(body, "Создать подключение", true, this::confirm);
        search.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence value, int start, int count, int after) {}

                    public void onTextChanged(
                            CharSequence value, int start, int before, int count) {
                        if (workspace != null) update(workspace);
                    }

                    public void afterTextChanged(android.text.Editable value) {}
                });
        update(view);
    }

    private static String key(JSONObject route) {
        return route.isNull("id") ? "default" : route.optString("id");
    }

    void update(JSONObject next) {
        if (next == null
                || next.optLong("device", -1) != device
                || !challenge.equals(next.optString("challenge"))
                || !next.optBoolean("can_create_connection")) {
            dismiss();
            return;
        }
        if (submitting) return;
        workspace = next;
        rows.removeAllViews();
        JSONArray options = workspace.optJSONArray("routes");
        search.setVisibility(
                options != null && options.length() > 1
                        ? android.view.View.VISIBLE
                        : android.view.View.GONE);
        String query = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
        JSONObject pickedRoute = null;
        if (options != null)
            for (int i = 0; i < options.length(); i++) {
                JSONObject option = options.optJSONObject(i);
                if (option == null) continue;
                String value = key(option);
                if (selected == null) selected = value;
                boolean picked = value.equals(selected);
                if (picked) pickedRoute = option;
                if (!option.optString("name").toLowerCase(java.util.Locale.ROOT).contains(query))
                    continue;
                host.choiceRow(
                        rows,
                        option.optString("name"),
                        "request".equals(option.optString("validation"))
                                ? "По запросу"
                                : route(option),
                        picked,
                        R.drawable.orbita_routes,
                        () -> {
                            if (!value.equals(selected)) answers.answers.clear();
                            selected = value;
                            update(workspace);
                        });
            }
        if (rows.getChildCount() == 0)
            host.label(rows, "Маршруты не найдены", 14, MainActivity.MUTED, false);
        if (pickedRoute != null) {
            String current = name.getText().toString(), nextName = pickedRoute.optString("name");
            if (!nextName.equals(suggested) && (current.isEmpty() || current.equals(suggested)))
                name.setText(nextName);
            suggested = nextName;
            submit.setText(
                    "request".equals(pickedRoute.optString("validation"))
                            ? "Отправить заявку"
                            : "Создать подключение");
        }
        submit.setEnabled(
                pickedRoute != null
                        && answers.render(host, rows, pickedRoute, () -> update(workspace)));
    }

    private void confirm() {
        JSONArray options = workspace.optJSONArray("routes");
        if (options != null && submit.isEnabled())
            for (int i = 0; i < options.length(); i++) {
                JSONObject option = options.optJSONObject(i);
                if (option != null && key(option).equals(selected)) {
                    submitting = true;
                    name.setEnabled(false);
                    search.setEnabled(false);
                    rows.setVisibility(android.view.View.GONE);
                    submit.setEnabled(false);
                    setCancelable(false);
                    sending.setVisibility(android.view.View.VISIBLE);
                    submit.setText(
                            "request".equals(option.optString("validation"))
                                    ? "Отправляем заявку…"
                                    : "Создаём подключение…");
                    create.accept(answers.answered(option));
                    return;
                }
            }
    }

    String requestId(JSONObject route) {
        String input = route.toString() + ":" + connectionName();
        if (!input.equals(lastInput)) {
            request = java.util.UUID.randomUUID().toString();
            lastInput = input;
        }
        return request;
    }

    void finished(boolean success) {
        submitting = false;
        setCancelable(true);
        if (success) {
            dismiss();
            return;
        }
        name.setEnabled(true);
        search.setEnabled(true);
        rows.setVisibility(android.view.View.VISIBLE);
        sending.setVisibility(android.view.View.GONE);
        update(workspace);
    }

    String connectionName() {
        return name.getText().toString().trim();
    }

    void open() {
        host.showPage(this, body, "Подключения");
    }

    static String route(JSONObject p) {
        JSONArray hops = p.optJSONArray("route");
        List<String> names = new ArrayList<>();
        if (hops != null) for (int i = 0; i < hops.length(); i++) names.add(hops.optString(i));
        return String.join(" → ", names);
    }
}
