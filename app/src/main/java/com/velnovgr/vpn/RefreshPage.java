package com.velnovgr.vpn;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/** Refresh at either scroll boundary without consuming ordinary scrolling or field taps. */
final class RefreshPage extends LinearLayout {
    private final Runnable refresh;
    private float downX, downY;
    private boolean atTop, atBottom;

    RefreshPage(Context context, Runnable refresh) {
        super(context);
        this.refresh = refresh;
        setOrientation(VERTICAL);
        setClickable(true);
    }

    private boolean scrollsAt(View v, float x, float y, int direction) {
        if (!v.isShown()) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        if (x < loc[0] || x > loc[0] + v.getWidth() || y < loc[1] || y > loc[1] + v.getHeight())
            return false;
        if (v.canScrollVertically(direction)) return true;
        if (v instanceof ViewGroup g)
            for (int i = 0; i < g.getChildCount(); i++)
                if (scrollsAt(g.getChildAt(i), x, y, direction)) return true;
        return false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        float x = e.getRawX(), y = e.getRawY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = x;
            downY = y;
            atTop = !scrollsAt(this, x, y, -1);
            atBottom = !scrollsAt(this, x, y, 1);
        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            float dy = y - downY;
            if (Math.abs(dy) > 64 * getResources().getDisplayMetrics().density
                    && Math.abs(dy) > 1.6f * Math.abs(x - downX)
                    && (dy < 0 ? atBottom : atTop)) {
                MotionEvent cancel = MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                refresh.run();
                return true;
            }
        }
        return super.dispatchTouchEvent(e);
    }
}
