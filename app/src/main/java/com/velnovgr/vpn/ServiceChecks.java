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

final class ServiceChecks {
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Map<String, String> results = new HashMap<>();
    private final Map<String, String> paths = new HashMap<>();
    private final Map<String, TextView> pathLabels = new HashMap<>();
    private final Map<String, TextView> labels = new HashMap<>();
    private final Map<String, android.graphics.Bitmap> icons = new HashMap<>();
    private final Map<String, android.widget.ImageView> images = new HashMap<>();
    private final Map<String, android.view.View> dots = new HashMap<>();
    private final ExecutorService iconWorker = Executors.newFixedThreadPool(2);
    private long checkedAt;
    private boolean entering = true;
    private int pending;
    private android.widget.Button run;

    void entered() {
        entering = true;
    }

    private volatile long generation;
    private String checkedPath = "";

    static String pathKey(JSONObject profile, long active) {
        return (profile == null ? 0 : profile.optLong("connection")) + ":" + active;
    }

    boolean changed(JSONObject profile) {
        return !owner.isEmpty() && !checkedPath.equals(pathKey(profile, TunnelService.verifiedConnection));
    }

    private String owner = "";

    void show(MainActivity host, LinearLayout parent, JSONArray services, Vault vault, JSONObject data, JSONObject saved) {
        String binding = data.optString("challenge") + "|" + vault.origin();
        String path = pathKey(data.optJSONObject("profile"), TunnelService.verifiedConnection);
        if (!binding.equals(owner) || !path.equals(checkedPath)) {
            generation++;
            checkedPath = path;
            owner = binding;
            pending = 0;
            results.clear();
            paths.clear();
            checkedAt = 0;
            entering = true;
            JSONObject cache = saved.optJSONObject("checks");
            if (cache != null && path.equals(cache.optString("path"))) {
                long age = System.currentTimeMillis() - cache.optLong("time");
                if (age >= 0 && age < 900000) checkedAt = SystemClock.elapsedRealtime() - age;
                JSONObject values = cache.optJSONObject("results"), routes = cache.optJSONObject("paths");
                if (values != null && routes != null) {
                    for (var keys = values.keys(); keys.hasNext();) {
                        String url = keys.next();
                        results.put(url, values.optString(url));
                        paths.put(url, routes.optString(url));
                    }
                }
            }
        }
        host.label(parent, "Доступность сервисов", 25, Color.WHITE, true);
        labels.clear();
        images.clear();
        dots.clear();
        pathLabels.clear();
        ArrayList<String> urls = new ArrayList<>();
        for (int i = 0; services != null && i < services.length(); i++) {
            JSONObject service = services.optJSONObject(i);
            if (service == null) continue;
            String url = service.optString("url"), name = service.optString("name");
            urls.add(url);
            LinearLayout row = new LinearLayout(host);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(host.dp(58));
            parent.addView(row);
            var logo = new android.widget.FrameLayout(host);
            row.addView(logo, host.dp(28), host.dp(28));
            TextView initial = new TextView(host);
            initial.setText(
                    name.isEmpty() ? "•" : name.substring(0, name.offsetByCodePoints(0, 1)));
            initial.setGravity(android.view.Gravity.CENTER);
            logo.addView(initial);
            android.widget.ImageView image = new android.widget.ImageView(host);
            logo.addView(image);
            images.put(url, image);
            if (!icons.containsKey(url)) {
                icons.put(url, null);
                iconWorker.execute(
                        () -> {
                            var icon = SiteIcon.load(host.getApplicationContext(), url);
                            host.runOnUiThread(
                                    () -> {
                                        if (host.isDestroyed()) return;
                                        icons.put(url, icon);
                                        displayIcon(url, icon);
                                    });
                        });
            } else displayIcon(url, icons.get(url));
            LinearLayout identity = host.column(0);
            identity.setPadding(host.dp(9), 0, host.dp(4), 0);
            row.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
            host.label(identity, name, 16, Color.WHITE, true).setPadding(0, 0, 0, 0);
            host.label(identity, URI.create(url).getHost(), 12, MainActivity.MUTED, false)
                    .setPadding(0, 0, 0, 0);
            var right = host.column(0);
            right.setGravity(android.view.Gravity.END);
            row.addView(right);
            LinearLayout status = new LinearLayout(host);
            status.setGravity(android.view.Gravity.CENTER_VERTICAL);
            right.addView(status);
            android.view.View dot = new android.view.View(host);
            status.addView(dot, host.dp(9), host.dp(9));
            dots.put(url, dot);
            TextView value = host.label(status, "", 13, MainActivity.MUTED, false);
            value.setPadding(host.dp(6), 0, 0, 0);
            labels.put(url, value);
            var pathLabel =
                    host.label(right, paths.getOrDefault(url, ""), 12, MainActivity.MUTED, false);
            pathLabel.setMaxWidth(host.dp(145));
            pathLabel.setPadding(0, 0, 0, 0);
            pathLabels.put(url, pathLabel);
            set(url, results.getOrDefault(url, "Ещё не проверено"));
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
                        () -> start(host, urls, vault, data, binding));
        run.setEnabled(pending == 0);
        if (entering || urls.stream().anyMatch(u -> !results.containsKey(u))) {
            boolean fresh = checkedAt != 0 && SystemClock.elapsedRealtime() - checkedAt < 900000;
            entering = false;
            if (!fresh || urls.stream().anyMatch(u -> !results.containsKey(u)))
                start(host, urls, vault, data, binding);
        }
    }

