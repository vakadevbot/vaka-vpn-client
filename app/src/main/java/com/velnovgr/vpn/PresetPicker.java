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
    private final EditText name;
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
        name = host.field(body, "Название подключения", "");
        name.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(100)});
        host.label(body, "Маршрут для нового подключения", 13, MainActivity.MUTED, false);
        rows = host.column(0);
        body.addView(rows);
        submit = host.button(body, "Создать подключение", true, this::confirm);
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
        workspace = next;
        rows.removeAllViews();
        JSONArray options = workspace.optJSONArray("routes");
        JSONObject pickedRoute = null;
        if (options != null)
            for (int i = 0; i < options.length(); i++) {
                JSONObject option = options.optJSONObject(i);
                if (option == null) continue;
                String value = key(option);
                if (selected == null) selected = value;
                boolean picked = value.equals(selected);
                host.choiceRow(
                        rows,
                        option.optString("name"),
                        route(option),
                        picked,
                        R.drawable.orbita_routes,
                        () -> {
                            if (!value.equals(selected)) answers.answers.clear();
                            selected = value;
                            update(workspace);
                        });
                if (picked) pickedRoute = option;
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
                    create.accept(answers.answered(option));
                    dismiss();
                    return;
                }
            }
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
