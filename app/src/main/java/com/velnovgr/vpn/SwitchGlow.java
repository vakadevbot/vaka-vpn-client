package com.velnovgr.vpn;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.View;

/** A single moving highlight, scoped to the lifetime of the pending row. */
final class SwitchGlow extends GradientDrawable implements View.OnAttachStateChangeListener {
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix transform = new Matrix();
    private final ValueAnimator sweep = ValueAnimator.ofFloat(0f, 1f);
    private final int radius;
    private final long started;

    static void attach(View row, int radius, int stroke, long started) {
        SwitchGlow glow = new SwitchGlow(radius, stroke, started);
        row.setBackground(glow);
        row.addOnAttachStateChangeListener(glow);
        if (row.isAttachedToWindow()) glow.onViewAttachedToWindow(row);
    }

    private SwitchGlow(int radius, int stroke, long started) {
        this.radius = radius;
        this.started = started;
        setCornerRadius(radius);
        setStroke(stroke, 0xffc48bff);
        setColor(0xff492771);
        light.setShader(new LinearGradient(0, 0, 1, 0,
                new int[]{0x00ce9cff, 0x88bd79ff, 0x00ce9cff}, null, Shader.TileMode.CLAMP));
        sweep.setDuration(1850);
        sweep.setInterpolator(new android.view.animation.LinearInterpolator());
        sweep.setRepeatCount(ValueAnimator.INFINITE);
        sweep.addUpdateListener(a -> {
            float pulse = (float) Math.sin(Math.PI * a.getAnimatedFraction());
            light.setAlpha(130 + Math.round(125 * pulse));
            invalidateSelf();
        });
    }

    @Override public void draw(Canvas canvas) {
        super.draw(canvas);
        float phase = sweep.isStarted() ? sweep.getAnimatedFraction() : .5f;
        int width = getBounds().width();
        transform.setScale(width, 1);
        transform.postTranslate(width * (phase * 2 - 1), 0);
        light.getShader().setLocalMatrix(transform);
        canvas.drawRoundRect(0, 0, width, getBounds().height(), radius, radius, light);
    }

    @Override public void onViewAttachedToWindow(View v) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        sweep.start();
        sweep.setCurrentPlayTime((SystemClock.elapsedRealtime() - started) % sweep.getDuration());
    }

    @Override public void onViewDetachedFromWindow(View v) {
        sweep.cancel();
    }
}