    private void displayIcon(String url, android.graphics.Bitmap icon) {
        var image = images.get(url);
        if (image != null && icon != null) {
            ((android.widget.FrameLayout) image.getParent())
                    .getChildAt(0)
                    .setVisibility(android.view.View.INVISIBLE);
            image.setImageBitmap(icon);
        }
    }

    private void start(MainActivity host, ArrayList<String> urls, Vault vault, JSONObject data, String binding) {
        if (pending > 0) return;
        long batch = ++generation;
        String path = checkedPath;
        checkedAt = SystemClock.elapsedRealtime();
        pending = urls.size();
        run.setEnabled(false);
        run.setText("Проверяем…");
        for (String url : urls) {
            paths.remove(url);
            set(url, "Проверяем…");
            pool.execute(
                    () -> {
                        if (batch != generation) return;
                        SiteProbe.Result value = SiteProbe.run(host.getApplicationContext(), url);
                        host.runOnUiThread(
                                () -> {
                                    if (host.isDestroyed() || batch != generation || !binding.equals(owner)) return;
                                    paths.put(url, value.path());
                                    set(url, value.status());
                                    if (--pending == 0) {
                                        var fields = new java.util.HashMap<String, Object>();
                                        fields.put("path", path);
                                        fields.put("time", System.currentTimeMillis());
                                        fields.put("results", new JSONObject(results));
                                        fields.put("paths", new JSONObject(paths));
                                        var checks = new JSONObject(fields);
                                        pool.execute(() -> {
                                            synchronized (vault) {
                                                if (batch == generation) vault.remember(data, null, checks);
                                            }
                                        });
                                        run.setEnabled(true);
                                        run.setText("Проверить доступность");
                                    }
                                });
                    });
        }
    }

    private void set(String url, String text) {
        results.put(url, text);
        if (!labels.containsKey(url)) return;
        labels.get(url).setText(text);
        pathLabels.get(url).setText(paths.getOrDefault(url, ""));
        int color =
                text.startsWith("Доступен")
                        ? 0xff61dca0
                        : text.equals("Проверяем…") || text.startsWith("Ответ HTTP 4")
                                ? 0xfff1c15e
                                : text.equals("Ещё не проверено") ? 0xff9995a1 : 0xfff27c84;
        var circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(color);
        dots.get(url).setBackground(circle);
    }

    void close() {
        pool.shutdownNow();
        iconWorker.shutdownNow();
    }
}
