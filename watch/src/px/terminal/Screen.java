package px.terminal;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import io.nayuki.qrcodegen.QrCode;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Random;

/**
 * 整块圆屏。五种画面：
 *   PAIR   没配对：二维码
 *   IDLE   没有指令，或暂停着：像素花 + "- Click to Receive -"
 *   RECV   指令到了还没看：像素花 + "- Click to Receive -"，点一下开始破译
 *   TEXT   正在做的一步，或任务做完的那句话（按住 1 秒就完成这一步，上方一排方块是第几步）：满屏乱码 → 正文逐字定住，末尾光标闪烁
 *   CLEAR  完成了一步：显示 _CLEAR_，2.2 秒后破译下一步；这时再按住 1 秒，刚才那一步不算完成，改成拆小
 */
final class Screen extends View {
    private static final int PAIR = 0, IDLE = 1, RECV = 2, TEXT = 3, CLEAR = 4;
    private static final int INK = 0xFFD6FFFF, BODY = 0xFF7DF0F5, GLOW = 0xFF12B4DC, DIM = 0xFF3E8C9C;
    private static final String JUNK = "!#$%&*+/<=>?@[]^{|}~0123456789ABCDEFGHKMNPRSTVXYZ";
    private static final float BOTTOM = .74f;                 // 显示步骤时，从屏高的这个比例往下是 _CANCEL_ 按钮
    private static final float LINE = 1.3f;                   // 行高是字号的几倍
    private static final int STEP = 45;                       // 乱码每 45 毫秒换一次
    private static final int FULL = 900, BODY0 = 1250, BODY1 = 3300; // 满屏乱码到此为止；正文第一个字、最后一个字定住（毫秒）

    /** 每条指令破译时的震动：出现时重震一下，逐字定住时轻轻地一下一下，全部定住时再重震一下（到 BODY1 为止） */
    private static final long[] DECODE = {0, 180, 1070, 25, 275, 25, 275, 25, 275, 25, 275, 25, 275, 25, 275, 25, 225, 260};

    static final String[] FLOWER = {
        ".............#.............",
        "............###............",
        "...........#####...........",
        "..........#######..........",
        "..........#######..........",
        ".........#########.........",
        ".........####.####.........",
        "....####..###.###..####....",
        "..#######..##.##..#######..",
        ".#########.##.##.#########.",
        ".#####.####.....####.#####.",
        "..####...............####..",
        "..######....###....######..",
        "...#######..###..#######...",
        "....#####...###...#####....",
        ".........#.......#.........",
        ".......###.......###.......",
        ".....#####..#.#..#####.....",
        ".....####..##.##..####.....",
        ".....###..###.###..###.....",
        ".....########.########.....",
        ".....########.########.....",
        ".....#######...#######.....",
        ".....######.....######.....",
    };

    private final Typeface pixel;
    private Bitmap petals;                                    // 画好的花，带光晕，只画一次
    private final Store st;
    private final Beep beep = new Beep();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random();
    private int mode = IDLE;
    private static final int HOLD = 1000;                      // 按住多少毫秒算按满
    private boolean goesOn;                                   // 完成以后，这个任务还有下一步
    private int pressed;                                      // 手指按下时落在 _CANCEL_ 上：3 是，0 不是
    private long heldAt;                                      // 从什么时候开始按住的；0 = 没按着
    private float downX, downY;
    private boolean spent;                                    // 这次按下已经用来完成、拆小或收起了：手指还没抬起，后面的动作都不算
    private static final int BYE = 5000;                      // 任务做完的那句话，破译完多少毫秒后自己收起
    private final Runnable full = this::full, settle = this::settle;
    private boolean showPair;
    private QrCode qr;
    private JSONObject step;                                  // 屏上显示的是哪一步；显示做完的那句话时是 null
    private String text = "";
    private long t0;
    private float size, scroll, maxScroll;
    private final ArrayList<String> lines = new ArrayList<>();
    private int[] lock, relapse;                              // 每个字定住的时刻；其中一部分字中途退回乱码的时刻（0 = 不退回）
    private final GestureDetector g;
    private final Stream stream;

    // ---- 左右三页：0 是终端，1 是任务，2 是设置。向左滑到下一页，向右滑或按返回键回上一页；页面跟着手指走，松手停在近的一页 ----
    private Page[] pages;                                     // 任务、设置、今天做完的
    private float page, from;                                 // 现在在第几页，滑到一半就是小数；手指按下时在第几页
    private int axis;                                         // 这次手指往哪边动：0 还没定，1 左右翻页，2 上下
    private float x0, y0, yPrev;
    private VelocityTracker speed;
    private ValueAnimator glide;
    private boolean own;                                      // 正在处理手表自己这边的改动
    private final Runnable pick = () -> { if (axis == 0 && speed != null && from == 1 && pages[0].grab(yPrev)) axis = 3; };   // 在任务上按住一会儿：开始拖
    private final Runnable keep = () -> { if (axis == 0 && speed != null && from == 1) pages[0].held(); };                                 // 在做过的一步上长按：撤销
    private String looking = "";                              // 正在看做过的哪一步时，记着正在做的是哪一步；没在看就是空的

