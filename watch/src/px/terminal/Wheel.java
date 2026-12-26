package px.terminal;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;

/**
 * 选几点的滚轮：左边小时，右边分钟，上下滑着选，转表冠动最后碰过的那一列。点最下面的“确定”就定下；点“返回”或向右滑就退出，不改。
 * 分钟 5 分钟一格；原来的时间不在格子上（例如 7:32）时，多出它那一格。
 */
final class Wheel extends View {
    private final Paint p = new Paint();
    private final Typeface pixel;
    private final java.util.function.IntConsumer done;
    private final Runnable back;
    private final int[][] all = {new int[24], null};
    private final float[] at = new float[2], from = new float[2];      // 每一列停在第几格（滑动时带小数）；松手时从哪里滑过去
    private final int[] to = new int[2];                               // 松手后停到第几格
    private final long[] t0 = new long[2];                             // 什么时候松的手；没在滑就是 0
    private int col, tick;
    private float downX, downY, lastY, start, turn;
    private boolean drag, side;                                        // side：手指在往右滑，不是在转滚轮
    private VelocityTracker speed;

    Wheel(Context c, int was, java.util.function.IntConsumer done, Runnable back) {
        super(c);
        this.back = back;
        this.done = done;
        pixel = Typeface.createFromAsset(c.getAssets(), "pixel.otf");
        for (int k = 0; k < 24; k++) all[0][k] = k;
        java.util.TreeSet<Integer> m = new java.util.TreeSet<>();
        for (int k = 0; k < 60; k += 5) m.add(k);
        m.add(was % 60);
        all[1] = m.stream().mapToInt(x -> x).toArray();
        at[0] = was / 60;
        at[1] = m.headSet(was % 60).size();
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    private float u() { return getWidth() / 466f; }
    private float row() { return 66 * u(); }
    private int value(int c) { return all[c][Math.floorMod(Math.round(at[c]), all[c].length)]; }
    int now() { return value(0) * 60 + value(1); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                drag = side = false;
                downX = e.getX();
                downY = lastY = y;
                if (y < getHeight() * .8f) { col = e.getX() < getWidth() / 2f ? 0 : 1; t0[col] = 0; start = at[col]; tick = Math.round(start); }
                speed = VelocityTracker.obtain();
                speed.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (speed != null) speed.addMovement(e);
                if (!drag && e.getX() - downX > 24 * u() && e.getX() - downX > 1.5f * Math.abs(y - downY)) side = true;
                if (side) return true;
                if (downY >= getHeight() * .8f) return true;
                if (!drag && Math.abs(y - downY) < 8 * u()) return true;
                drag = true;
                at[col] -= (y - lastY) / row();
                lastY = y;
                click();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (side) { if (e.getX() - downX > getWidth() * .2f) back.run(); }
                else if (downY >= getHeight() * .8f) { if (y >= getHeight() * .8f) { if (e.getX() < getWidth() * .5f) back.run(); else { settle(); done.accept(now()); } } }
                else if (drag) { speed.computeCurrentVelocity(1000); go(col, Math.round(at[col] - speed.getYVelocity() * .12f / row())); }
                else go(col, Math.round(start) + Math.round((y - getHeight() * .45f) / row()));      // 点上面或下面的一格：转到那一格
                // 接着往下，把测速的东西还回去
            case MotionEvent.ACTION_CANCEL:
                if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) go(col, Math.round(at[col]));
                if (speed != null) { speed.recycle(); speed = null; }
                return true;
        }
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e);
        turn -= e.getAxisValue(e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) ? MotionEvent.AXIS_SCROLL : MotionEvent.AXIS_VSCROLL);
        int n = (int) turn;
        if (n != 0) { turn -= n; go(col, (t0[col] == 0 ? Math.round(at[col]) : to[col]) + n); }
        return true;
    }

    private void go(int c, int k) { from[c] = at[c]; to[c] = k; t0[c] = SystemClock.uptimeMillis(); invalidate(); }

    /** 还在滑的直接到位 */
    private void settle() { for (int c = 0; c < 2; c++) if (t0[c] != 0) { at[c] = to[c]; t0[c] = 0; } }

    /** 每过一格轻震一下 */
    private void click() {
        if (Math.round(at[col]) == tick) return;
        tick = Math.round(at[col]);
        if (Store.get(getContext()).set("vib") > 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private void put(Canvas c, String s, float x, float y, float size, int color, boolean glow) {
        p.setTypeface(pixel); p.setTextSize(size); p.setAntiAlias(false); p.setTextAlign(Paint.Align.CENTER); p.setColor(color);
        if (glow) p.setShadowLayer(getWidth() * .022f, 0, 0, 0xFF19A9C9); else p.clearShadowLayer();
        c.drawText(s, Math.round(x), Math.round(y + size * .36f), p);
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        float w = getWidth(), mid = getHeight() * .45f, u = u();
        for (int k = 0; k < 2; k++) {
            if (t0[k] != 0) {
                float q = Math.min(1, (SystemClock.uptimeMillis() - t0[k]) / 320f), z = 1 - (1 - q) * (1 - q) * (1 - q);
                at[k] = from[k] + (to[k] - from[k]) * z;
                if (q == 1) t0[k] = 0; else postInvalidateOnAnimation();
                if (k == col) click();
            }
            int n = Math.round(at[k]);
            for (int j = n - 2; j <= n + 2; j++) {
                float d = j - at[k], a = Math.abs(d);
                if (a > 2.3f) continue;
                int v = all[k][Math.floorMod(j, all[k].length)];
                String s = k == 0 ? "" + v : (v < 10 ? "0" : "") + v;
                put(c, s, w * (k == 0 ? .35f : .65f), mid + d * row(), (a < .5f ? 72 : 48) * u, a < .5f ? 0xFFD6FFFF : a < 1.5f ? 0xFF4FA9B6 : 0xFF234A52, a < .5f);
            }
        }
        put(c, ":", w / 2, mid, 72 * u, 0xFFD6FFFF, true);
        put(c, "返回", w * .385f, getHeight() * .885f, 36 * u, 0xFF4FA9B6, false);
        put(c, "确定", w * .615f, getHeight() * .885f, 36 * u, 0xFFD6FFFF, true);
    }
}
