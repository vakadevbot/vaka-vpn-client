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
    private final android.graphics.drawable.Drawable mark;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF artwork = new RectF(-260, -160, 260, 160);
    private final Shader halo =
            new RadialGradient(
                    0,
                    0,
                    121,
                    new int[] {0x00cba1ff, 0x00cba1ff, 0x99ae65ff, 0x00cba1ff},
                    new float[] {0f, .69f, .73f, 1f},
                    Shader.TileMode.CLAMP);
    private final Shader graphite = disk(0xff3c3b45, 0xff201f29);
    private final Shader preparing = disk(0xff59436d, 0xff2b2034);
    private final Shader amethyst = disk(0xff704794, 0xff382146);
    private final ColorMatrixColorFilter gray;

    private static Shader disk(int top, int base) {
        return new RadialGradient(-17, -39, 130, top, base, Shader.TileMode.CLAMP);
    }

    private boolean running, connected;
    private float scale, angle = -80, speed, light;
    private long lastFrame;

    OrbitDial(Context context, Runnable toggle) {
        super(context);
        setWillNotDraw(false);
        ColorMatrix neutral = new ColorMatrix();
        neutral.setSaturation(0);
        gray = new ColorMatrixColorFilter(neutral);
        field = BitmapFactory.decodeResource(getResources(), R.drawable.orbit_field);
        mark = context.getDrawable(R.drawable.brand);
        mark.setBounds(-24, -34, 24, 14);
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
        if (active && !running && !verified) speed = 180;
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
        float targetSpeed = running && !connected ? 160 : 0;
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        float mix = animate ? (float) -Math.expm1(-dt / .13) : 1;
        speed += (targetSpeed - speed) * mix;
        light += ((connected ? 1f : running ? .42f : 0f) - light) * mix;
        if (animate) angle = (angle + speed * dt) % 360;
        int saved = canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setColorFilter(running || connected ? null : gray);
        canvas.drawBitmap(field, null, artwork, paint);
        paint.setColorFilter(null);
        paint.setShader(halo);
        paint.setAlpha(Math.round(255 * light));
        canvas.drawCircle(0, 0, 121, paint);
        paint.setShader(null);
        paint.setAlpha(255);
        paint.setShader(connected ? amethyst : running ? preparing : graphite);
        canvas.drawCircle(0, 0, 88, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(connected ? 0xffae65ff : running ? 0xffaf83fe : 0xff666574);
        paint.setStrokeWidth(connected ? 2.8f : 1.4f);
        canvas.drawCircle(0, 0, 88, paint);
        paint.setColor(connected ? 0xaaae65ff : 0x44848393);
        paint.setStrokeWidth(1);
        canvas.drawCircle(0, 0, 101, paint);
        if (running && !connected) {
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 32; i++) {
                float f = i / 31f;
                paint.setColor(
                        Color.argb(
                                (int) (18 + 237 * f),
                                (int) (174 + 66 * f),
                                (int) (101 + 96 * f),
                                255));
                paint.setStrokeWidth(1.3f + 2.5f * f);
                canvas.drawArc(-101, -101, 101, 101, angle - 96 + i * 3, 3.8f, false, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setColor(connected ? 0xfff0c5ff : 0xffe6e3ec);
        paint.setTextSize(55);
        mark.draw(canvas);
        canvas.restoreToCount(saved);
        if (animate
                && isShown()
                && getWindowVisibility() == VISIBLE
                && ((running && !connected)
                        || speed > .1f
                        || Math.abs(light - (connected ? 1f : 0f)) > .004f))
            postInvalidateOnAnimation();
    }
}
