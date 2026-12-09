package com.velnovgr.vpn;

import android.graphics.Color;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

final class ServiceChecks {
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Map<String, String> results = new HashMap<>();
    private final Map<String, TextView> labels = new HashMap<>();
    private int pending;
    private android.widget.Button run;

    void show(MainActivity host, LinearLayout parent, JSONArray services) {
        host.label(parent, "Доступность сервисов", 25, Color.WHITE, true);
        labels.clear();
        ArrayList<String> urls = new ArrayList<>();
        for (int i = 0; services != null && i < services.length(); i++) {
            JSONObject service = services.optJSONObject(i);
            if (service == null) continue;
            String url = service.optString("url");
            urls.add(url);
            host.label(parent, service.optString("name"), 16, Color.WHITE, true);
            labels.put(
                    url,
                    host.label(
                            parent,
                            results.getOrDefault(url, "Ещё не проверено"),
                            14,
                            MainActivity.MUTED,
                            false));
        }
        if (urls.isEmpty()) {
            host.label(parent, "Список сервисов пока пуст", 15, MainActivity.MUTED, false);
            return;
        }
        run =
                host.button(
                        parent,
                        pending > 0 ? "Проверяем…" : "Проверить доступность",
                        true,
                        () -> {
                            if (pending > 0) return;
                            run.setEnabled(false);
                            run.setText("Проверяем…");
                            pending = urls.size();
                            for (String url : urls) {
                                set(url, "Проверяем…");
                                pool.execute(
                                        () -> {
                                            String result = check(url);
                                            host.runOnUiThread(
                                                    () -> {
                                                        if (host.isDestroyed()) return;
                                                        set(url, result);
                                                        if (--pending == 0 && run != null) {
                                                            run.setText("Проверить доступность");
                                                            run.setEnabled(true);
                                                        }
                                                    });
                                        });
                            }
                        });
        run.setEnabled(pending == 0);
    }

    private void set(String url, String text) {
        results.put(url, text);
        TextView label = labels.get(url);
        if (label != null) label.setText(text);
    }

    private static String check(String url) {
        HttpsURLConnection request = null;
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null)
                return "Некорректный адрес";
            long start = SystemClock.elapsedRealtime();
            request = (HttpsURLConnection) uri.toURL().openConnection();
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(5000);
            request.setReadTimeout(5000);
            request.setUseCaches(false);
            int code = request.getResponseCode();
            return code >= 200 && code < 400
                    ? "Доступен · " + (SystemClock.elapsedRealtime() - start) + " мс"
                    : "Ответ HTTP " + code;
        } catch (Exception e) {
            return "Недоступен";
        } finally {
            if (request != null) request.disconnect();
        }
    }

    void close() {
        pool.shutdownNow();
    }
}
