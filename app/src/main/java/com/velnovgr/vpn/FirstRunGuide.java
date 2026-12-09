package com.velnovgr.vpn;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.*;

import org.json.JSONObject;

import java.util.function.IntConsumer;

final class FirstRunGuide {
    static final String ROUTES =
            "Русский VPN даёт российский адрес выхода. Каскадный VPN передаёт трафик через"
                + " несколько узлов. Выберите доступный вам маршрут.";
    private final MainActivity host;
    private Integer current;
    private int displayed = -2;

    FirstRunGuide(MainActivity host) {
        this.host = host;
    }

    int step() {
        if (current == null)
            current =
                    host.getSharedPreferences("walkthrough", Context.MODE_PRIVATE)
                            .getInt("step", 0);
        return current;
    }

    void set(int step) {
        current = step;
        host.getSharedPreferences("walkthrough", Context.MODE_PRIVATE)
                .edit()
                .putInt("step", step)
                .apply();
    }

    void render(
            LinearLayout parent,
            JSONObject workspace,
            JSONObject profile,
            int page,
            IntConsumer action,
            Runnable skip) {
        int step = step();
        if (step < 0 || step > 8) return;
        boolean bound = workspace != null && workspace.has("device");
        boolean create =
                bound
                        && workspace.optBoolean("can_create_connection")
                        && workspace.optJSONArray("routes") != null
                        && workspace.optJSONArray("routes").length() > 0;
        String title, body, button;
        switch (step) {
            case 0 -> {
                title = "Освоиться в VakaVPN?";
                body = "Вместе выберем маршрут, включим VPN и проверим связь.";
                button = "Начать обучение";
            }
            case 1 -> {
                title = "Переход между экранами";
                body =
                        bound
                                ? "Смахните влево к подключениям. Точки внизу показывают, где вы"
                                      + " сейчас."
                                : "Войдите в браузере и выберите устройство в приложении. Затем"
                                      + " попробуем навигацию.";
                button = bound ? "К подключениям" : "";
            }
            case 2 -> {
                title = "Создайте подключение";
                body =
                        create
                                ? ROUTES
                                : "Новые подключения сейчас недоступны. Выберите готовое"
                                      + " подключение или дождитесь согласования заявки.";
                button =
                        create
                                ? "Новое подключение"
                                : profile != null ? "Использовать текущее" : "";
            }
            case 3 -> {
                title = "Настройте трафик";
                body =
                        "Вы можете задать сайты и приложения для VPN и прямого доступа. Откройте"
                            + " правила и затем вернитесь к обучению.";
                button = "Правила трафика";
            }
            case 4 -> {
                title = "Включать VPN автоматически?";
                body =
                        "Посмотрите параметры запуска после перезагрузки. Включайте только то, что"
                            + " вам подходит.";
                button = "Настроить автозапуск";
            }
            case 5 -> {
                title = "Включите VPN";
                body =
                        profile == null
                                ? "Выберите доступное подключение в списке. Заявку можно"
                                      + " использовать после одобрения."
                                : "Коснитесь круга на главной. Когда туннель заработает, он"
                                      + " засветится.";
                button =
                        profile == null
                                ? "К подключениям"
                                : TunnelService.running ? "" : "Включить VPN";
            }
            case 6 -> {
                title = "Откройте карточку подключения";
                body =
                        "Нажмите на название маршрута под кругом. В карточке видны адреса, скорость"
                            + " и длительность сеанса.";
                button = "Открыть карточку";
            }
            case 7 -> {
                title = "Проверьте доступность";
                body =
                        "Перейдите на экран сервисов. Цвет, время ответа и имя подключения"
                            + " показывают результат каждой проверки.";
                button = "К сервисам";
            }
            default -> {
                title = "Обучение пройдено";
                body = "Вы можете повторить проверку сервисов в любое время.";
                button = "Готово";
            }
        }
        LinearLayout card = host.column(14);
        var bg = host.shape(0xff211b2c, 16);
        bg.setStroke(host.dp(1), 0xff59436d);
        card.setBackground(bg);
        host.label(
                card,
                step == 0
                        ? "Знакомство с приложением"
                        : step == 8 ? "Готово" : "Шаг " + step + " из 7",
                12,
                MainActivity.ACCENT,
                true);
        host.label(card, title, 19, Color.WHITE, true);
        host.label(card, body, 14, MainActivity.MUTED, false);
        LinearLayout actions = new LinearLayout(host);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(actions);
        if (!button.isEmpty()) link(actions, button, () -> action.accept(step));
        if (step == 4)
            link(
                    actions,
                    "Позже",
                    () -> {
                        set(5);
                        action.accept(-2);
                    });
        if (step != 8) link(actions, step == 0 ? "Пропустить обучение" : "Пропустить", skip);
        parent.addView(card, Math.min(1, parent.getChildCount()));
        if (displayed != step && ValueAnimator.areAnimatorsEnabled()) {
            card.setAlpha(.2f);
            card.setTranslationY(host.dp(5));
            card.animate().alpha(1).translationY(0).setDuration(220).start();
        }
        displayed = step;
    }

    private void link(LinearLayout row, String text, Runnable action) {
        TextView link = new TextView(host);
        link.setText(text);
        link.setTextColor(MainActivity.ACCENT);
        link.setTextSize(13);
        link.setPadding(host.dp(4), 0, host.dp(10), 0);
        link.setMinHeight(host.dp(44));
        link.setGravity(Gravity.CENTER_VERTICAL);
        link.setFocusable(true);
        link.setOnClickListener(v -> action.run());
        row.addView(link);
    }
}