    Screen(Context c, Store st) {
        super(c);
        pixel = Typeface.createFromAsset(c.getAssets(), "pixel.otf");
        this.st = st;
        stream = new Stream(pixel);
        pages = new Page[]{new Todo(this, st, pixel), new Sets(this, st, pixel), new Today(this, st, pixel)};
        g = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) { tap(); return true; }
            @Override public void onLongPress(MotionEvent e) {
                showPair = true; mode = PAIR; invalidate();
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { scroll(dy); return true; }
        });
    }

    void pause() { beep.stop(); unlook(); lock(); turn(0, false); }

    /** 停在终端以外的一页时，返回那一页 */
    private Page shown() { return page == 0 || page != Math.round(page) ? null : pages[Math.round(page) - 1]; }

    /** 翻到第 to 页 */
    private void turn(int to, boolean slide) {
        if (glide != null) glide.cancel();
        if (!slide) { page = to; arrive(); return; }
        glide = ValueAnimator.ofFloat(page, to).setDuration(Math.round(60 + 200 * Math.min(1, Math.abs(to - page))));
        glide.setInterpolator(new DecelerateInterpolator());
        glide.addUpdateListener(a -> { page = (float) a.getAnimatedValue(); if (page == to) arrive(); invalidate(); });
        glide.start();
    }

    /** 到终端上看任务 t 里做过的一步 s，任务不变。翻回任务页就看完了 */
    void look(JSONObject t, JSONObject s) {
        JSONObject now = Tasks.step(st);
        looking = "=" + (now == null ? "" : now.optString("s"));
        name = t.optString("title");
        show(s);
        turn(0, true);
    }
    private String name = "";                                 // 正在看的那一步是哪个任务的
    private void unlook() { if (looking.isEmpty()) return; looking = ""; step = null; beep.stop(); mode = IDLE; }

    /** 停稳了：没露出来的页都回到最上面 */
    private void arrive() {
        if (page > 0 && !looking.isEmpty()) { unlook(); own = true; refresh(); own = false; }
        if (!looking.isEmpty()) { invalidate(); return; }     // 看完翻回任务页，还停在原来的地方
        for (int k = 0; k < pages.length; k++) if (page != k + 1) pages[k].reset();
        invalidate();
    }

    /** 按了返回键：回上一页。已经在终端就返回 false */
    boolean home() {
        if (page == 0 && !looking.isEmpty()) { turn(1, true); return true; }    // 看做过的一步时，返回到任务页
        if (page == 0) return false;
        turn((int) Math.ceil(page) - 1, true);
        return true;
    }

    /** 在任务页或设置页改了东西：告诉另外两端。go：接着回终端做这一步 */
    void changed(boolean go) {
        Link.act(getContext(), "sync", "");
        own = true;
        refresh();
        own = false;
        if (go) { open(); turn(0, true); }
        invalidate();
    }

    String junk(int n) { StringBuilder b = new StringBuilder(); while (b.length() < n) b.append(junk()); return b.toString(); }

    void sample() { beep.decode(0, 260); }

    /** 左右翻页，和任务页、设置页里的手指动作。返回 true 表示归这里管，终端不再处理。锁屏时也能翻页：要横着滑过一段，蹭一下不会翻 */
    private boolean swipe(MotionEvent e) {
        if (!st.p.getBoolean("paired", false)) return false;
        int a = e.getActionMasked();
        float w = getWidth(), slop = w * .05f, dx = e.getX() - x0, dy = e.getY() - y0;
        boolean up = a == MotionEvent.ACTION_UP;
        if (a == MotionEvent.ACTION_DOWN) {
            if (glide != null) glide.cancel();
            if (speed != null) speed.recycle();
            speed = VelocityTracker.obtain();
            axis = page == Math.round(page) ? 0 : 1;          // 正在滑的时候按住：接着跟手
            from = page;
            x0 = e.getX();
            y0 = yPrev = e.getY();
            dx = dy = 0;
            if (shown() != null) shown().press(x0, y0);
            if (page == 1) { postDelayed(pick, 350); postDelayed(keep, 600); }
        }
        if (speed == null) return false;
        speed.addMovement(e);
        Page q = from == 0 || from != Math.round(from) ? null : pages[Math.round(from) - 1];
        if ((a == MotionEvent.ACTION_MOVE || up) && axis == 0 && Math.hypot(dx, dy) > slop) {
            removeCallbacks(pick);
            removeCallbacks(keep);
            boolean side = Math.abs(dx) > Math.abs(dy) * 1.2f && (from > 0 || dx < 0);
            axis = side ? 1 : q != null && q.onGrip() && q.grab(e.getY()) ? 3 : 2;
            if (axis == 1) {
                x0 += Math.signum(dx) * slop;                 // 从刚刚算作翻页的那个位置开始跟手
                dx = e.getX() - x0;
                if (q != null) q.release();
                else {                                        // 终端那边：按住、点按都作废
                    removeCallbacks(full);
                    removeCallbacks(settle);
                    heldAt = 0;
                    pressed = 0;
                    MotionEvent x = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
                    g.onTouchEvent(x);
                    x.recycle();
                }
            }
        }
        if (axis == 1 && (a == MotionEvent.ACTION_MOVE || up)) { page = Math.max(0, Math.min(pages.length, from - dx / w)); invalidate(); }
        if (axis == 2 && q != null && a == MotionEvent.ACTION_MOVE) q.scroll(yPrev - e.getY());
        if (axis == 3 && (a == MotionEvent.ACTION_MOVE || up)) q.drag(e.getY());
        yPrev = e.getY();
        if (up || a == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(pick);
            removeCallbacks(keep);
            speed.computeCurrentVelocity(1000);
            float vx = speed.getXVelocity();
            speed.recycle();
            speed = null;
            if (axis == 1) {
                boolean far = Math.abs(page - from) > .3f;
                int to = vx < -w * .8f || far && page > from ? (int) Math.ceil(page) : vx > w * .8f || far ? (int) Math.floor(page) : Math.round(from);
                turn(to, true);
            } else if (axis == 3) q.drop(up);
            else if (q != null) { if (axis == 0 && up) q.tap(e.getX(), e.getY()); else q.release(); }
        }
        return axis == 1 || from != 0;
    }

    void scroll(float dy) {
        if (shown() != null) { shown().scroll(dy); return; }
        if (mode != TEXT) return;
        scroll = Math.max(0, Math.min(maxScroll, scroll + dy));
        invalidate();
    }

    /**
     * 显示正文时，袖子、手掌蹭到什么也不发生，只有滚动长文有效。
     * 按住任意位置 HOLD 毫秒：显示的是步骤 → 完成；显示的是做完的那句话 → 收起。屏上是 _CLEAR_ 时再按住 HOLD 毫秒 → 刚才那一步改成拆小。
     * 待机画面认长按（调出二维码）。
     */
    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) spent = false;
        if (spent) return true;
        if (swipe(e)) { uncut(); return true; }
        boolean still = mode == TEXT && looking.isEmpty() && t0 != 0 && SystemClock.uptimeMillis() - t0 >= BODY1;   // 破译完了
        if (a == MotionEvent.ACTION_DOWN) {
            g.setIsLongpressEnabled(mode == IDLE);
            pressed = still && busy() ? key(e) : 0;           // 正在拆：_CANCEL_ 点得到
            if (mode == TEXT && looking.isEmpty() && !busy()) {          // 第一次按住：按满就完成这一步。乱码还没走完也算
                heldAt = SystemClock.uptimeMillis();
                postDelayed(full, HOLD);
                postDelayed(settle, 200);
                invalidate();
            } else if (mode == CLEAR) {                       // 屏上是 _CLEAR_ 时再按住：按满就改成拆小刚才那一步。手指按着时先不换下一步
                cutAt = SystemClock.uptimeMillis();
                removeCallbacks(next);
                postDelayed(cut, HOLD);
                invalidate();
            }
            downX = e.getX(); downY = e.getY();
        } else if (heldAt != 0) {
            boolean moved = Math.hypot(e.getX() - downX, e.getY() - downY) > getWidth() * .08f;
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_DOWN || moved) {
                removeCallbacks(full);
                removeCallbacks(settle);
                heldAt = 0;
                invalidate();
            }
        } else if (cutAt != 0 && (a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_DOWN || Math.hypot(e.getX() - downX, e.getY() - downY) > getWidth() * .08f || a == MotionEvent.ACTION_UP && turning())) {
            uncut();                                           // 没按满就松手，或手指滑开了：什么都不做
            pressed = 0;
        } else if (a == MotionEvent.ACTION_UP && pressed != 0) {
            uncut();
            int k = busy() && key(e) == pressed ? pressed : 0;
            pressed = 0;
            if (k == 3) { lock(); Link.act(getContext(), "unsplit", step.optString("s")); return true; }
        }
        if (a == MotionEvent.ACTION_UP && cutAt != 0) uncut();
        return g.onTouchEvent(e);
    }

    /** 屏幕锁着时，手表的返回手势和返回键也不起作用 */
    @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
        super.onLayout(ch, l, t, r, b);
        if (android.os.Build.VERSION.SDK_INT >= 29)           // 请系统不要把边缘滑动当成返回
            setSystemGestureExclusionRects(java.util.Collections.singletonList(new Rect(0, 0, r - l, b - t)));
    }

    boolean locked() { return looking.isEmpty() && mode == TEXT && locks(); }

    /** 设置里开着锁屏吗。开着时返回键不起作用；关着时，做完的那句话点一下就收起 */
    private boolean locks() { return st.set("lock") > 0; }

    /** 手指按着的都不算了 */
    private void lock() {
        uncut();
        heldAt = 0;
        pressed = 0;
        removeCallbacks(full);
        removeCallbacks(settle);
        invalidate();
    }

    /** 乱码没走完时按住 0.2 秒，或点一下：字马上全部定住 */
    private void settle() {
        if (mode != TEXT || SystemClock.uptimeMillis() - t0 >= BODY1) return;
        t0 = SystemClock.uptimeMillis() - BODY1 - 500;
        beep.stop();
        ((Main) getContext()).quiet();
        Link.buzz(getContext(), 0, 260);
        invalidate();
    }

    /** 第一次按满：完成这一步；显示的是做完的那句话时，收起它 */
    private void full() {
        heldAt = 0;
        if (mode != TEXT) return;
        spent = true;
        MotionEvent x = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        g.onTouchEvent(x);                                    // 不然松手会被当成点了一下：做完的那句话刚收起又被重放
        x.recycle();
        ((Main) getContext()).quiet();
        if (st.set("vib") > 0) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (step == null) leave(); else done();
    }

    /** 收起做完的那句话，接着看下一样 */
    private void leave() {
        beep.stop();
        mode = IDLE;
        if (st.peek() != null || Tasks.step(st) != null) open(); else refresh();
    }

    /** 屏上是任务做完的那句话：不用按住，过几秒自己收起 */
    private boolean bye() { return mode == TEXT && step == null; }

    private String clearedId = "";                           // 刚完成的是哪个任务
    private final Runnable next = () -> { if (mode == CLEAR) open(); };       // _CLEAR_ 显示完，接着下一步

    /** 完成这一步，显示 _CLEAR_ */
    private void done() {
        lock();
        JSONObject was = Tasks.head(st);
        if (was == null) { refresh(); return; }
        Tasks.done(st, step.optString("s"));
        JSONObject is = Tasks.head(st);
        goesOn = is != null && was.optString("id").equals(is.optString("id"));
        clearedId = was.optString("id");
        ((Todo) pages[0]).cleared(was.optString("id"), step.optString("s"), !goesOn);
        Link.act(getContext(), "sync", "");
        mode = CLEAR;
        clearAt = SystemClock.uptimeMillis();
        for (int i = 0; i < lock.length; i++) lock[i] = rnd.nextInt(OUT * 4 / 5);                              // 正文的每个字什么时候变成乱码
        for (int i = 1; i < clearLock.length - 1; i++) clearLock[i] = OUT + 350 + rnd.nextInt(700);                 // _CLEAR_ 的每个字什么时候定住
        postDelayed(next, SHOW);
        invalidate();
    }

    private static boolean same(JSONObject a, JSONObject b) { return a != null && b != null && a.optString("s").equals(b.optString("s")); }

    /** 按现在保存的东西决定显示哪种画面；正在看的做完的那句话不打断。 */
    void refresh() {
        if (!Link.tuned.isEmpty()) { ((Todo) pages[0]).tuned(Link.tuned); Link.tuned = ""; }
        if (!Link.fail.isEmpty()) { ((Todo) pages[0]).failed(Link.fail); Link.fail = ""; }
        if (mode == CLEAR) return;
        if (!looking.isEmpty()) {                             // 正在看做过的一步：正在做的没变就接着看
            JSONObject at = Tasks.step(st);
            if (st.peek() == null && looking.equals("=" + (at == null ? "" : at.optString("s")))) { invalidate(); return; }
            unlook();
        }
        int was = mode;
        JSONObject now = Tasks.step(st);
        if (mode == TEXT && (step == null || same(now, step) && st.peek() == null)) { invalidate(); return; }
        if (st.peek() != null) mode = RECV;
        else if (showPair || !st.p.getBoolean("paired", false)) mode = PAIR;
        else if (now == null) mode = IDLE;
        else if (Tasks.opened(st, now)) { show(now); t0 = SystemClock.uptimeMillis() - BODY1; }   // 看过的一步直接显示，不再破译
        else mode = RECV;
        if (mode == RECV && was != RECV && page > 0 && !own) turn(0, true);    // 别处来了新的一步：回到终端
        invalidate();
    }

    /** 破译下一样东西：先看任务做完的那句话，再看正在做的一步；都没有就回待机 */
    private void open() {
        beep.stop();
        JSONObject m = st.peek(), now = Tasks.step(st);
        if (m != null) {
            step = null;
            st.pop();
            begin(m.optString("x"));
        } else if (now != null) {
            Tasks.open(st, now);
            Link.act(getContext(), "sync", "");               // 从现在开始算这一步的时间
            show(now);
        } else { mode = IDLE; refresh(); }
    }

    private void show(JSONObject now) {
        step = now;
        begin("致... " + now.optString("x"));
    }

    private void tap() {
        switch (mode) {
            case RECV:
                ((Main) getContext()).quiet();
                open();
                break;
            case IDLE:                                        // 暂停着：点一下接着做；没有任务：翻到任务页，在那里纺织
                if (Tasks.head(st) == null) { if (st.p.getBoolean("paired", false)) turn(1, true); break; }
                if (!Tasks.paused(st)) break;
                Tasks.pause(st, false);
                Link.act(getContext(), "sync", "");
                refresh();
                break;
            case TEXT:
                if (SystemClock.uptimeMillis() - t0 < BODY1) { settle(); return; }
                if (!locks() && step == null) leave();
                break;
            case PAIR:
                if (st.p.getBoolean("paired", false)) { showPair = false; mode = IDLE; refresh(); }
        }
    }

    /** 打开应用直接进到指令时，排版会早于屏幕尺寸定下来：尺寸一定就重排 */
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (mode == TEXT && text != null && text.length() > 2) begin(text.substring(1, text.length() - 1));
    }

    private void begin(String x) {
        text = "\u3000" + x + "_";                              // 首行缩进一个字，末尾跟光标
        lock();
        mode = TEXT;
        scroll = 0;
        layoutText();
        int n = 0;
        for (String l : lines) n += l.length();
        lock = new int[n];
        relapse = new int[n];
        for (int i = 0; i < n; i++) {
            lock[i] = BODY0 + rnd.nextInt(BODY1 - BODY0);
            if (lock[i] < 2200 && rnd.nextInt(3) == 0) relapse[i] = 2200 + rnd.nextInt(150);
        }
        t0 = 0;                                               // 画出第一帧时才开始计时
        invalidate();
    }

    // ---- 排版：圆屏上每一行能放多宽，由这一行离圆心多远决定 ----
    private float chord(float yTop, float yBot) {
        float r = getWidth() / 2f - getWidth() * .055f, c = getHeight() / 2f;
        float d = Math.max(Math.abs(yTop - c), Math.abs(yBot - c));
        return d >= r ? 0 : 2 * (float) Math.sqrt(r * r - d * d);
    }

    /** 正文能用的上下边界：显示步骤时，上面留给方块，下面留给按钮 */
    private float upper() { return getHeight() * (step != null ? .2f : .17f); }
    private float lower() { return getHeight() * (step != null ? BOTTOM : .83f); }

    private void layoutText() {
        float mid = (upper() + lower()) / 2;
        for (int k = 4; k >= 3; k--) {                        // 字号是 12 的整数倍，像素才整齐
            size = 12 * k * unit();
            for (int n = 1; n <= 7; n++) {
                float h = n * size * LINE, top = mid - h / 2;
                float w = chord(top, top + h);
                if (w < size * 5 || step != null && h > lower() - upper()) break;
                wrap((float) Math.floor(w / size) * size);
                if (lines.size() <= n) { maxScroll = 0; return; }
            }
        }
        // 最小字号还放不下：按固定宽度排，用手指或表冠滚动
        wrap(9 * size);
        maxScroll = Math.max(0, lines.size() * size * LINE - (lower() - upper()) + size * .5f);
    }

    private void wrap(float w) {
        lines.clear();
        font(size);
        for (String para : text.split("\n")) {
            int a = 0;
            do {
                int b = a + Math.max(1, p.breakText(para, a, para.length(), true, w, null));
                if (b < para.length()) {
                    int q = b;
                    while (q > a + 1 && "，。、；：！？）》”’,.;:!?)_".indexOf(para.charAt(q)) >= 0) q--;  // 标点和光标不放行首
                    b = q;
                    while (q > a && word(para.charAt(q - 1)) && word(para.charAt(q))) q--;              // 英文单词不从中间断开
                    if (q > a) b = q;
                }
                lines.add(para.substring(a, b));
                a = b;
                while (a < para.length() && para.charAt(a) == ' ') a++;
            } while (a < para.length());
        }
    }

    /** 字体里的一个像素画成几个屏幕像素的基数：466 宽的屏是 1 */
    private int unit() { return Math.max(1, Math.round(getWidth() / 466f)); }

    private static boolean word(char c) { return c < 128 && Character.isLetterOrDigit(c); }

    private void font(float s) {
        p.setTypeface(pixel); p.setTextSize(s); p.setAntiAlias(false); p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT); p.setColor(INK); p.clearShadowLayer();
    }
    private void glow() { p.setShadowLayer(getWidth() * .022f, 0, 0, GLOW); }

    /** 居中写一行加粗的像素字：错开一个字体像素再写一遍 */
    private static final int OUT = 380;                       // 完成以后，正文多少毫秒变完乱码
    private long clearAt;                                     // 什么时候点的 CLEAR
    private final int[] clearLock = new int[7];

    /** 完成了一步：正文逐字变成乱码 → 满屏乱码退去，_CLEAR_ 和正文一样大，两边下划线不动，中间逐字定住 → 停一下，再逐字变成乱码 */
    private void clear(Canvas c) {
        long t = SystemClock.uptimeMillis() - clearAt;
        if (t < OUT) text(c);
        else {
            stream.fall(c, getWidth(), unit());
            if (t < OUT + 350) noise(c, 1 - (t - OUT) / 350f);
            StringBuilder b = new StringBuilder(turning() ? unravel() : "_CLEAR_");
            if (!turning()) for (int i = 1; i < clearLock.length - 1; i++) if (t < clearLock[i] || t > 1900 + (clearLock[i] - OUT - 350) * .4f) b.setCharAt(i, junk().charAt(0));
            font(size);
            p.setColor(BODY);
            glow();
            c.drawText(b.toString(), Math.round((getWidth() - p.measureText(turning() ? "_UNRAVEL_" : "_CLEAR_")) / 2), Math.round(getHeight() / 2f + size * .36f), p);      // 表盘正中间
            p.clearShadowLayer();
        }
        if (goesOn) { frame(c); name(c); foot(c, true); }                    // 上面的方块和任务名一直在，不闪
        guard(c);
        postInvalidateDelayed(STEP);
    }

    private void bold(Canvas c, String t, float s, float base) {
        font(s);
        glow();
        int x = Math.round((getWidth() - p.measureText(t)) / 2);
        c.drawText(t, x, base, p);
        p.clearShadowLayer();
        c.drawText(t, x + s / 12, base, p);
    }
    private String junk() { int i = rnd.nextInt(JUNK.length()); return JUNK.substring(i, i + 1); }

    // ---- 画 ----
    @Override protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        for (int k = 0; k <= pages.length; k++) {
            if (Math.abs(page - k) >= 1) continue;
            c.save();
            c.translate((k - page) * getWidth(), 0);
            if (k == 0) main(c); else pages[k - 1].draw(c);
            c.restore();
        }
    }

    private void main(Canvas c) {
        if (mode != PAIR) { stream.rim(c, getWidth()); drift(c); }           // 先画边上的微光和花瓣，字压在上面
        switch (mode) {
            case PAIR: pair(c); break;
            case IDLE:
            case RECV: flower(c); bold(c, "- Click to Receive -", 36 * unit(), Math.round(getHeight() * .755f)); foot(c, false); break;
            case TEXT: text(c); break;
            case CLEAR: clear(c); break;
        }
    }

    private int graceSeen = -1;                               // 屏上写着的加护层数
    private long graceAt;                                     // 什么时候变的
    private boolean graceDown;                                // 是减少

    /** 最下面一行：加护几层，这一步还剩几分几秒（走完变红）；上面一根线越走越短 */
    private void foot(Canvas c, boolean timed) {
        int g = st.p.getInt("fg", 0);
        long now = SystemClock.uptimeMillis();
        if (g != graceSeen) { graceDown = g < graceSeen; graceAt = graceSeen < 0 ? 0 : now; graceSeen = g; }
        String a = g > 0 ? "加护 " + g : "", t = "";
        long left = 0;
        JSONObject x = timed ? Tasks.step(st) : null;
        if (x != null) {
            left = Math.max(0, Tasks.lateAt(st) - System.currentTimeMillis());
            long q = (left + 999) / 1000;
            t = q / 60 + (q % 60 < 10 ? ":0" : ":") + q % 60;
        }
        if (graceAt > 0 && now - graceAt < 700) {             // 层数变了：从乱码里逐字定住
            StringBuilder b = new StringBuilder(a);
            for (int k = 0; k < b.length(); k++) if (b.charAt(k) != ' ' && now - graceAt < 250 + (k * 211 % 450)) b.setCharAt(k, junk().charAt(0));
            a = b.toString();
        }
        int u = unit();
        font(24 * u);
        float gap = a.isEmpty() || t.isEmpty() ? 0 : 18 * u, wa = p.measureText(a), l = (getWidth() - wa - gap - p.measureText(t)) / 2, y = Math.round(getHeight() * .955f);
        p.setColor(graceDown && now - graceAt < 1200 ? 0xFFFF6A5E : 0xFF5DBBFF);
        c.drawText(a, Math.round(l), y, p);
        p.setColor(left > 0 ? 0xFF4FA9B6 : 0xFFFF6A5E);
        c.drawText(t, Math.round(l + wa + gap), y, p);
        if (left > 0) {
            float part = Math.min(1, left / (x.optInt("m", 5) * 60000f)), w = getWidth() * .5f, y0 = Math.round(getHeight() * .892f);
            p.setAntiAlias(false);
            p.setColor(part < 1 / 6f ? 0xFFFF6A5E : 0xFF4FA9B6);
            c.drawRect((getWidth() - w) / 2, y0, (getWidth() - w) / 2 + w * part, y0 + 2 * u, p);
        }
    }

    private static final int SHOW = 2200;                     // _CLEAR_ 显示多少毫秒
    private long cutAt;                                       // 屏上是 _CLEAR_ 时，从什么时候开始按住；没按就是 0

    /** 按住超过 0.3 秒：_CLEAR_ 变成 _UNRAVEL_ */
    private boolean turning() { return cutAt != 0 && SystemClock.uptimeMillis() - cutAt > 300; }

    private final Runnable cut = this::split;
    /** 第二次按满：刚才那一步不算完成，改成拆小它 */
    private void split() {
        cutAt = 0;
        if (mode != CLEAR || step == null) return;
        spent = true;                                         // 这根手指接下来松开，不再算点了什么
        String s = step.optString("s");
        try {
            if (goesOn) Tasks.go(st, clearedId, s); else Tasks.undo(st, clearedId);
        } catch (Exception ignored) { }
        ((Todo) pages[0]).uncleared();
        mode = IDLE;
        JSONObject now = Tasks.step(st);
        if (now == null || !now.optString("s").equals(s)) { refresh(); return; }      // 刚在 iPhone 或 Mac 上改掉了
        Tasks.open(st, now);
        show(now);
        t0 = SystemClock.uptimeMillis() - BODY1;
        Link.buzz(getContext(), 0, 120);
        Link.act(getContext(), "sync", "");
        Link.act(getContext(), "split", s);
        invalidate();
    }

    /** 没按满就松手：还是完成，接着下一步 */
    private void uncut() {
        if (cutAt == 0) return;
        cutAt = 0;
        removeCallbacks(cut);
        if (mode == CLEAR) postDelayed(next, Math.max(0, clearAt + SHOW - SystemClock.uptimeMillis()));
        invalidate();
    }

    /** 手指在 _CANCEL_ 上吗：3 在，0 不在 */
    private int key(MotionEvent e) {
        if (e.getY() <= getHeight() * BOTTOM) return 0;
        return 3;
    }

    /** 拆小时，终端上一直是乱码流 */
    private boolean busy() { return mode == TEXT && step != null && Link.splitting.equals(step.optString("s")); }

    /** 屏顶写任务名：只看这一步时，也知道是哪件事 */
    private void name(Canvas c) {
        JSONObject h = Tasks.head(st);
        if (h == null) return;                                // 刚在 iPhone 或 Mac 上删掉或做完，画面还没换
        String t = looking.isEmpty() ? h.optString("title") : name;
        float y = getHeight() * .172f, room = chord(y - 30 * unit(), y);
        font(36 * unit());
        if (p.measureText(t) > room) font(24 * unit());
        while (t.length() > 2 && p.measureText(t) > room) t = t.substring(0, t.length() - 2) + "…";
        p.clearShadowLayer();
        p.setColor(0xFF4FA9B6);
        c.drawText(t, Math.round((getWidth() - p.measureText(t)) / 2), Math.round(y), p);
    }

    private void pair(Canvas c) {
        if (qr == null) qr = QrCode.encodeText(st.pairUrl(), QrCode.Ecc.LOW);
        float w = getWidth();
        int n = qr.size;
        float cell = (float) Math.floor(w * .62f / n), o = (w - cell * n) / 2, q = cell * 2;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF1FBFA);
        c.drawRect(o - q, o - q, w - o + q, w - o + q, p);
        p.setColor(Color.BLACK);
        p.setAntiAlias(false);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
            if (qr.getModule(x, y)) c.drawRect(o + x * cell, o + y * cell, o + (x + 1) * cell, o + (y + 1) * cell, p);
        p.setAntiAlias(true);
        link(c);
    }

    // 花瓣的三种形状，和网页一样：起点，后面每 6 个数是一段曲线
    private static final float[][] SHAPE = {
        {-30, 14, -38, -8, -24, -27, -2, -28, 16, -29, 30, -16, 42, -3, 30, 10, 20, 20, 2, 23, -12, 25, -26, 24, -30, 14},
        {-28, -20, -14, -32, 12, -28, 24, -14, 34, -2, 30, 20, 16, 30, 4, 34, -14, 24, -24, 10, -32, 0, -36, -12, -28, -20},
        {-6, -34, 10, -24, 20, -4, 12, 14, 6, 28, -6, 34, -16, 36, -10, 24, -8, 14, -2, 2, 2, -10, 0, -22, -6, -34}};
    private static final int[][] TINT = {{0xFF6FB6FF, 0xFFD3ECFF, 0xFFFFFFFF}, {0xFFFFFFFF, 0xFFEAF6FF, 0xFF8CCBFF}, {0xFFFFFFFF, 0xFFF3FAFF, 0xFFA9DAFF}, {0xFF8FDDFF, 0xFF38B2FF, 0xFF2A8BFF}};
    private final Bitmap[] leaf = new Bitmap[4];              // 画好的花瓣，带泛光，只画一次
    private final Paint air = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    private Bitmap leaf(int k) {
        if (leaf[k] != null) return leaf[k];
        Bitmap b = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.translate(100, 100);
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        g.setShader(new RadialGradient(0, 0, 100, new int[]{0xB0BFE4FF, 0x705DB0FF, 0x262F8BFF, 0x002F8BFF}, new float[]{0, .22f, .55f, 1}, Shader.TileMode.CLAMP));
        c.drawCircle(0, 0, 100, g);
        float[] s = SHAPE[k == 3 ? 1 : k];
        Path q = new Path();
        q.moveTo(s[0], s[1]);
        for (int i = 2; i < s.length; i += 6) q.cubicTo(s[i], s[i + 1], s[i + 2], s[i + 3], s[i + 4], s[i + 5]);
        g.setShader(new LinearGradient(-29, -24, 29, 22, TINT[k], null, Shader.TileMode.CLAMP));
        c.drawPath(q, g);
        return leaf[k] = b;
    }

    /** 加护有几层，表盘边上就飘着多少花瓣：0 层没有，每多一层多 2 片。从屏边外浮进来，只贴着边走，不碰中间的字 */
    private void drift(Canvas c) {
        int g = st.p.getInt("fg", 0);
        if (g <= 0) return;
        float w = getWidth(), t = SystemClock.uptimeMillis() % 86400000 / 1000f;
        for (int k = 0; k < g * 2 + 1; k++) {
            float u = t / (5 + k % 5 * .7f) + k * .618f, q = u % 1;
            Random r = new Random(((int) u) * 7919L + k * 104729L);
            r.nextFloat();
            double way = Math.toRadians(-58 + r.nextFloat() * 296 + (r.nextFloat() - .5f) * 26 * q);          // 避开正上方的步数
            int kind = r.nextFloat() < .3f ? 3 : r.nextInt(3);
            float z = w / 466 * (kind == 3 ? 7 + r.nextFloat() * 6 : 11 + r.nextFloat() * r.nextFloat() * 15) / 36, far = w * (.505f - .045f * (float) Math.sqrt(q)), turn = r.nextFloat() * 360, spin = (r.nextFloat() - .5f) * 340, f = 1 + r.nextFloat() * 1.6f;
            c.save();
            c.translate(w / 2 + (float) Math.cos(way) * far, w / 2 + (float) Math.sin(way) * far);
            c.rotate(turn + spin * q);
            c.scale(z, z * (.4f + .6f * (float) Math.abs(Math.cos(q * 5 * f + k))));
            air.setAlpha((int) (235 * Math.min(1, q * 9) * Math.min(1, (1 - q) * 7)));
            c.drawBitmap(leaf(kind), -100, -100, air);
            c.restore();
        }
        if (mode != TEXT || SystemClock.uptimeMillis() - t0 >= BODY1) postInvalidateDelayed(45);              // 正文正在定住时由正文自己刷新，不打乱它的节奏
    }

    private void flower(Canvas c) {
        int w = getWidth(), q = 8 * unit(), h = FLOWER.length, n = FLOWER[0].length();
        if (petals == null) {
            petals = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888);
            Canvas b = new Canvas(petals);
            Path s = new Path();
            int x0 = (w - n * q) / 2, y0 = Math.round(w * .42f) - h * q / 2;
            for (int y = 0; y < h; y++) for (int x = 0; x < n; x++) if (FLOWER[y].charAt(x) == '#')
                s.addRect(x0 + x * q, y0 + y * q, x0 + (x + 1) * q, y0 + (y + 1) * q, Path.Direction.CW);
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setColor(GLOW);
            g.setMaskFilter(new BlurMaskFilter(w * .05f, BlurMaskFilter.Blur.NORMAL));
            b.drawPath(s, g);
            g.setMaskFilter(new BlurMaskFilter(w * .012f, BlurMaskFilter.Blur.NORMAL));
            b.drawPath(s, g);
            g.setMaskFilter(null);
            g.setAntiAlias(false);
            g.setColor(INK);
            b.drawPath(s, g);
        }
        double wave = (1 + Math.cos(SystemClock.uptimeMillis() % 4800 / 4800.0 * 2 * Math.PI)) / 2;       // 4.8 秒一明一暗
        air.setAlpha((int) (255 * (.78 + .22 * wave)));
        c.drawBitmap(petals, 0, 0, air);
        postInvalidateDelayed(200);
    }

    /** 整件事做完：字的下面落下一朵小花，像盖章。t 是开始落了多少毫秒 */
    private void seal(Canvas c, long t) {
        if (t < 0) return;
        if (petals == null) { c.save(); c.clipRect(0, 0, 0, 0); flower(c); c.restore(); }
        float w = getWidth(), q = Math.min(1, t / 340f), z = .38f * (q < .55f ? 2.4f - 1.48f * q / .55f : .92f + .08f * (q - .55f) / .45f);
        air.setAlpha((int) (255 * Math.min(1, q / .55f)));
        c.save();
        c.translate(w / 2, w * .79f);
        c.scale(z, z);
        c.drawBitmap(petals, -w / 2, -w * .42f, air);
        c.restore();
    }

    /** 步骤画面的上下两头：上面一排方块，做完的实心、正在做的最亮、没做的空心；正在拆时，下面是 _CANCEL_ 按钮 */
    private void frame(Canvas c) {
        JSONObject t = Tasks.head(st);
        if (t == null) return;
        int[] g = Tasks.marks(t);
        int n = g.length, q = 12 * unit(), gap = 6 * unit();
        float w = getWidth();
        float x = Math.round((w - n * q - (n - 1) * gap) / 2), y = Math.round(w * .068f);
        p.clearShadowLayer();
        p.setAntiAlias(false);
        if (n > 12) {                                         // 步数多，方块数不清，改写成 3/20
            font(24 * unit());
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(BODY);
            c.drawText(Tasks.at(g) + "/" + n, w / 2, y + q * 1.5f, p);
        } else for (int k = 0; k < n; k++, x += q + gap) {
            p.setColor(g[k] == 2 ? INK : DIM);
            p.setStyle(g[k] > 0 ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setStrokeWidth(2 * unit());
            if (g[k] == 2) p.setShadowLayer(w * .022f, 0, 0, GLOW); else p.clearShadowLayer();
            c.drawRect(x, y, x + q, y + q, p);
        }
        if (busy()) button(c, "_CANCEL_", w / 2, INK);
    }

    /** _UNRAVEL_ 从乱码里逐字定住 */
    private String unravel() {
        StringBuilder b = new StringBuilder("_UNRAVEL_");
        long t = SystemClock.uptimeMillis() - cutAt - 300;
        for (int k = 1; k < b.length() - 1; k++) if (t < 60 + (k * 211 % 340)) b.setCharAt(k, junk().charAt(0));
        return b.toString();
    }

    /** 按住屏幕：边上一圈光填满。第一次按满完成这一步；屏上是 _CLEAR_ 时再按满，拆小这一步 */
    private void guard(Canvas c) {
        long at = cutAt != 0 ? cutAt : heldAt;
        if (at == 0) return;
        float w = getWidth();
        float in = w * .018f;
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w * .016f);
        p.setColor(INK);
        glow();
        c.drawArc(in, in, w - in, w - in, -90, 360 * Math.min(1, (SystemClock.uptimeMillis() - at) / (float) HOLD), false, p);
        p.clearShadowLayer();
        postInvalidateOnAnimation();
    }

    private void button(Canvas c, String s, float x, int color) {
        font(36 * unit());
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(color);
        glow();
        c.drawText(s, Math.round(x), Math.round(getHeight() * .855f), p);
        p.clearShadowLayer();
    }

    /** 屏幕底部的小点：亮 = 连着中转服务，空心 = 没连上 */
    private void link(Canvas c) {
        float w = getWidth();
        p.clearShadowLayer();
        p.setAntiAlias(true);
        p.setColor(Link.online ? INK : 0xFF6B7476);
        p.setStyle(Link.online ? Paint.Style.FILL : Paint.Style.STROKE);
        p.setStrokeWidth(w * .005f);
        c.drawCircle(w / 2, w * .945f, w * .011f, p);
    }

    /** keep：还留着的乱码比例 */
    private void noise(Canvas c, float keep) {
        float w = getWidth(), s = 36 * unit(), cw = s * .62f, m = w / 2, r = m - w * .02f;
        font(s);
        p.setTextAlign(Paint.Align.CENTER);
        for (float y = s * .5f; y < w; y += s) for (float x = m % cw; x < w; x += cw) {
            float d = (float) Math.hypot(x - m, y - m);
            if (d > r || rnd.nextFloat() > keep) continue;
            p.setColor(rnd.nextInt(6) == 0 ? INK : DIM);
            c.drawText(junk(), Math.round(x), Math.round(y + s * .36f), p);
        }
    }

    private void text(Canvas c) {
        if (t0 == 0) { t0 = SystemClock.uptimeMillis(); if (st.set("snd") > 0) beep.decode(BODY0, BODY1); Link.buzz(getContext(), DECODE); }
        long t = SystemClock.uptimeMillis() - t0;
        float w = getWidth(), lh = size * LINE;
        boolean done = t >= BODY1;
        if (busy()) {
            stream.busy(c, w, unit());
            frame(c);
            name(c);
            foot(c, true);
            postInvalidateDelayed(STEP);
            return;
        }
        c.save();
        if (mode == TEXT) c.translate(Stream.jitter(t, unit()), 0);
        if (t >= FULL) stream.fall(c, w, unit());
        if (t < BODY0) noise(c, t < FULL ? 1 : 1 - (float) (t - FULL) / (BODY0 - FULL));
        c.restore();
        if (mode == TEXT) stream.sweep(c, w, t);
        if (t < FULL) { postInvalidateDelayed(STEP); return; }

        float top = maxScroll > 0 ? upper() + size * .25f - scroll : (upper() + lower() - lines.size() * lh) / 2, wide = 0;
        font(size);
        for (String l : lines) wide = Math.max(wide, p.measureText(l));
        float left = Math.round((w - wide) / 2);
        c.save();
        if (maxScroll > 0) c.clipRect(0, upper(), w, lower());
        int i = 0;
        for (String l : lines) {
            font(size);
            float x = left, base = Math.round(top + lh * .5f + size * .36f);
            for (int k = 0; k < l.length(); k++, i++) {
                font(size);
                String ch = l.substring(k, k + 1);
                float cw = p.measureText(ch);
                boolean pair = Character.isSurrogate(ch.charAt(0));
                boolean fixed = done || pair || (t >= lock[i] && !(relapse[i] > 0 && t >= relapse[i] && t < relapse[i] + 500));
                p.setColor(BODY);
                boolean caret = i == lock.length - 1;
                if (mode == CLEAR) { fixed = SystemClock.uptimeMillis() - clearAt < lock[i] && !caret; if (caret) break; }
                if (caret) {
                    if (!done || (t - BODY1) / 530 % 2 == 0) { glow(); c.drawText(ch, x, base, p); }
                } else if (fixed) {
                    glow();
                    if (pair) {
                        if (Character.isHighSurrogate(ch.charAt(0)) && k + 1 < l.length()) c.drawText(l, k, k + 2, x, base, p);
                        if (Character.isHighSurrogate(ch.charAt(0)) && k + 1 < l.length()) cw = p.measureText(l, k, k + 2); else cw = 0;
                    } else c.drawText(ch, x, base, p);
                } else if (!ch.trim().isEmpty()) {
                    p.setColor(DIM);
                    p.setTextAlign(Paint.Align.CENTER);
                    c.drawText(junk(), Math.round(x + cw / 2), base, p);
                }
                x += cw;
            }
            top += lh;
        }
        c.restore();
        if (mode == CLEAR) return;
        if (step != null) { if (looking.isEmpty()) frame(c); name(c); foot(c, looking.isEmpty()); }     // 看做过的一步时，不画正在做的那一步的进度和倒计时
        if (bye()) { if (t >= BODY1 + BYE) { post(() -> { if (bye()) leave(); }); return; } }
        if (bye()) seal(c, t - BODY0);
        else if (done) guard(c);

        postInvalidateDelayed(done ? 75 : STEP);
    }
}
