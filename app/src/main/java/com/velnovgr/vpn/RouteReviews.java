package com.velnovgr.vpn;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.view.View;

import org.json.*;

import java.text.DateFormat;
import java.util.Date;

final class RouteReviews {
    static boolean visible(JSONObject row) {
        return !"rejected".equals(row.optString("status"))
                || row.optLong("decided") + 72 * 3600 > System.currentTimeMillis() / 1000;
    }

    static String title(JSONObject row) {
        return "approved".equals(row.optString("status"))
                ? "Подключение одобрено"
                : "Заявка отклонена";
    }

    static String details(JSONObject row) {
        var format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        String text =
                row.optString("name")
                        + " · "
                        + row.optString("route")
                        + "\nПодана "
                        + format.format(new Date(row.optLong("submitted") * 1000));
        if (row.optLong("decided") > 0)
            text +=
                    "\n"
                            + ("approved".equals(row.optString("status"))
                                    ? "Одобрена "
                                    : "Отклонена ")
                            + format.format(new Date(row.optLong("decided") * 1000));
        String comment = row.optString("comment");
        return comment.isEmpty() ? text : text + "\n\n" + comment;
    }

    static synchronized void notifyDevice(Context c, Panel panel, JSONObject view) {
        if (view == null) return;
        var decisions = view.optJSONArray("decisions");
        if (decisions == null || decisions.length() == 0) return;
        var manager = c.getSystemService(NotificationManager.class);
        String channel = "connection_decisions";
        manager.createNotificationChannel(
                new NotificationChannel(
                        channel, "Заявки на подключения", NotificationManager.IMPORTANCE_DEFAULT));
        if (!manager.areNotificationsEnabled()
                || manager.getNotificationChannel(channel).getImportance()
                        == NotificationManager.IMPORTANCE_NONE) return;
        String binding = view.optString("challenge");
        for (int i = 0; i < decisions.length(); i++) {
            var r = decisions.optJSONObject(i);
            if (r == null || r.optBoolean("notified") || !visible(r)) continue;
            int id = r.optInt("id");
            try {
                var open =
                        PendingIntent.getActivity(
                                c,
                                0,
                                new Intent(c, MainActivity.class)
                                        .addFlags(
                                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                        | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                manager.notify(
                        "route_review",
                        id,
                        new Notification.Builder(c, channel)
                                .setSmallIcon(R.drawable.orbita_link)
                                .setContentTitle(title(r))
                                .setContentText(r.optString("name"))
                                .setStyle(new Notification.BigTextStyle().bigText(details(r)))
                                .setOnlyAlertOnce(true)
                                .setVisibility(Notification.VISIBILITY_PRIVATE)
                                .setContentIntent(open)
                                .setAutoCancel(true)
                                .build());
                panel.workspaceAction(binding, "reviews/" + id + "/notified", new JSONObject());
            } catch (Exception e) {
                ClientJournal.add(c, "Заявки · не удалось подтвердить доставку уведомления");
            }
        }
    }

    static void rows(MainActivity a, android.widget.LinearLayout parent, JSONArray list) {
        for (int i = 0; list != null && i < list.length(); i++) {
            var r = list.optJSONObject(i);
            if (r == null || !visible(r)) continue;
            boolean rejected = "rejected".equals(r.optString("status"));
            View row =
                    a.choiceRow(
                            parent,
                            r.optString("name"),
                            rejected
                                    ? "Отклонено"
                                    : ("issuing".equals(r.optString("status"))
                                            ? "Оформляется"
                                            : "На рассмотрении"),
                            false,
                            R.drawable.orbita_link,
                            () -> show(a, r, null, () -> {}));
            row.setEnabled(rejected);
            row.setClickable(rejected);
        }
    }

    static void show(MainActivity a, JSONObject r, Runnable tryIt, Runnable close) {
        Dialog dialog = new Dialog(a);
        var body = a.column(20);
        body.setBackground(a.shape(MainActivity.CARD, 18));
        a.label(body, title(r), 23, Color.WHITE, true);
        a.label(body, details(r), 15, MainActivity.MUTED, false);
        if (tryIt != null)
            a.button(
                    body,
                    "Попробовать подключение",
                    true,
                    () -> {
                        dialog.dismiss();
                        tryIt.run();
                    });
        a.button(body, tryIt == null ? "Понятно" : "Позже", tryIt == null, dialog::dismiss);
        dialog.setOnDismissListener(d -> close.run());
        a.showDialog(dialog, body);
    }
}
