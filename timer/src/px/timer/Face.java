package px.timer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.view.animation.DecelerateInterpolator;

/**
 * 整块圆屏，左右六页：倒计时、正计时、番茄钟、任务、设置、记录。样子和指令终端一样：开始时满屏乱码，数字逐个定住；到点是 _CLEAR_，落一朵花。
 * 走着时底下有一根短线，和指令终端一样越走越短，剩不到六分之一变红；背后是很淡的数据流。
 * 上面一行字，中间的时间，下面一朵花。
 * 点一下：开始；合上双目时接着走。走着时点了没反应，不怕蹭到。
 * 按住，边上的圆圈跑满一圈（1 秒）：走着就合上双目，合上双目就接着走。终止故意做得难一点，免得随手放弃：合上双目时往上滑，花的位置才出来 ×，4 秒后自己收起；按住 × 3 秒，圆圈跑满才终止，中途松手不算。番茄钟休息时终止，只结束这次休息。
 * 任务那一页是总览：左边名字，右边花了多久。点一下选中它，三种计时上面都写着它的名字；按满一圈打开它的设置；加号是新存一个。没开始时上下滑或转表冠选长短。左右滑，或点上面那行字的左边、右边，换一种。
 */
final class Face extends View {
    private static final int INK = 0xFFD6FFFF, CYAN = 0xFF7DF0F5, NAME = 0xFF4FA9B6, GLOW = 0xFF12B4DC, DIM = 0xFF3A7683, TRACK = 0xFF12303A, RED = 0xFFFF6A5E, REST = 0xFF5DBBFF, GOLD = 0xFFD2AB5E;
    private static final int ROW = 72;                        // 滚轮一格多高
    private static final String[] WORDS = {"倒计时", "正计时", "番茄钟", "任务", "记录"};
    private static final int FIX = 3, SET = 4, LOG = 5, LAST = LOG;      // 任务、设置、最后的记录那一页
    private static final int HOLD = 1000;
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

    private final Clock k;
    private final Paint p = new Paint();
    private final Typeface pixel;
    private final Stream stream;
    private float page, from;                                 // 现在在第几页，滑到一半是小数；手指按下时在第几页
    private ValueAnimator glide;
    private int axis;                                         // 手指往哪边动：0 还没定，1 左右翻页，2 上下选数，3 已经用掉了
    private float x0, y0, yLast, turn;
    private final int[] col = new int[LAST + 1];                     // 表冠转哪一列：最后碰过的那一列。0 是分，番茄钟是专注；1 是秒，番茄钟是休息；2 是时
    private float slip;                                       // 选数时，离正中间差几格
    private long heldAt;
    private VelocityTracker speed;
    private final long[] t0 = {-9999, -9999, -9999, -9999, -9999, -9999};          // 每一页什么时候开始从乱码里定住
    private final int[] seen = {-1, -1, -1, -1, -1, -1};                  // 画面上是哪种状态，变了就从乱码里重新定住
    private final Runnable full = this::full;

    Face(Context c) {
        super(c);
        k = new Clock(c);
        pixel = Typeface.createFromAsset(c.getAssets(), "pixel.otf");
        stream = new Stream(pixel);
        page = c.getSharedPreferences("t", 0).getInt("page", 0);
    }

    private int u() { return Math.max(1, Math.round(getWidth() / 466f)); }
    private int here() { return Math.round(page); }
    /** 能选长短吗：没开始的倒计时和番茄钟 */
    private boolean pickable(int n) { return n < FIX && n != 1 && k.state(n) == Clock.IDLE; }

    /** 有刚到点的：翻到那一页。番茄钟专注完了，可是倒计时正一直震着：不翻 */
    void refresh() {
        int n = k.ended();
        if (n >= 0) {
            k.ended(-1);
            if (!(n == 2 && k.rest() && Ring.ringing)) { if (glide != null) glide.cancel(); cancel(); axis = 3; from1 = -1; go(n, false); }      // 到点时手指正按着：松手不算点了
        }
        invalidate();
    }
    /** 画面重新打开：翻到在走的那一页，没有在走的就翻到合着双目的那一页。任务的设置开着时不翻 */
    void wake() { int n = edit != null ? here() : k.where(here()); if (n != here()) go(n, false); }

    private void go(int n, boolean slide) {
        getContext().getSharedPreferences("t", 0).edit().putInt("page", n).putInt("near", n < FIX ? n : getContext().getSharedPreferences("t", 0).getInt("near", 0)).apply();      // near：最近看过的是哪种计时
        if (n != LOG) { kind = 0; deep = 0; }
        if (glide != null) glide.cancel();
        if (!slide) { page = n; invalidate(); return; }
        glide = ValueAnimator.ofFloat(page, n).setDuration(Math.round(60 + 200 * Math.min(1, Math.abs(n - page))));
        glide.setInterpolator(new DecelerateInterpolator());
        glide.addUpdateListener(a -> { page = (float) a.getAnimatedValue(); invalidate(); });
        glide.start();
    }

    void cancel() { if (ending) shown = SystemClock.uptimeMillis(); ending = false; heldAt = 0; removeCallbacks(full); }

    /** 滚轮转 d 格，画面从原来的地方滑过去；到头就停。返回转了几格 */
    private int roll(int n, int d) {
        int k0 = 0;
        while (k0 != d && k.move(n, col[n], d > 0 ? 1 : -1)) k0 += d > 0 ? 1 : -1;
        if (k0 != 0) { slip -= k0; tick(); }
        invalidate();
        return k0;
    }

    /** 按满一圈。走着：合上双目；合上双目：接着走；到点了：和点一下一样；任务那一页：打开按着的那个的设置 */
    private void full() {
        int n = here(), s = k.state(n);
        boolean stop = ending;
        cancel();
        shown = -9999;
        axis = 3;                                             // 松手时不再算点了一下
        if (stop) { end(n); return; }
        if (n == FIX) { org.json.JSONObject o = k.tasks().optJSONObject(real(row(y0))); if (o != null) edit = o.optString("id"); }
        else k.tap(n, Clock.now.getAsLong());
        feel(HapticFeedbackConstants.LONG_PRESS);
        Ring.act(getContext(), "hush");
        invalidate();
    }
    private long shown = -9999;                               // 什么时候往上滑出了 ×
    private boolean ending;                                   // 正按着 ×
    private boolean low(float x, float y) { return y > 268 * u() && Math.abs(x - getWidth() / 2f) < 130 * u(); }      // × 那一块：时间下面整片都算
    private int need() { return ending ? 3000 : HOLD; }       // 要按多久圆圈才跑满
    /** × 现在露着吗：往上滑出来以后 4 秒，按着它时不收 */
    private boolean open(int n) { return cross(n) && (ending || SystemClock.uptimeMillis() - shown < 4000); }
    /** 能终止吗：合上双目时，还有番茄钟等着开始下一个时 */
    private boolean cross(int n) { return n < FIX && (k.state(n) == Clock.PAUSE || n == 2 && k.state(n) == Clock.OVER); }
    /** 按住 × 满 3 秒：终止。番茄钟在休息，就只结束这次休息 */
    private void end(int n) {
        if (n == 2 && k.state(n) == Clock.PAUSE && k.rest()) k.skip(); else k.clear(n);
        feel(HapticFeedbackConstants.LONG_PRESS);
        Ring.act(getContext(), "hush");
        invalidate();
    }

