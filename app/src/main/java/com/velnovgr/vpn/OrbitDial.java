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
    private final Bitmap field;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF artwork = new RectF(-260, -160, 260, 160);
    private final Shader halo =
            new RadialGradient(
                    0,
                    0,
                    121,
                    new int[] {0x00cba1ff, 0x00cba1ff, 0x50cba1ff, 0x00cba1ff},
                    new float[] {0f, .69f, .73f, 1f},
                    Shader.TileMode.CLAMP);
    private boolean running, connected;
    private float scale, angle = -80, speed, light;
    private long lastFrame;

    OrbitDial(Context context, Runnable toggle) {
        super(context);
        setWillNotDraw(false);
        field = BitmapFactory.decodeResource(getResources(), R.drawable.orbit_field);
        button = new Button(context);
        button.setAllCaps(false);
        button.setTextColor(0xfff0e5ff);
        button.setTextSize(13);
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

    void state(boolean active, boolean verified) {
        if (running == active && connected == verified) return;
        running = active;
        connected = verified;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        scale =
                Math.min(
                        MeasureSpec.getSize(widthSpec) / 310f,
                        MeasureSpec.getSize(heightSpec) / 260f);
        LayoutParams lp = (LayoutParams) button.getLayoutParams();
        lp.width = lp.height = Math.round(172 * scale);
        button.setPadding(0, Math.round(65 * scale), 0, 0);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        float targetSpeed = connected ? 12.5f : running ? 48 : 0;
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        float mix = animate ? (float) -Math.expm1(-dt / .42) : 1;
        speed += (targetSpeed - speed) * mix;
        light += ((connected ? 1f : 0f) - light) * mix;
        if (animate) angle = (angle + speed * dt) % 360;
        int saved = canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(field, null, artwork, paint);
        paint.setShader(halo);
        paint.setAlpha(Math.round(255 * light));
        canvas.drawCircle(0, 0, 121, paint);
        paint.setShader(null);
        paint.setColor(0xffc7a6dd);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.35f);
        canvas.drawArc(-102, -102, 102, 102, angle - 207, 207, false, paint);
        canvas.rotate(angle);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xfff2dfff);
        canvas.drawCircle(102, 0, 2.45f, paint);
        canvas.restoreToCount(saved);
        if (animate
                && isShown()
                && getWindowVisibility() == VISIBLE
                && (running || speed > .1f || light > .004f)) postInvalidateOnAnimation();
    }
}
