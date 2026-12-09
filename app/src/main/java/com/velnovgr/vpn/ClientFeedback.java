package com.velnovgr.vpn;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Keep reports on this device until its panel confirms receipt. */
final class ClientFeedback {
    private static final ExecutorService sender = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean sending = new AtomicBoolean();

    private static synchronized JSONArray queue(Context c) throws Exception {
        return new JSONArray(
                c.getSharedPreferences("client-feedback", 0).getString("pending", "[]"));
    }

    private static synchronized void save(Context c, JSONArray value) {
        c.getSharedPreferences("client-feedback", 0)
                .edit()
                .putString("pending", value.toString())
                .commit();
    }

    static synchronized void enqueue(Context c, String binding, String route, JSONObject body) {
        try {
            JSONArray q = queue(c);
            q.put(new JSONObject().put("binding", binding).put("path", route).put("body", body));
            if (q.length() > 128) {
                int oldestSample = 0;
                for (int i = 0; i < q.length(); i++) {
                    if ("throughput".equals(q.getJSONObject(i).optString("path"))) {
                        oldestSample = i;
                        break;
                    }
                }
                q.remove(oldestSample);
            }
            save(c, q);
        } catch (Exception ignored) {
        }
        flush(c);
    }

    static void failure(
            Context context, JSONObject profile, String reason, int tries, long elapsed) {
        try {
            JSONObject data =
                    new JSONObject()
                            .put("event", UUID.randomUUID().toString())
                            .put("connection", profile.getLong("connection"))
                            .put("version", BuildConfig.VERSION_NAME)
                            .put("platform", "android")
                            .put("reason", reason)
                            .put("attempts", Math.min(10000, Math.max(tries, 1)))
                            .put("seconds", Math.min(604800, elapsed / 1000))
                            .put("occurred", System.currentTimeMillis() / 1000);
            data.put("context", profile.opt("diagnosticContext"));
            enqueue(context, profile.getString("challenge"), "diagnostics", data);
        } catch (Exception ignored) {
        }
    }

    static void flush(Context context) {
        Context c = context.getApplicationContext();
        if (!sending.compareAndSet(false, true)) return;
        sender.execute(
                () -> {
                    try {
                        Panel panel = Panel.get(c);
                        for (int i = 0; i < 128; i++) {
                            JSONObject item = queue(c).optJSONObject(0);
                            if (item == null) break;
                            if (item.getString("binding")
                                    .equals(panel.state().optString("challenge"))) {
                                int status =
                                        panel.feedback(
                                                        item.getString("binding"),
                                                        item.getString("path"),
                                                        item.getJSONObject("body"))
                                                .status();
                                if (status != 200
                                        && status != 404
                                        && status != 410
                                        && status != 422) break;
                            }
                            synchronized (ClientFeedback.class) {
                                JSONArray current = queue(c);
                                if (current.length() > 0
                                        && current.getJSONObject(0)
                                                .toString()
                                                .equals(item.toString())) {
                                    current.remove(0);
                                    save(c, current);
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        sending.set(false);
                    }
                });
    }
}