    /** 按住 × 超过 0.3 秒：字从乱码里逐个变成“终止” */
    private boolean turning() { return heldAt != 0 && SystemClock.uptimeMillis() - heldAt > 300; }
    private String turn(String t) {
        long at = SystemClock.uptimeMillis() - heldAt - 300;
        StringBuilder b = new StringBuilder(t);
        for (int j = 0; j < b.length(); j++) if (at < 100 + j * 160) b.setCharAt(j, Stream.at((int) (at / 45) * 17 + j * 31).charAt(0));
        return b.toString();
    }

    // ---- 任务那一页 ----
    private String edit;                                      // 正开着哪个任务的设置，存着它的编号；没开就是 null
    private float sink, fling;                                // 往下滚了多少；松手后每一帧还滚多少
    private static final int LINE = 76, TOP = 172;            // 一行多高，第一行的正中间在多高

    private org.json.JSONObject gone;                         // 刚删除的那个，撤回时放回第 goneAt 个；没有就是 null
    private int goneAt;
    private long goneT;
    /** 画面上的每一行：存好的几个，刚删除的那个的位置上是撤回 */
    private org.json.JSONArray rows() {
        org.json.JSONArray l = k.tasks();
        if (gone == null || from1 >= 0) return l;            // 拖着的时候先不显示撤回
        org.json.JSONArray n = new org.json.JSONArray();
        for (int i = 0; i <= l.length(); i++) { if (i == goneAt) n.put(org.json.JSONObject.NULL); if (i < l.length()) n.put(l.opt(i)); }
        return n;
    }
    /** 画面上第 j 行是存好的第几个 */
    private int real(int j) { return gone != null && from1 < 0 && j > goneAt ? j - 1 : j; }
    private boolean undo(int j) { return gone != null && from1 < 0 && j == goneAt; }
    private int from1 = -1, to1;                              // 正在拖第几个任务、松手会排到第几个；-1 就是没在拖
    private float dragY, hold1;                               // 拖着的那一行的正中间在多高；手指离它多远
    /** 高 y 的那一行，字从哪里写起：靠圆屏上下两头要往里缩 */
    private float left(float y) { int u = u(); float m = getWidth() / 2f, off = Math.abs(y - m) + 14 * u; return m - Math.min(150 * u, (float) Math.sqrt(Math.max(0, (m - 34 * u) * (m - 34 * u) - off * off))); }
    /** 高 y 的地方按到了哪个任务左边的横条；没按到就是 -1 */
    private int grip(float x, float y) { int j = row(y); return j >= 0 && j < rows().length() && !undo(j) && k.tasks().length() > 1 && x < left(y) ? real(j) : -1; }

    /** 高 y 的地方是第几行，最后多出来的一行是加号；第一行“无”是 -1 */
    private int row(float y) { return (int) Math.floor((y + sink - (TOP + LINE / 2) * u()) / (LINE * u())); }
    private void scroll(float d) {
        if (here() == SET) return;                           // 设置只有四行，不用滚
        if (here() == LOG) { deep = Math.max(0, Math.min(Math.max(0, tall - 330 * u()), deep + d)); invalidate(); return; }
        sink = Math.max(0, Math.min(Math.max(0, (TOP + (rows().length() + 1) * LINE - 400) * u()), sink + d));
        invalidate();
    }
    /** 按下返回键：关上任务的设置 */
    boolean back() { if (edit == null) return false; edit = null; did = SystemClock.uptimeMillis(); invalidate(); return true; }

