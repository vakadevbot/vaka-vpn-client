package com.velnovgr.vpn;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.graphics.Color;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.Gravity;
import android.widget.*;

import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Date;
import java.util.UUID;

final class RouteSession {
    static void attach(MainActivity host, Dialog dialog, LinearLayout body, JSONObject profile) {
        long connection = profile.optLong("connection");
        TextView speed = host.detailValue(body, "Скорость ↓ / ↑", "—");
        TextView bytes = host.detailValue(body, "Получено / отправлено", "—");
        TextView start = host.detailValue(body, "Начало сеанса", "—");
        TextView duration = host.detailValue(body, "Длительность", "—");
        Runnable update =
                new Runnable() {
                    public void run() {
                        if (!dialog.isShowing() || host.isDestroyed()) return;
                        long since = TunnelService.connectedSince;
                        boolean active =
                                since > 0
                                        && connection > 0
                                        && TunnelService.verifiedConnection == connection;
                        long elapsed = Math.max(0, SystemClock.elapsedRealtime() - since);
                        var sample = TunnelService.counters;
                        boolean known =
                                active
                                        && sample != null
                                        && sample.connection() == connection
                                        && sample.since() == since;
                        speed.setText(
                                known && !TunnelService.speed.isEmpty()
                                        ? TunnelService.speed
                                        : "—");
                        bytes.setText(
                                known
                                        ? Formatter.formatFileSize(host, sample.received())
                                                + " / "
                                                + Formatter.formatFileSize(host, sample.sent())
                                        : "—");
                        start.setText(
                                active
                                        ? DateFormat.getDateTimeInstance(
                                                        DateFormat.SHORT, DateFormat.MEDIUM)
                                                .format(
                                                        new Date(
                                                                System.currentTimeMillis()
                                                                        - elapsed))
                                        : "Нет активного сеанса");
                        duration.setText(
                                active
                                        ? android.text.format.DateUtils.formatElapsedTime(
                                                elapsed / 1000)
                                        : "—");
                        body.postDelayed(this, 1000);
                    }
                };
        body.post(update);
        if (connection > 0)
            host.button(body, "⚠️ Пожаловаться", false, () -> complain(host, profile));
    }

    private static void complain(MainActivity host, JSONObject profile) {
        Dialog form = new Dialog(host);
        LinearLayout body = host.column(0);
        host.label(body, "Проблема с подключением", 24, Color.WHITE, true);
        String name = profile.optString("connectionName", profile.optString("device"));
        host.label(
                body,
                "Опишите проблему с подключением «" + name + "».",
                15,
                MainActivity.MUTED,
                false);
        EditText text = host.field(body, "Что произошло?", "");
        text.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setSingleLine(false);
        text.setMinLines(4);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setFilters(new InputFilter[] {new InputFilter.LengthFilter(3000)});
        TextView status = host.label(body, "", 14, MainActivity.MUTED, false);
        Button send = host.button(body, "Отправить", true, () -> {});
        String[] last = {"", ""};
        send.setOnClickListener(
                v -> {
                    String message = text.getText().toString().trim();
                    if (message.isEmpty()) {
                        text.setError("Опишите проблему");
                        return;
                    }
                    if (!message.equals(last[0])) {
                        last[0] = message;
                        last[1] = UUID.randomUUID().toString();
                    }
                    send.setEnabled(false);
                    text.setEnabled(false);
                    status.setText("Отправляем…");
                    new Thread(
                                    () -> {
                                        try {
                                            var reply =
                                                    Panel.get(host)
                                                            .feedback(
                                                                    profile.getString("challenge"),
                                                                    "connections/"
                                                                            + profile.getLong(
                                                                                    "connection")
                                                                            + "/complaints",
                                                                    new JSONObject()
                                                                            .put("event", last[1])
                                                                            .put(
                                                                                    "platform",
                                                                                    "android")
                                                                            .put(
                                                                                    "message",
                                                                                    message));
                                            if (reply.status() != 200
                                                    || !new JSONObject(
                                                                    new String(
                                                                            reply.body(),
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .UTF_8))
                                                            .optBoolean("received"))
                                                throw new java.io.IOException(
                                                        "Панель не подтвердила приём");
                                            host.runOnUiThread(
                                                    () -> {
                                                        if (host.isDestroyed() || !form.isShowing())
                                                            return;
                                                        form.dismiss();
                                                        Dialog success = new Dialog(host);
                                                        LinearLayout card = host.column(24);
                                                        card.setBackground(
                                                                host.shape(MainActivity.CARD, 20));
                                                        TextView check =
                                                                host.label(
                                                                        card,
                                                                        "✓",
                                                                        36,
                                                                        MainActivity.ACCENT,
                                                                        true);
                                                        host.label(
                                                                card,
                                                                "Жалоба отправлена",
                                                                22,
                                                                Color.WHITE,
                                                                true);
                                                        host.label(
                                                                card,
                                                                "Мы рассмотрим обращение и"
                                                                        + " разберёмся в проблеме с"
                                                                        + " подключением «"
                                                                        + name
                                                                        + "».",
                                                                15,
                                                                MainActivity.MUTED,
                                                                false);
                                                        host.button(
                                                                card,
                                                                "Готово",
                                                                true,
                                                                success::dismiss);
                                                        host.showDialog(success, card);
                                                        if (ValueAnimator.areAnimatorsEnabled()) {
                                                            check.setScaleX(.6f);
                                                            check.setScaleY(.6f);
                                                            check.setAlpha(0f);
                                                            check.animate()
                                                                    .alpha(1)
                                                                    .scaleX(1)
                                                                    .scaleY(1)
                                                                    .setDuration(240)
                                                                    .start();
                                                        }
                                                    });
                                        } catch (Exception e) {
                                            host.runOnUiThread(
                                                    () -> {
                                                        if (!form.isShowing()) return;
                                                        text.setEnabled(true);
                                                        send.setEnabled(true);
                                                        status.setText(
                                                                "Не удалось отправить жалобу."
                                                                        + " Повторите попытку.");
                                                    });
                                        }
                                    },
                                    "send-connection-complaint")
                            .start();
                });
        host.showPage(form, body, "Текущее подключение");
    }
}
