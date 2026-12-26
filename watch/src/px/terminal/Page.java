package px.terminal;

import android.graphics.*;

/** 终端右边的一页：任务（Todo）、设置（Sets）。手指动作由 Screen 分好以后交过来 */
abstract class Page {
    static final int INK = 0xFFD6FFFF, CYAN = 0xFF7DF0F5, NAME = 0xFF4FA9B6, GLOW = 0xFF12B4DC, GOLD = 0xFFD2AB5E, MUTE = 0xFF8493A6, RED = 0xFFFF6A5E;

    final Screen v;
    final Store st;
    final Paint p = new Paint();
    float scroll;

    Page(Screen v, Store st, Typeface pixel) { this.v = v; this.st = st; p.setTypeface(pixel); }

    float unit() { return Math.max(1, Math.round(v.getWidth() / 466f)); }

    abstract void draw(Canvas c);
    /** 整列的上边、整列有多高 */
    abstract float top();
    abstract float total();
    abstract void press(float x, float y);
    /** 手指挪开或翻页了，刚才按的不算 */
    abstract void release();
    abstract void tap(float x, float y);

    void reset() { scroll = 0; release(); }

    /** 内容滚动 dy；最下面一行能滚到屏高的 0.83 */
    void scroll(float dy) {
        scroll = Math.max(0, Math.min(Math.max(0, top() + total() - v.getHeight() * .83f), scroll + dy));
        release();
    }

    /** 按住不动 0.6 秒，只有任务页用 */
    void held() { }

    // ---- 拖动排序，只有任务页用 ----
    /** 开始拖按着的这一行；拖不了就返回 false */
    boolean grab(float y) { return false; }
    /** 手指按在拖动排序的横条上吗 */
    boolean onGrip() { return false; }
    boolean dragging() { return false; }
    void drag(float y) { }
    void drop(boolean ok) { }

    void put(Canvas c, String t, float left, float base, float size, int color, boolean glow) {
        p.setTextSize(size * unit());
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        if (glow) p.setShadowLayer(v.getWidth() * .022f, 0, 0, GLOW); else p.clearShadowLayer();
        c.drawText(t, Math.round(left), Math.round(base), p);
        p.clearShadowLayer();
    }
    void mid(Canvas c, String t, float mid, float base, int color, boolean glow) { put(c, t, mid - wide(t, 36) / 2, base, 36, color, glow); }
    float wide(String t, float size) { p.setTextSize(size * unit()); return p.measureText(t); }
}
