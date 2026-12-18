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
            LinearLayout filters = new LinearLayout(host);
            parent.addView(filters);
            LinearLayout options = new LinearLayout(host);
            options.setOrientation(LinearLayout.VERTICAL);
            parent.addView(options);
            ArrayList<JSONObject> items = new ArrayList<>();
            Map<String,String> active = new LinkedHashMap<>();
            ArrayList<View> rows = new ArrayList<>();
            boolean found = false;
            for (int j = 0; values != null && j < values.length(); j++) {
                JSONObject value = values.optJSONObject(j);
                if (value == null) continue;
                String id = value.optString("id");
                boolean selected = id.equals(answers.get(key));
                found |= selected;
                items.add(value);
                String sub = value.optString("provider");
                if (!value.optString("country").isEmpty()) sub += " · " + value.optString("country");
                if (value.optBoolean("warning")) sub += " · ⚠ Возможны перебои";
                rows.add(host.choiceRow(
                        parent,
                        value.optString("name"),
                        sub,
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
                    int index = 0;
                    for (View row : rows) {
                        JSONObject item = items.get(index++);
                        boolean match = row.getContentDescription().toString()
                                .toLowerCase(Locale.ROOT).contains(query);
                        for (var entry : active.entrySet())
                            match &= entry.getValue().equals(item.optString(entry.getKey()));
                        row.setVisibility(match && count >= offset && count < offset + 5
                                ? View.VISIBLE : View.GONE);
                        if (match) count++;
                    }
                    previous.setVisibility(offset > 0 ? View.VISIBLE : View.GONE);
                    next.setVisibility(count > offset + 5 ? View.VISIBLE : View.GONE);
                    empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
                }
                void category(String key, String title) {
                    var choices = new java.util.TreeSet<String>();
                    for (JSONObject item : items)
                        if (!item.optString(key).isEmpty()) choices.add(item.optString(key));
                    if (choices.isEmpty()) return;
                    var chip = host.button(filters, title + " ⌄", false, () -> {});
                    chip.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                    host.segment(chip, false);
                    chip.setOnClickListener(v -> {
                        options.removeAllViews();
                        if (key.equals(options.getTag())) { options.setTag(null); return; }
                        options.setTag(key);
                        // The form already scrolls. Page whole rows instead of nesting a
                        // fixed-height ScrollView that cuts off the last provider.
                        LinearLayout menu = options;
                        var query = host.field(menu, "Поиск · " + title, "");
                        ArrayList<android.widget.Button> buttons = new ArrayList<>();
                        choices.add("");
                        for (String value : choices)
                            buttons.add(host.button(menu, value.isEmpty() ? "Все" : value, value.equals(active.get(key)), () -> {
                                if (value.isEmpty()) active.remove(key); else active.put(key,value);
                                chip.setText((value.isEmpty() ? title : value) + " ⌄");
                                host.segment(chip, !value.isEmpty());
                                options.removeAllViews();
                                options.setTag(null);
                                offset = 0;
                                show();
                            }));
                        class FilterPage implements android.text.TextWatcher {
                            int start;
                            View back, more;
                            void refresh() {
                                String search = query.getText().toString().trim().toLowerCase(Locale.ROOT);
                                int count = 0;
                                for (var button : buttons) {
                                    boolean hit = button.getText().toString().toLowerCase(Locale.ROOT).contains(search);
                                    button.setVisibility(hit && count >= start && count < start + 5
                                            ? View.VISIBLE : View.GONE);
                                    if (hit) count++;
                                }
                                back.setVisibility(start > 0 ? View.VISIBLE : View.GONE);
                                more.setVisibility(count > start + 5 ? View.VISIBLE : View.GONE);
                            }
                            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
                            public void afterTextChanged(android.text.Editable s) {}
                            public void onTextChanged(CharSequence s,int a,int b,int c) {
                                start = 0;
                                refresh();
                            }
                        }
                        FilterPage page = new FilterPage();
                        page.back = host.button(menu, "Назад · " + title, false, () -> {
                            page.start -= 5;
                            page.refresh();
                        });
                        page.more = host.button(menu, "Ещё · " + title, false, () -> {
                            page.start += 5;
                            page.refresh();
                        });
                        query.addTextChangedListener(page);
                        page.refresh();
                    });
                }
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void afterTextChanged(android.text.Editable s) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    offset = 0;
                    show();
                }
            }
            Page page = new Page();
            page.category("country", "Страна");
            page.category("provider", "Провайдер");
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
