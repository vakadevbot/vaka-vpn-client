package com.velnovgr.vpn;

import android.graphics.Color;
import android.widget.LinearLayout;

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
            boolean found = false;
            for (int j = 0; values != null && j < values.length(); j++) {
                JSONObject value = values.optJSONObject(j);
                if (value == null) continue;
                String id = value.optString("id");
                boolean selected = id.equals(answers.get(key));
                found |= selected;
                host.choiceRow(
                        parent,
                        value.optString("name"),
                        "",
                        selected,
                        R.drawable.orbita_routes,
                        () -> {
                            answers.put(key, id);
                            redraw.run();
                        });
            }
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
