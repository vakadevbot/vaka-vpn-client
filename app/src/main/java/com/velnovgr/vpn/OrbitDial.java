package com.velnovgr.vpn;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;

/**
 * Decorative motion follows the state of the tunnel. A native button handles input and TalkBack.
 */
final class OrbitDial extends FrameLayout {
    final Button button;
    private final android.graphics.drawable.Drawable mark;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader halo =
            new RadialGradient(
                    0,
                    0,
                    99,
                    new int[] {0x00bb82f2, 0x3db47aef, 0x17a866ec, 0x009b5cea},
                    new float[] {.69f, .76f, .88f, 1},
                    Shader.TileMode.CLAMP);
    private final Shader face =
            new RadialGradient(0, 0, 74.5f, 0xff28232f, 0xff201e26, Shader.TileMode.CLAMP);
    private boolean running, connected;
    private float scale, light;
    private long started, lastFrame;

    OrbitDial(Context context, Runnable toggle) {
        super(context);
        setWillNotDraw(false);
        mark = context.getDrawable(R.drawable.orbita_mark).mutate();
        mark.setBounds(-23, -25, 23, 9);
        mark.setTint(0xffaaa6ae);
        button = new Button(context);
        button.setAllCaps(false);
        button.setTextColor(0xfff0e5ff);
        button.setTextSize(12);
        button.setMinWidth(0);
        button.setMinHeight(0);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33d1adff), null, mask));
        button.setOnClickListener(v -> toggle.run());
        addView(button, new LayoutParams(1, 1, Gravity.CENTER));
    }

    private boolean stopping;

    void stopping(boolean value) {
        stopping = value;
    }

    void state(boolean active, boolean verified) {
        if (running == active && connected == verified) return;
        if (active && (!running || connected) && !verified) started = SystemClock.uptimeMillis();
        if (active || verified) mark.setTintList(null);
        else mark.setTint(0xffaaa6ae);
        running = active;
        connected = verified;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        scale =
                Math.min(
                        MeasureSpec.getSize(widthSpec) / 200f,
                        MeasureSpec.getSize(heightSpec) / 200f);
        LayoutParams lp = (LayoutParams) button.getLayoutParams();
        lp.width = lp.height = Math.round(149 * scale);
        button.setPadding(0, Math.round(49 * scale), 0, 0);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        float target = connected ? 1f : running ? .17f : 0f;
        light += (target - light) * (animate ? (float) -Math.expm1(-dt / .10) : 1f);
        int saved = canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(halo);
        paint.setAlpha(Math.round(255 * light));
        canvas.drawCircle(0, 0, 99, paint);
        paint.setAlpha(255);
        paint.setShader(face);
        canvas.drawCircle(0, 0, 74.5f, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xff605b68);
        paint.setStrokeWidth(1);
        canvas.drawCircle(0, 0, 74.5f, paint);
        paint.setColor(0x0cffffff);
        paint.setStrokeWidth(.65f);
        canvas.drawCircle(0, 0, 71, paint);
        if (light > .001f && !running || connected) {
            paint.setColor(0xffc998f4);
            paint.setAlpha(Math.round(light * 255));
            paint.setStrokeWidth(1.55f);
            canvas.drawCircle(0, 0, 74.5f, paint);
        }
        if (running && !connected) {
            paint.setColor(0xffd4abfa);
            paint.setStrokeWidth(2.15f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float angle = animate ? ((now - started) % 1650) * 360f / 1650f : 0;
            canvas.drawArc(
                    -74.5f,
                    -74.5f,
                    74.5f,
                    74.5f,
                    (stopping ? -angle : angle) - 90,
                    57.6f,
                    false,
                    paint);
        }
        mark.draw(canvas);
        canvas.restoreToCount(saved);
        if (animate && isShown() && (running && !connected || Math.abs(target - light) > .001f))
            postInvalidateOnAnimation();
    }
}
