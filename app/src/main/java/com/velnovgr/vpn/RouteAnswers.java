package com.velnovgr.vpn;

import android.graphics.Color;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

final class RouteAnswers {
    final Map<String, String> answers = new LinkedHashMap<>();

    boolean render(MainActivity host, LinearLayout parent, JSONObject route, Runnable redraw) {
        JSONArray fields = route.optJSONArray("parameters");
        boolean complete = true;
        java.util.Set<String> current = new java.util.HashSet<>();
        for (int i = 0; fields != null && i < fields.length(); i++) {
            JSONObject field = fields.optJSONObject(i);
            if (field == null) return false;
            String key = field.optString("id");
            current.add(key);
            host.label(parent, field.optString("name"), 15, Color.WHITE, true);
            JSONArray values = field.optJSONArray("values");
            EditText search = host.field(parent, "Поиск · " + field.optString("name"), "");
            search.setContentDescription(search.getHint());
            ArrayList<View> rows = new ArrayList<>();
            boolean found = false;
            for (int j = 0; values != null && j < values.length(); j++) {
                JSONObject value = values.optJSONObject(j);
                if (value == null) continue;
                String id = value.optString("id");
                boolean selected = id.equals(answers.get(key));
                found |= selected;
                rows.add(host.choiceRow(
                        parent,
                        value.optString("name"),
                        "",
                        selected,
                        R.drawable.orbita_routes,
                        () -> {
                            answers.put(key, id);
                            redraw.run();
                        }));
            }
            View empty = host.label(parent, "Ничего не найдено", 14, Color.LTGRAY, false);
            class Page implements android.text.TextWatcher {
                int offset;
                View previous, next;
                void show() {
                    String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                    int count = 0;
                    for (View row : rows) {
                        boolean match = row.getContentDescription().toString()
                                .toLowerCase(Locale.ROOT).contains(query);
                        row.setVisibility(match && count >= offset && count < offset + 5
                                ? View.VISIBLE : View.GONE);
                        if (match) count++;
                    }
                    previous.setVisibility(offset > 0 ? View.VISIBLE : View.GONE);
                    next.setVisibility(count > offset + 5 ? View.VISIBLE : View.GONE);
                    empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
                }
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void afterTextChanged(android.text.Editable s) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    offset = 0;
                    show();
                }
            }
            Page page = new Page();
            for (int j = 0; j < rows.size(); j++)
                if (rows.get(j).isSelected()) page.offset = j / 5 * 5;
            page.previous = host.button(parent, "Предыдущие", false, () -> {
                page.offset -= 5;
                page.show();
            });
            page.next = host.button(parent, "Следующие", false, () -> {
                page.offset += 5;
                page.show();
            });
            page.show();
            search.addTextChangedListener(page);
            complete &= found;
        }
        answers.keySet().retainAll(current);
        return complete;
    }

    JSONObject answered(JSONObject route) {
        try {
            return new JSONObject(route.toString()).put("answers", new JSONObject(answers));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