    /** 总览：左边名字，右边实际花了多久；选中的亮着。第一行是“无”，不带任务 */
    private void list(Canvas c) {
        int w = getWidth(), u = u();
        float m = w / 2f;
        if (gone != null && speed == null && SystemClock.uptimeMillis() - goneT > 20000) gone = null;      // 手指按着时不撤走，免得点到别的
        if (here() == FIX) scroll(0);
        org.json.JSONArray l = rows();
        float y = HEAD * u - sink;
        mid(c, WORDS[FIX], m, y, 36, NAME, false);
        arrow(c, m - 92 * u, y, -1, runs(FIX, -1));
        arrow(c, m + 92 * u, y, 1, false);
        y = TOP * u - sink;
        String cur = k.name().isEmpty() ? "" : k.cur();
        if (y > 60 * u) mid(c, "无", m - 132 * u, y, 36, cur.isEmpty() ? CYAN : NAME, cur.isEmpty());
        y += LINE * u;
        if (from1 >= 0) { if (dragY < 130 * u) scroll(-6 * u); if (dragY > w - 100 * u) scroll(6 * u); }      // 拖到上下两头，列表跟着滚
        for (int j = 0; j < l.length(); j++, y += LINE * u) {
            if (y < -40 * u || y > w + 40 * u) continue;
            if (undo(j)) { p.setTypeface(pixel); p.setTextSize(36 * u); mid(c, "撤回", m - 150 * u + p.measureText("撤回") / 2, y, 36, GOLD, false); continue; }
            if (j == from1) continue;
            float at = y;                                     // 给拖着的那一行让出位置
            if (from1 >= 0 && j > from1 && j <= to1) at -= LINE * u;
            if (from1 >= 0 && j < from1 && j >= to1) at += LINE * u;
            item(c, l.optJSONObject(j), at, cur, k.tasks().length() > 1, false);
        }
        if (from1 >= 0) {                                     // 垫一块底色，不和下面的字叠在一起
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF0D131B);
            c.drawRect(m - 195 * u, dragY - 34 * u, m + 170 * u, dragY + 34 * u, p);
            item(c, l.optJSONObject(from1), dragY, cur, true, true);
        }
        p.setStyle(Paint.Style.FILL);                         // 加号
        p.setColor(CYAN);
        c.drawRect(m - 15 * u, y - 3 * u, m + 15 * u, y + 3 * u, p);
        c.drawRect(m - 3 * u, y - 15 * u, m + 3 * u, y + 15 * u, p);
        if (l.length() < 1) flower(c, m - 40.5f * u, 330 * u, 3 * u, 1);
    }
    /** 列表里的一行。many 是任务不止一个，左边有拖动排序的横条；held 是正拖着它 */
    private void item(Canvas c, org.json.JSONObject o, float y, String cur, boolean many, boolean held) {
        int u = u();
        float a = held ? getWidth() / 2f - 150 * u : left(y), z = getWidth() - a;
        if (z - a < 120 * u) return;                          // 滚到圆屏上下两头，放不下了
        boolean on = o.optString("id").equals(cur);
        long ms = k.spent(o, Clock.now.getAsLong());
        String t = ms < 1000 ? "" : Log.span(ms);         // 还没花过时间就空着
        int side = size(t, 110);
        p.setTextSize(side * u);
        float far = p.measureText(t);
        mid(c, t, z - far / 2, y, side, on ? CYAN : NAME, on);
        if (many) {                                   // 横条：两列三排小点，和指令终端的一样
            p.setStyle(Paint.Style.FILL);
            p.setColor(held ? INK : 0xFF4C5B70);
            for (int i = -1; i <= 1; i += 2) for (int j = -1; j <= 1; j++) c.drawRect(a - 25 * u + i * 5 * u - 1.5f * u, y + j * 10 * u - 2 * u, a - 25 * u + i * 5 * u + 1.5f * u, y + j * 10 * u + 2 * u, p);
        }
        String name = o.optString("t");                       // 左边是名字：36 号放不下用 24 号，还放不下就分两行
        int ink = on ? CYAN : INK, room = Math.round((z - a - far) / u) - 20, big = size(name, room);
        p.setTextSize(big * u);
        int cut = big == 36 ? name.length() : p.breakText(name, true, room * u, null);
        for (int g = 0; g < 2; g++) {
            String part = g == 0 ? name.substring(0, cut) : name.substring(cut);
            if (part.isEmpty()) break;
            if (g == 1) part = fit(part, room * u * 1.5f);     // 截短按 36 号量，换成 24 号能多放一半
            p.setTypeface(pixel);
            p.setTextSize(big * u);
            mid(c, part, a + p.measureText(part) / 2, cut < name.length() ? y + (g == 0 ? -14 : 14) * u : y, big, ink, on || held);
        }
    }
    // ---- 记录那一页 ----
    private float deep, tall;                                 // 往下滚了多少；一共多高
    private int kind;                                         // 看的是哪一段：0 日、1 周、2 月、3 年
    private java.util.List<Object[]> days = new java.util.ArrayList<>();      // 这一段的记录，见 Log.range
    private volatile String had = "";                         // 算好的是哪一段、哪一次的；变了才重新读文件
    private static final int TABS = 238;                      // 日、周、月、年那几个字在多高

    /** 和指令终端的每日记录一样：一朵花，日期，日、周、月、年换着看。日、周、月先是时间线，再一次一次列出来，新的在上面，没走完的名字是暗的；年一行是一个月。最后是一共多久 */
    private void log(Canvas c) {
        int w = getWidth(), u = u(), k0 = kind;
        float m = w / 2f;
        String day = Log.day(Clock.now.getAsLong()), want = kind + "/" + day + "/" + Log.stamp;
        if (!want.equals(had)) {
            if (!had.startsWith(kind + "/" + day)) days = new java.util.ArrayList<>();
            had = want;
            Log g = new Log(getContext());
            if (kind == 0) days = g.range(0, day);
            else new Thread(() -> { java.util.List<Object[]> l = g.range(k0, day); post(() -> { if (want.equals(had)) { days = l; invalidate(); } }); }).start();      // 一年要读很多文件，放在后台
        }
        boolean none = days.isEmpty();
        flower(c, m - 40.5f * u, 66 * u - deep, 3 * u, none ? .35f : 1);
        mid(c, Log.title(kind, day), m, 186 * u - deep, 36, none ? NAME : INK, !none);
        for (int j = 0; j < 4; j++) mid(c, "日周月年".substring(j, j + 1), m + (j - 1.5f) * 66 * u, TABS * u - deep, 36, j == kind ? INK : DIM, j == kind);
        float y = 290 * u - deep;
        if (none) { tall = 0; return; }
        if (kind < 3) y = lines(c, y);
        long all = 0;
        for (Object[] o : days) {
            if (kind == 3) {
                all += (long) o[1];
                if (y > -40 * u && y < w + 40 * u) mid(c, Integer.parseInt(((String) o[0]).substring(4)) + "月  " + Log.span((long) o[1]), m, y, 36, INK, false);
                y += 62 * u;
                continue;
            }
            org.json.JSONArray l = (org.json.JSONArray) o[1];
            all += Log.sum(l);
            if (kind > 0) { mid(c, Log.title(0, (String) o[0]), m, y, 36, INK, true); y += 62 * u; }
            for (int j = l.length() - 1; j >= 0; j--, y += 108 * u) {
                org.json.JSONObject r = l.optJSONObject(j);
                if (y < -80 * u || y > w + 40 * u) continue;
                mid(c, fit(r.optString("t"), 300 * u), m, y, 36, r.has("x") ? DIM : INK, false);
                mid(c, new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(new java.util.Date(r.optLong("at"))) + "  " + Log.span(r.optLong("ms")), m, y + 42 * u, 36, NAME, false);
            }
        }
        mid(c, "共 " + Log.span(all), m, y, 36, NAME, false);
        tall = y + deep;
    }

    /** 时间线，和指令终端的一样：一天一条，同一个钟点上下对齐；亮的是走着的，暗的是没走完就终止的，断开的地方是合上双目或没在计时。只有一天时钟点写在下面，好几天时写在最上面，左边是几日。返回画到多高 */
    private float lines(Canvas c, float y) {
        int u = u(), w = getWidth();
        float lo = 24, hi = 0, x0 = (kind == 0 ? 83 : 122) * u, x1 = (kind == 0 ? 383 : 392) * u;
        java.util.List<java.util.List<float[]>> all = new java.util.ArrayList<>();
        for (Object[] o : days) {
            java.util.List<float[]> g = new java.util.ArrayList<>();
            org.json.JSONArray l = (org.json.JSONArray) o[1];
            for (int j = 0; j < l.length(); j++) {
                org.json.JSONArray r = l.optJSONObject(j).optJSONArray("g");
                for (int i = 0; r != null && i < r.length(); i++) g.add(new float[]{Log.hour(r.optJSONArray(i).optLong(0), (String) o[0]), Log.hour(r.optJSONArray(i).optLong(1), (String) o[0]), l.optJSONObject(j).has("x") ? 0 : 1});
            }
            for (float[] x : g) { lo = Math.min(lo, x[0]); hi = Math.max(hi, x[1]); }
            all.add(g);
        }
        if (hi <= lo) return y;
        lo = (float) Math.floor(lo);
        hi = Math.min(24, (float) Math.ceil(hi));
        if (hi - lo < 2) { hi = Math.min(24, lo + 2); lo = hi - 2; }
        int gap = 6;
        for (int h : new int[]{6, 4, 3, 2, 1}) if ((hi - lo) / h <= 5) gap = h;
        float q = (x1 - x0) / (hi - lo), num = kind == 0 ? y + 40 * u : y;
        y += kind == 0 ? -12 * u : 18 * u;
        float end = y + all.size() * 34 * u;
        p.setStyle(Paint.Style.FILL);
        for (int h = (int) Math.ceil(lo / gap) * gap; h <= hi; h += gap) {
            p.setColor(TRACK);
            c.drawRect(x0 + (h - lo) * q, y, x0 + (h - lo) * q + u, end, p);
            mid(c, "" + h, x0 + (h - lo) * q, num, 24, NAME, false);
        }
        for (int j = 0; j < all.size(); j++, y += 34 * u) {
            if (y < -34 * u || y > w) continue;
            if (kind > 0) { String t = Integer.parseInt(((String) days.get(j)[0]).substring(6)) + "日"; p.setTypeface(pixel); p.setTextSize(24 * u); mid(c, t, x0 - 14 * u - p.measureText(t) / 2, y + 17 * u, 24, NAME, false); }
            p.setStyle(Paint.Style.FILL);
            p.setColor(TRACK);
            c.drawRect(x0, y + 17 * u, x1, y + 18 * u, p);
            for (float[] x : all.get(j)) {
                p.setColor(x[2] > 0 ? CYAN : DIM);
                c.drawRect(x0 + (x[0] - lo) * q, y + 12 * u, Math.max(x0 + (x[1] - lo) * q, x0 + (x[0] - lo) * q + 2 * u), y + 22 * u, p);
            }
        }
        return end + (kind == 0 ? 66 : 50) * u;
    }

    // ---- 设置那一页：和指令终端的设置页一样，一行写一样，名字暗，值亮，点一下换成下一个值 ----
    private static final String[][] SETS = {{"vib", "震动", "关", "轻", "重"}, {"snd", "声音", "关", "开"}, {"lit", "常亮", "关", "开"}, {"long", "长休息", "15分", "20分", "25分", "30分"}};
    private static final int[][] VALUES = {{0, 1, 2}, {0, 1}, {0, 1}, {15, 20, 25, 30}};
    private float high() { return getWidth() * .15f; }
    private float first() { return (getWidth() - SETS.length * high()) / 2; }
    private int now(int j) { int i = 0; while (i < VALUES[j].length - 1 && VALUES[j][i] != k.set(SETS[j][0])) i++; return i; }
    private void change(int j) {
        k.set(SETS[j][0], VALUES[j][(now(j) + 1) % VALUES[j].length]);
        if (j == 0) Ring.buzz(getContext(), false);           // 改了震动、声音就当场试一下
        if (j == 1) Ring.beep(getContext(), false);
        if (j == 2) ((Main) getContext()).lit();
        invalidate();
    }
    private void sets(Canvas c) {
        float m = getWidth() / 2f, gap = 28 * u(), wa = 0, wb = 0;      // 左边一列、右边一列各有多宽；整块居中，每一列靠左对齐
        p.setTypeface(pixel);
        p.setTextSize(36 * u());
        for (int j = 0; j < SETS.length; j++) { wa = Math.max(wa, p.measureText(SETS[j][1])); wb = Math.max(wb, p.measureText(SETS[j][2 + now(j)])); }
        float x = m - (wa + gap + wb) / 2;
        for (int j = 0; j < SETS.length; j++) {
            String a = SETS[j][1], b = SETS[j][2 + now(j)];
            float y = first() + (j + .5f) * high();
            boolean on = speed != null && axis == 0 && here() == SET && y0 >= first() + j * high() && y0 < first() + (j + 1) * high();      // 手指按着的那一行
            p.setTextSize(36 * u());
            mid(c, a, x + p.measureText(a) / 2, y, 36, NAME, on);
            mid(c, b, x + wa + gap + p.measureText(b) / 2, y, 36, INK, on);
        }
    }

    /** 36 号放得下就用 36 号，放不下用 24 号 */
    private int size(String t, int room) { p.setTypeface(pixel); p.setTextSize(36 * u()); return p.measureText(t) <= room * u() ? 36 : 24; }
    /** 放不下就截短 */
    private String fit(String t, float room) {
        p.setTypeface(pixel);
        p.setTextSize(36 * u());
        if (p.measureText(t) <= room) return t;
        int n = t.length();
        while (n > 1 && p.measureText(t.substring(0, n) + "…") > room) n--;
        return t.substring(0, n) + "…";
    }

    /** 手指上的轻震；设置里关了震动就没有 */
    private void feel(int what) { if (k.set("vib") > 0) performHapticFeedback(what); }
    private void tick() { feel(HapticFeedbackConstants.CLOCK_TICK); }

    void crown(float d) {
        if (page == LOG || page == FIX && edit == null) { scroll(d * 48 * u()); return; }
        if (page != here() || !pickable(here())) return;
        turn += d;
        int n = (int) turn;
        turn -= n;
        if (n != 0) roll(here(), n);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float w = getWidth(), x = e.getX(), y = e.getY();
        int a = e.getActionMasked(), u = u();
        if (a == MotionEvent.ACTION_DOWN) {
            if (Ring.ringing) Ring.act(getContext(), "hush");      // 正一直震：在哪一页，碰到屏幕就停
            if (glide != null) glide.cancel();
            axis = page != here() ? 1 : Math.abs(fling) > 1 ? 4 : 0;      // 列表还在滚：这一下只是按住它，不算点
            fling = 0;
            from = page;
            x0 = x; y0 = yLast = y;
            speed = VelocityTracker.obtain();
            if (axis == 0 && here() == FIX && edit == null && grip(x, y) >= 0) {      // 按着横条：开始拖
                from1 = to1 = grip(x, y);
                axis = 6;
                dragY = (TOP + (from1 + 1) * LINE) * u - sink;
                hold1 = y - dragY;
                feel(HapticFeedbackConstants.LONG_PRESS);
                invalidate();
            }
            if (axis == 0 && (k.state(here()) != Clock.IDLE || here() == FIX && edit == null && row(y) >= 0 && row(y) < rows().length() && !undo(row(y)))) { ending = open(here()) && low(x, y); heldAt = SystemClock.uptimeMillis(); postDelayed(full, need()); invalidate(); }
        }
        if (speed == null) return true;
        speed.addMovement(e);
        float dx = x - x0, dy = y - y0;
        if (a == MotionEvent.ACTION_MOVE && axis == 0 && Math.hypot(dx, dy) > w * (ending ? .2f : .05f)) {      // 按着 × 要按 3 秒，手指难免挪一点：挪得远了才不算
            cancel();
            axis = Math.abs(dx) > Math.abs(dy) * 1.2f ? here() == FIX && edit != null ? 5 : 1 : pickable(here()) ? 2 : here() == FIX && edit != null ? 3 : here() >= FIX ? 4 : 3;      // 4 滚动任务、记录那两页，5 任务的设置，向右滑是返回
            if (axis == 1) x0 += Math.signum(dx) * w * .05f; else col[here()] = here() == 2 ? x0 < w / 2 ? 0 : 1 : x0 < w / 2 - 65 * u ? 2 : x0 < w / 2 + 65 * u ? 0 : 1;
            yLast = y;
        }
        if (axis == 1 && a != MotionEvent.ACTION_DOWN) { page = Math.max(0, Math.min(LAST, from - (x - x0) / w)); invalidate(); }
        if (axis == 6 && a == MotionEvent.ACTION_MOVE) {      // 盖过半行就换位置
            dragY = y - hold1;
            int n = Math.max(0, Math.min(k.tasks().length() - 1, Math.round((dragY + sink) / (LINE * u) - TOP / (float) LINE - 1)));
            if (n != to1) tick();
            to1 = n;
            invalidate();
        }
        if (axis == 4 && a == MotionEvent.ACTION_MOVE) { scroll(yLast - y); yLast = y; }
        if (axis == 2) {                                      // 数字跟着手指；到头了就拖不动
            slip -= (y - yLast) / (ROW * u);
            yLast = y;
            while (Math.abs(slip) > .5f) if (roll(here(), slip > 0 ? 1 : -1) == 0) { slip = Math.signum(slip) * .5f; break; }
            invalidate();
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            speed.computeCurrentVelocity(1000);
            float vx = speed.getXVelocity(), vy = speed.getYVelocity();
            speed.recycle();
            speed = null;
            if (axis == 2) roll(here(), Math.round(-vy * .1f / (ROW * u)));        // 甩一下，接着转几格
            axis = axis == 2 ? 3 : axis;
            boolean held = heldAt != 0 && SystemClock.uptimeMillis() - heldAt > 350;          // 按住又没按满就松手：什么都不做
            cancel();
            if (axis == 3 && y - y0 < -50 * u && cross(here())) shown = SystemClock.uptimeMillis();       // 往上滑：× 出来
            if (axis == 1) {
                boolean far = Math.abs(page - from) > .3f;
                int to = vx < -w * .8f || far && page > from ? (int) Math.ceil(page) : vx > w * .8f || far ? (int) Math.floor(page) : Math.round(from);
                go(Math.max(0, Math.min(LAST, to)), true);
            } else if (axis == 6) { int b = to1, f = from1; from1 = -1; if (a == MotionEvent.ACTION_UP && b != f) k.move(f, b); }
            else if (axis == 5) { if (x - x0 > w * .2f) back(); }
            else if (axis == 4) fling = -vy / 60;
            else if (axis == 0 && !held && a == MotionEvent.ACTION_UP) tap(x, y);
            invalidate();
        }
        return true;
    }

    private long did = -9999;                                 // 上一次点成了一件事是什么时候
    // ---- 任务的设置：长按任务打开，和设置那一页一样，一行写一样，点一下当场就改好 ----
    private static final int ITEM = 70, ITEMS = 150;          // 一行多高，第一行的正中间在多高
    private String[][] items() {
        org.json.JSONObject o = k.task(edit);
        if (o == null) return new String[0][];
        return new String[][]{{"名字", o.optString("t")}, {"用时", Log.span(k.spent(o, Clock.now.getAsLong()))}, {"删除"}};
    }
    private void card(Canvas c) {
        int u = u();
        float m = getWidth() / 2f, gap = 28 * u;
        String[][] l = items();
        arrow(c, m - 92 * u, HEAD * u, -1, false);
        mid(c, "任务", m, HEAD * u, 36, NAME, false);
        float wa = 0, wb = 0;                                 // 左边一列、右边一列各有多宽；整块居中，每一列靠左对齐
        for (String[] q : l) {
            p.setTypeface(pixel);
            p.setTextSize(36 * u);
            wa = Math.max(wa, p.measureText(q[0]));
            if (q.length > 1) { p.setTextSize(size(q[1], 230) * u); wb = Math.max(wb, p.measureText(q[1])); }
        }
        float x = m - (wa + gap + wb) / 2;
        for (int j = 0; j < l.length; j++) {
            float y = (ITEMS + j * ITEM) * u;
            boolean on = speed != null && axis == 0 && here() == FIX && item(y0) == j;      // 手指按着的那一行
            p.setTextSize(36 * u);
            mid(c, l[j][0], x + p.measureText(l[j][0]) / 2, y, 36, NAME, on);
            if (l[j].length == 1) continue;
            int big = size(l[j][1], 230);
            p.setTextSize(big * u);
            mid(c, l[j][1], x + wa + gap + p.measureText(l[j][1]) / 2, y, big, INK, on);
        }
    }
    private int item(float y) { return (int) Math.floor((y / u() - ITEMS + ITEM / 2f) / ITEM); }
    private void set(float x, float y) {
        String[][] l = items();
        int j = item(y);
        if (y < 110 * u()) { back(); return; }      // 最上面：回到任务
        if (j < 0 || j >= l.length) return;
        if (j != 1) feel(HapticFeedbackConstants.VIRTUAL_KEY);
        String id = edit;
        if (l[j][0].equals("删除") && id.equals(k.cur())) k.choose("", Clock.now.getAsLong());      // 正选着它：到现在为止的时间先记上，撤回时不会少
        switch (l[j][0]) {
            case "名字": ((Main) getContext()).name(l[j][1], t -> { if (!t.isEmpty()) k.rename(id, t); invalidate(); }); return;
            case "删除": gone = k.task(id); goneAt = k.drop(id, Clock.now.getAsLong()); goneT = SystemClock.uptimeMillis(); back();
        }
        invalidate();
    }
    private void tap(float x, float y) {
        int n = here(), u = u();
        boolean twice = SystemClock.uptimeMillis() - did < 500;      // 连点了两下，第二下不算：不会刚停下又开始。连点箭头是连翻两页，照算
        if (twice && (n >= FIX || y >= 120 * u || !(k.state(n) == Clock.IDLE || runs(n, x < getWidth() / 2f ? -1 : 1)))) return;
        if (n == FIX && edit != null) { set(x, y); return; }
        if (n == FIX && y + sink > 132 * u) {
            int j = row(y), all = rows().length();
            if (undo(j)) { k.put(goneAt, gone); gone = null; feel(HapticFeedbackConstants.VIRTUAL_KEY); invalidate(); return; }
            if (j == all) { did = SystemClock.uptimeMillis(); feel(HapticFeedbackConstants.VIRTUAL_KEY); ((Main) getContext()).name("", t -> { if (!t.isEmpty()) { k.add(t); sink = 1e9f; } go(FIX, false); }); return; }      // 加号：写个名字就存好了
            if (j > all) return;
            did = SystemClock.uptimeMillis();                 // 选中它，或“无”：翻到最近看过的那种计时，那里写着它的名字
            k.choose(j < 0 ? "" : k.tasks().optJSONObject(real(j)).optString("id"), Clock.now.getAsLong());
            feel(HapticFeedbackConstants.VIRTUAL_KEY);
            go(getContext().getSharedPreferences("t", 0).getInt("near", 0), true);
            return;
        }
        if (n == SET) {
            int j = (int) Math.floor((y - first()) / high());
            if (j >= 0 && j < SETS.length) change(j);
            return;
        }
        int way = x < getWidth() / 2f ? -1 : 1;
        if (y < 120 * u && n != LOG && (k.state(n) == Clock.IDLE || runs(n, way))) {        // 最上面：左边的箭头、右边的箭头
            int to = n + way;
            if (to >= 0 && to <= LAST) { did = SystemClock.uptimeMillis(); go(to, true); }
            return;
        }
        if (n == LOG) {                                       // 日、周、月、年
            int j = (int) Math.floor((x - getWidth() / 2f) / (66 * u)) + 2;
            if (Math.abs(y - (TABS * u - deep)) > 30 * u || j < 0 || j > 3 || j == kind) return;
            kind = j;
            deep = 0;
            feel(HapticFeedbackConstants.VIRTUAL_KEY);
            invalidate();
            return;
        }
        if (open(n) && low(x, y)) return;                    // × 要按住，点了不算，也不当成接着走
        if (n == LOG || k.state(n) == Clock.RUN) return;
        k.tap(n, Clock.now.getAsLong());
        did = SystemClock.uptimeMillis();
        feel(HapticFeedbackConstants.VIRTUAL_KEY);
        Ring.act(getContext(), "hush");
    }

    @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
        super.onLayout(ch, l, t, r, b);
        if (android.os.Build.VERSION.SDK_INT >= 29) setSystemGestureExclusionRects(java.util.Collections.singletonList(new Rect(0, 0, r - l, b - t)));
    }

    // ---- 画 ----
    private static final int NOISE = 420;                     // 开始时满屏乱码多少毫秒，之后数字才逐个定住
    private final java.util.Random rnd = new java.util.Random();

    @Override protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        int w = getWidth(), u = u(), h = here(), s = k.state(h);
        long now = SystemClock.uptimeMillis();
        if (axis != 2 && slip != 0) {                         // 滚轮松手后滑到位
            slip *= (float) Math.pow(.8, Math.max(1, now - last) / 16f);
            if (Math.abs(slip) < .01f) slip = 0;
        }
        last = now;
        if (!pickable(h)) slide = 0;
        stream.rim(c, w);
        stream.fall(c, w, u);                                 // 数据流：每一页、开始没开始都有
        drift(c);                                             // 先画边上的花瓣，字压在上面
        if (fling != 0) { scroll(fling); fling *= .92f; if (Math.abs(fling) < .5f) fling = 0; }
        for (int n = 0; n <= LAST; n++) {
            if (Math.abs(page - n) >= 1) continue;
            c.save();
            c.translate((n - page) * w, 0);
            if (n == SET) sets(c); else if (n == LOG) log(c); else if (n == FIX) { if (edit == null) list(c); else card(c); } else one(c, n);
            c.restore();
        }
        if (heldAt != 0) {                                    // 按住：边上一圈光填满
            float in = w * .018f, q = (now - heldAt - 150) / (float) (need() - 150);
            if (q > 0) {
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(w * .016f);
                p.setColor(INK);
                p.setShadowLayer(w * .022f, 0, 0, GLOW);
                c.drawArc(in, in, w - in, w - in, -90, 360 * Math.min(1, q), false, p);
                p.clearShadowLayer();
                p.setAntiAlias(false);
            }
        }
        if (slip != 0 || fling != 0) postInvalidateOnAnimation(); else postInvalidateDelayed(heldAt != 0 || now - t0[h] < 1600 ? 33 : layers > 0 && page < FIX ? 45 : 100);
        int next = k.next();
        if (next >= 0 && Clock.now.getAsLong() >= k.due(next)) Ring.act(getContext(), "check");      // 开着画面时到点，不等闹钟
    }
    private long last;

    private void one(Canvas c, int n) {
        int s = k.state(n), w = getWidth(), u = u();
        float m = w / 2f;
        int kind = s * 2 + (n == 2 && k.rest() ? 1 : 0);
        long up = SystemClock.uptimeMillis();
        if (kind != kinds[n] || seen[n] == -1) { if (seen[n] != -1) { t0[n] = up; loud[n] = s == Clock.OVER || s == Clock.RUN && kinds[n] / 2 != Clock.PAUSE; } seen[n] = s; kinds[n] = kind; }
        long t = up - t0[n], ms = k.show(n, Clock.now.getAsLong());
        int hue = n == 2 && k.rest() ? REST : CYAN;

        if (loud[n] && t < 900) {                             // 开始和到点：满屏乱码退去，一道亮线扫下来，画面抖两下
            c.save();
            c.translate(Stream.jitter(t, u), 0);
            noise(c, w, t < 200 ? 1 : 1 - (t - 200) / (float) NOISE);
            c.restore();
            stream.sweep(c, w, t);
            if (t < NOISE) return;
        }
        // 下面：花。没开始、走着时是亮的，暂停时是暗的，到点时像盖章一样落下来
        if (open(n)) cross(c, m, 330 * u);                   // 往上滑出来的 ×，在花的位置
        else if (s == Clock.OVER) seal(c, m, t - 1100); else flower(c, m - 40.5f * u, 293 * u, 3 * u, s == Clock.PAUSE ? .35f : 1);
        if (s == Clock.IDLE) bold(c, "- Click to Receive -", 24 * u, 401 * u);      // 没开始：和指令终端没任务时一样，花下面一行字
        foot(c, n);
        if (n == 0 && s == Clock.OVER) { task(c, k.name(), m, INK); mid(c, lock("_CLEAR_", n), m, MID * u, 72, CYAN, true); return; }

        if (n != 1 && (s == Clock.RUN || s == Clock.PAUSE)) {      // 还剩多少：一根短线
            float part = Math.min(1, ms / (float) k.whole(n)), wide = w * .5f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(s == Clock.PAUSE ? DIM : part < 1 / 6f ? RED : hue == REST ? REST : NAME);
            c.drawRect(m - wide / 2, 418 * u, m - wide / 2 + wide * part, 420 * u, p);
        }

        // 上面：一行字
        boolean quit = n == here() && ending && turning();      // 按着 ×：字逐个变成“终止”
        String say = quit ? turn("终止") : s == Clock.PAUSE ? "合上双目" : n == 2 && s != Clock.IDLE ? k.rest() ? "休息" : "专注" : WORDS[n];
        int top = s == Clock.PAUSE ? DIM : s == Clock.IDLE ? NAME : s == Clock.RUN ? NAME : hue;
        if (s == Clock.IDLE && n == here()) top = top & 0xFFFFFF | (int) (255 * (1 - slide)) << 24;      // 转滚轮时让开
        mid(c, say, m, HEAD * u, 36, top, s == Clock.OVER);
        // 它下面：任务的名字，没有就不写
        task(c, k.name(), m, (s == Clock.PAUSE ? DIM : INK) & 0xFFFFFF | (int) (255 * (1 - (pickable(n) && n == here() ? slide : 0))) << 24);
        if (slide == 0) for (int way = -1; way <= 1; way += 2) {      // 走着、合上双目时，只画亮的
            boolean lit = runs(n, way);
            if (n + way < 0 || s != Clock.IDLE && !lit) continue;
            p.setTypeface(pixel);
            p.setTextSize(36 * u);
            arrow(c, m + way * Math.max(92 * u, p.measureText(say) / 2 + 20 * u), HEAD * u, way, lit);
        }
        if (n == 2 && s != Clock.IDLE) for (int j = 0; j < 4; j++) {      // 四个一轮：做完的实心，正在做的最亮，没做的空心
            float a = m + (j * 18 - 33) * u, b = 32 * u;
            boolean on = j == k.round();
            p.setStyle(on || j < k.round() ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setStrokeWidth(3 * u);
            p.setColor(on ? s == Clock.PAUSE ? NAME : INK : DIM);
            c.drawRect(a, b, a + 12 * u, b + 12 * u, p);
        }

        // 中间：时间
        if (pickable(n)) {
            if (n != 2) { wheel(c, n, 2, m - 130 * u); wheel(c, n, 0, m); wheel(c, n, 1, m + 130 * u); digits(c, ":", m - 65 * u, MID * u, 5, INK); digits(c, ":", m + 65 * u, MID * u, 5, INK); }      // 时、分、秒
            else {
                wheel(c, n, 0, m - 84 * u);
                wheel(c, n, 1, m + 84 * u);
                float gone = 1 - Math.min(1, Math.abs(slide) * 4);
                if (gone > 0) for (int j = 0; j < 2; j++) mid(c, j == 0 ? "专注" : "休息", m + (j * 168 - 84) * u, 280 * u, 36, Color.argb((int) (255 * gone), 0x4F, 0xA9, 0xB6), false);
            }
        } else {
            long q = n == 1 ? ms / 1000 : (ms + 999) / 1000;
            String x = n == 0 ? two(q / 3600) + ":" + two(q / 60 % 60) + ":" + two(q % 60) : q >= 3600 ? q / 3600 + ":" + two(q / 60 % 60) + ":" + two(q % 60) : two(q / 60) + ":" + two(q % 60);
            digits(c, spin(x, n), m, MID * u, n == 0 ? 5 : q >= 3600 ? 4 : 6, s == Clock.PAUSE ? DIM : s == Clock.IDLE ? INK : hue);
        }
    }
    private static final int HEAD = 67;                       // 最上面那行字的正中间在多高，和指令终端的任务名一样
    private static final int NAMED = 119;                     // 任务名的正中间在多高
    /** 任务名：36 号放不下用 24 号；空的不写 */
    private void task(Canvas c, String t, float m, int color) { if (!t.isEmpty()) mid(c, t, m, NAMED * u(), size(t, 340), color, true); }
    private static final int MID = 209;                       // 时间的正中间在多高
    private float slide;                                      // 滚轮动得多厉害：动的时候上下的数才露出来

    private int graceSeen = -1;                               // 屏上写着的层数
    private boolean graceDown;                                // 刚才是掉了一层
    private long graceAt;                                     // 什么时候变的
    /** 最底下一行，和指令终端一样：加护几层，0 层不写；层数变了从乱码里逐字定住，掉了先变红 */
    private void foot(Canvas c, int n) {
        int u = u();
        long now = SystemClock.uptimeMillis();
        if (layers != graceSeen) { graceDown = layers < graceSeen; graceAt = graceSeen < 0 ? 0 : now; graceSeen = layers; }
        String a = layers > 0 ? "加护 " + layers : "";
        if (graceAt > 0 && now - graceAt < 700) {
            StringBuilder b = new StringBuilder(a);
            for (int j = 0; j < b.length(); j++) if (b.charAt(j) != ' ' && now - graceAt < 250 + (j * 211 % 450)) b.setCharAt(j, Stream.at(rnd.nextInt(999)).charAt(0));
            a = b.toString();
        }
        p.setTypeface(pixel);
        p.setTextSize(24 * u);
        p.setStyle(Paint.Style.FILL);
        p.setColor(graceDown && now - graceAt < 1200 ? RED : REST);
        c.drawText(a, Math.round((getWidth() - p.measureText(a)) / 2), 445 * u, p);
    }
    private void bold(Canvas c, String t, float s, float base) {
        p.setTypeface(pixel);
        p.setTextSize(s);
        p.setStyle(Paint.Style.FILL);
        p.setColor(INK);
        p.setShadowLayer(getWidth() * .022f, 0, 0, GLOW);
        int x = Math.round((getWidth() - p.measureText(t)) / 2);
        c.drawText(t, x, base, p);
        p.clearShadowLayer();
        c.drawText(t, x + s / 12, base, p);
    }
    private void cross(Canvas c, float x, float y) {
        int u = u();
        p.setStyle(Paint.Style.FILL);
        p.setColor(DIM);
        for (int j = -5; j <= 5; j++) for (int g = -1; g <= 1; g += 2) c.drawRect(x + (j * 6 - 3) * u, y + (g * j * 6 - 3) * u, x + (j * 6 + 3) * u, y + (g * j * 6 + 3) * u, p);
    }

    /** 第 n 页的左边（way 是 -1）或右边（1）有没有正在走的、合着双目的、等着开始下一个的 */
    private boolean runs(int n, int way) { for (int j = n + way; j >= 0 && j < 3; j += way) if (k.state(j) != Clock.IDLE) return true; return false; }

    /** 换一种的小箭头。那边有正在走的、合着双目的、等着开始下一个的，就是亮的 */
    private void arrow(Canvas c, float x, float y, int way, boolean lit) {
        int q = 3 * u();
        p.setStyle(Paint.Style.FILL);
        p.setColor(lit ? INK : DIM);
        for (int j = -3; j <= 3; j++) { float a = Math.round(x) + way * (3 - Math.abs(j)) * q; c.drawRect(a, y + j * q, a + q, y + (j + 1) * q, p); }
    }
    private final int[] kinds = new int[4];
    private final boolean[] loud = new boolean[4];            // 这次变化要不要满屏乱码：暂停、接着走不用

    /** 数字的笔画，9 格宽 16 格高，每一笔两格粗，拐角去掉一格。七笔：上、右上、右下、下、左下、左上、中 */
    private static final int[] STROKES = {0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F};
    private static final int[][] SIDE = {{1, 0, 8, 1}, {8, 1, 9, 8}, {8, 8, 9, 15}, {1, 15, 8, 16}, {0, 8, 1, 15}, {0, 1, 1, 8}, {1, 7, 8, 8}};

    private static final int[][] ONE = {{4, 0, 5, 15}, {3, 1, 4, 2}, {2, 2, 3, 3}, {2, 15, 7, 16}};      // 1 单独画：带一撇和底座，站在正中间

    /** 写时间：q 是一格几个像素，x、y 是正中间 */
    private void digits(Canvas c, String t, float x, float y, int q, int color) {
        q *= u();
        float wide = -2 * q;
        for (int j = 0; j < t.length(); j++) wide += (t.charAt(j) == ':' ? 4 : 11) * q;
        float a = Math.round(x - wide / 2), top = Math.round(y - 8 * q);
        path.reset();
        for (int j = 0; j < t.length(); j++) {
            char ch = t.charAt(j);
            if (ch == ':') { for (int b : new int[]{4, 10}) path.addRect(a + q / 2, top + b * q + q / 2, a + q / 2 + q, top + b * q + q / 2 + q, Path.Direction.CW); a += 4 * q; continue; }
            if (ch == '1') for (int[] b : ONE) path.addRect(a + b[0] * q, top + b[1] * q, a + b[2] * q, top + b[3] * q, Path.Direction.CW);
            else for (int b = 0; b < 7; b++) if ((STROKES[ch - '0'] >> b & 1) == 1) path.addRect(a + SIDE[b][0] * q, top + SIDE[b][1] * q, a + SIDE[b][2] * q, top + SIDE[b][3] * q, Path.Direction.CW);
            a += 11 * q;
        }
        p.setStyle(Paint.Style.FILL);
        {                                                     // 光晕：画两遍，外面一圈淡的
            p.setColor(GLOW);
            p.setMaskFilter(halo == null ? halo = new BlurMaskFilter(9 * u(), BlurMaskFilter.Blur.NORMAL) : halo);
            p.setAlpha(Color.alpha(color) * 7 / 10);
            c.drawPath(path, p);
            p.setMaskFilter(null);
        }
        p.setColor(color);
        c.drawPath(path, p);
    }
    private final Path path = new Path();
    private BlurMaskFilter halo;

    /** 开始时每一位先乱转，再逐个定住 */
    private String spin(String t, int n) {
        long at = SystemClock.uptimeMillis() - t0[n] - NOISE;
        if (!loud[n] || at > 800) return t;
        StringBuilder b = new StringBuilder(t);
        for (int j = 0; j < b.length(); j++) if (b.charAt(j) != ':' && at < 220 + j * 211 % 500) b.setCharAt(j, (char) ('0' + (Math.abs(at) / 45 * 7 + j * 3) % 10));
        return b.toString();
    }

    private void wheel(Canvas c, int n, int col, float x) {
        boolean mine = n == here() && col == this.col[n];
        float off = mine ? slip : 0;
        if (mine) slide = slip != 0 || axis == 2 ? Math.min(1, slide + .2f) : Math.max(0, slide - .12f);
        for (int d = Math.round(off) - 1; d <= Math.round(off) + 1; d++) {
            int v = k.near(n, col, d);
            if (v < 0) continue;
            float a = Math.abs(d - off), y = (MID + (d - off) * ROW) * u();
            String t = n != 2 ? two(v) : "" + v;
            if (a < .5f) digits(c, t, x, y, n != 2 ? 5 : 6, INK); else if (mine && slide > 0) digits(c, t, x, y + (d > off ? 12 : -12) * u(), 3, Color.argb((int) (255 * slide), 0x3A, 0x76, 0x83));
        }
        if (mine && slide > 0 && slide < 1) postInvalidateOnAnimation();
    }

    private void noise(Canvas c, int w, float keep) {
        if (keep <= 0) return;
        int u = u();
        p.setTypeface(pixel);
        p.setTextSize(36 * u);
        p.setStyle(Paint.Style.FILL);
        float cw = 22 * u, m = w / 2f;
        for (float y = 18 * u; y < w; y += 36 * u) for (float x = m % cw; x < w; x += cw) {
            if (Math.hypot(x - m, y - m) > m - 10 * u || rnd.nextFloat() > keep) continue;
            p.setColor(rnd.nextInt(6) == 0 ? INK : DIM);
            String a = Stream.at(rnd.nextInt(999));
            c.drawText(a, Math.round(x - p.measureText(a) / 2), Math.round(y + 13 * u), p);
        }
    }

    /** 到点：字下面落下一朵花，像盖章。t 是开始落了多少毫秒 */
    private void seal(Canvas c, float m, long t) {
        if (t < 0) return;
        float q = Math.min(1, t / 340f), z = q < .55f ? 2.4f - 1.48f * q / .55f : .92f + .08f * (q - .55f) / .45f;
        c.save();
        c.scale(z, z, m, 329 * u());
        flower(c, m - 40.5f * u(), 293 * u(), 3 * u(), Math.min(1, q / .55f));
        c.restore();
    }

    // 花瓣的三种形状，和网页一样：起点，后面每 6 个数是一段曲线
    private static final float[][] SHAPE = {
        {-30, 14, -38, -8, -24, -27, -2, -28, 16, -29, 30, -16, 42, -3, 30, 10, 20, 20, 2, 23, -12, 25, -26, 24, -30, 14},
        {-28, -20, -14, -32, 12, -28, 24, -14, 34, -2, 30, 20, 16, 30, 4, 34, -14, 24, -24, 10, -32, 0, -36, -12, -28, -20},
        {-6, -34, 10, -24, 20, -4, 12, 14, 6, 28, -6, 34, -16, 36, -10, 24, -8, 14, -2, 2, 2, -10, 0, -22, -6, -34}};
    private static final int[][] TINT = {{0xFF6FB6FF, 0xFFD3ECFF, 0xFFFFFFFF}, {0xFFFFFFFF, 0xFFEAF6FF, 0xFF8CCBFF}, {0xFFFFFFFF, 0xFFF3FAFF, 0xFFA9DAFF}, {0xFF8FDDFF, 0xFF38B2FF, 0xFF2A8BFF}};
    private final Bitmap[] leaf = new Bitmap[4];              // 画好的花瓣，带泛光，只画一次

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

    private int layers;                                       // 现在有几层花瓣
    private long asked = -1;                                  // layers 是哪一秒算的，一秒算一次

    /** 今天每专注满 5 分钟多一层花瓣，最多 9 层，合着双目、又没有别的在走，每满 5 分钟掉一层，零点从 0 层开始。画法和指令终端的加护一样：0 层没有，1 层 3 片，每多一层多 2 片，从屏边浮进来，只贴着边走 */
    private void drift(Canvas c) {
        long now = Clock.now.getAsLong();
        if (now / 1000 != asked) { asked = now / 1000; layers = k.layers(now); }
        if (layers == 0 || page >= FIX) return;               // 任务、记录、设置三页不画，免得压着字；滑过去时淡掉
        float w = getWidth(), t = SystemClock.uptimeMillis() % 86400000 / 1000f;
        for (int k = 0; k < layers * 2 + 1; k++) {
            float u = t / (5 + k % 5 * .7f) + k * .618f, q = u % 1;
            java.util.Random r = new java.util.Random(((int) u) * 7919L + k * 104729L);
            r.nextFloat();
            double way = Math.toRadians(-58 + r.nextFloat() * 296 + (r.nextFloat() - .5f) * 26 * q);          // 避开正上方的步数
            int kind = r.nextFloat() < .3f ? 3 : r.nextInt(3);
            float z = w / 466 * (kind == 3 ? 7 + r.nextFloat() * 6 : 11 + r.nextFloat() * r.nextFloat() * 15) / 36, far = w * (.505f - .045f * (float) Math.sqrt(q)), turn = r.nextFloat() * 360, spin = (r.nextFloat() - .5f) * 340, f = 1 + r.nextFloat() * 1.6f;
            c.save();
            c.translate(w / 2 + (float) Math.cos(way) * far, w / 2 + (float) Math.sin(way) * far);
            c.rotate(turn + spin * q);
            c.scale(z, z * (.4f + .6f * (float) Math.abs(Math.cos(q * 5 * f + k))));
            air.setAlpha((int) (235 * Math.min(1, FIX - page) * Math.min(1, q * 9) * Math.min(1, (1 - q) * 7)));
            c.drawBitmap(leaf(kind), -100, -100, air);
            c.restore();
        }
    }

    private static String two(long n) { return (n < 10 ? "0" : "") + n; }

    /** 刚变的时候是乱码，逐字定住 */
    private String lock(String t, int n) {
        long at = SystemClock.uptimeMillis() - t0[n];
        if (loud[n]) at -= NOISE;
        if (at > 800) return t;
        StringBuilder b = new StringBuilder(t);
        for (int j = 0; j < b.length(); j++) if (b.charAt(j) != ':' && at < 220 + j * 211 % 500) b.setCharAt(j, Stream.at((int) (Math.abs(at) / 45) * 17 + j * 31).charAt(0));
        return b.toString();
    }

    /** 居中写一行，y 是字的正中间 */
    private void mid(Canvas c, String t, float x, float y, int size, int color, boolean glow) {
        p.setTypeface(pixel);
        p.setTextSize(size * u());
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        if (glow) p.setShadowLayer(getWidth() * .022f, 0, 0, GLOW);
        c.drawText(t, Math.round(x - p.measureText(t) / 2), Math.round(y + size * u() * .36f), p);
        p.clearShadowLayer();
    }

    private Bitmap petals;
    /** 指令终端的那朵花，4.8 秒一明一暗 */
    private void flower(Canvas c, float x, float y, int q, float alpha) {
        int pad = 30 * u();
        if (petals == null) {
            petals = Bitmap.createBitmap(27 * q + 2 * pad, 24 * q + 2 * pad, Bitmap.Config.ARGB_8888);
            Canvas b = new Canvas(petals);
            Path s = new Path();
            for (int j = 0; j < 24; j++) for (int i = 0; i < 27; i++) if (FLOWER[j].charAt(i) == '#') s.addRect(pad + i * q, pad + j * q, pad + (i + 1) * q, pad + (j + 1) * q, Path.Direction.CW);
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setColor(GLOW);
            g.setMaskFilter(new BlurMaskFilter(12 * u(), BlurMaskFilter.Blur.NORMAL));
            b.drawPath(s, g);
            g.setMaskFilter(null);
            g.setAntiAlias(false);
            g.setColor(INK);
            b.drawPath(s, g);
        }
        air.setAlpha((int) (255 * alpha * (.78 + .11 * (1 + Math.cos(SystemClock.uptimeMillis() % 4800 / 4800.0 * 2 * Math.PI)))));
        c.drawBitmap(petals, Math.round(x) - pad, Math.round(y) - pad, air);
    }
    private final Paint air = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
}
