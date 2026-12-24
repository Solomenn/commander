package px.terminal;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import io.nayuki.qrcodegen.QrCode;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Random;
import java.util.function.Consumer;

/**
 * 整块圆屏。四种画面：
 *   PAIR   没配对：二维码
 *   IDLE   待机：像素花
 *   RECV   指令到了还没看：像素花 + "- Click to Receive -"，点一下开始破译
 *   TEXT   满屏乱码 → 正文逐字定住，末尾光标闪烁；看完再点一下收起
 */
final class Screen extends View {
    private static final int PAIR = 0, IDLE = 1, RECV = 2, TEXT = 3;
    private static final int INK = 0xFFD6FFFF, BODY = 0xFF7DF0F5, GLOW = 0xFF12B4DC, DIM = 0xFF3E8C9C;
    private static final String JUNK = "!#$%&*+/<=>?@[]^{|}~0123456789ABCDEFGHKMNPRSTVXYZ";
    private static final float LINE = 1.3f;                   // 行高是字号的几倍
    private static final int STEP = 45;                       // 乱码每 45 毫秒换一次
    private static final int FULL = 900, BODY0 = 1250, BODY1 = 3300; // 满屏乱码到此为止；正文第一个字、最后一个字定住（毫秒）

    private static final String[] FLOWER = {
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
    private final Consumer<String> read;
    private final Beep beep = new Beep();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random();
    private int mode = IDLE;
    private boolean showPair;
    private QrCode qr;
    private String curId;                                     // null 表示在重看上一条
    private String text = "";
    private long t0;
    private float size, scroll, maxScroll;
    private final ArrayList<String> lines = new ArrayList<>();
    private int[] lock, relapse;                              // 每个字定住的时刻；其中一部分字中途退回乱码的时刻（0 = 不退回）
    private final GestureDetector g;

    Screen(Context c, Store st, Consumer<String> read) {
        super(c);
        pixel = Typeface.createFromAsset(c.getAssets(), "pixel.otf");
        this.st = st;
        this.read = read;
        g = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) { tap(); return true; }
            @Override public void onLongPress(MotionEvent e) {
                if (mode == IDLE) { showPair = true; refresh(); }
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { scroll(dy); return true; }
        });
    }

    boolean busy() { return mode == RECV || mode == TEXT; }
    void pause() { beep.stop(); }

    void scroll(float dy) {
        if (mode != TEXT) return;
        scroll = Math.max(0, Math.min(maxScroll, scroll + dy));
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // 只有待机画面认长按（调出二维码）；其他画面按多久都算点一下
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) g.setIsLongpressEnabled(mode == IDLE);
        return g.onTouchEvent(e);
    }

    /** 按现在保存的东西决定显示哪种画面；正在看的指令不打断。 */
    void refresh() {
        if (mode == TEXT) { invalidate(); return; }
        if (st.peek() != null) mode = RECV;
        else if (showPair || !st.p.getBoolean("paired", false)) mode = PAIR;
        else mode = IDLE;
        invalidate();
    }

    private void tap() {
        switch (mode) {
            case RECV:
                ((Main) getContext()).quiet();
                JSONObject m = st.peek();
                if (m == null) { refresh(); return; }
                curId = m.optString("id");
                st.pop();                                     // 点开就算看过；待机时点一下能重看
                begin(m.optString("x"));
                break;
            case TEXT:
                if (SystemClock.uptimeMillis() - t0 < BODY1) { t0 = SystemClock.uptimeMillis() - BODY1 - 500; beep.stop(); invalidate(); return; }
                beep.stop();
                mode = IDLE;
                refresh();
                break;
            case IDLE:
                String last = st.p.getString("last", "");
                if (!last.isEmpty()) { curId = null; begin(last); }
                break;
            case PAIR:
                if (st.p.getBoolean("paired", false)) { showPair = false; mode = IDLE; refresh(); }
        }
    }

    private void begin(String x) {
        text = "\u3000" + x + "_";                              // 首行缩进一个字，末尾跟光标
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
        if (curId != null) read.accept(curId);
        invalidate();
    }

    // ---- 排版：圆屏上每一行能放多宽，由这一行离圆心多远决定 ----
    private float chord(float yTop, float yBot) {
        float r = getWidth() / 2f - getWidth() * .055f, c = getHeight() / 2f;
        float d = Math.max(Math.abs(yTop - c), Math.abs(yBot - c));
        return d >= r ? 0 : 2 * (float) Math.sqrt(r * r - d * d);
    }

    private void layoutText() {
        for (int k = 4; k >= 3; k--) {                        // 字号是 12 的整数倍，像素才整齐
            size = 12 * k * unit();
            for (int n = 1; n <= 7; n++) {
                float h = n * size * LINE, top = (getHeight() - h) / 2;
                float w = chord(top, top + h);
                if (w < size * 5) break;
                wrap((float) Math.floor(w / size) * size);
                if (lines.size() <= n) { maxScroll = 0; return; }
            }
        }
        // 最小字号还放不下：按固定宽度排，用手指或表冠滚动
        wrap(9 * size);
        maxScroll = Math.max(0, lines.size() * size * LINE - getHeight() * .62f);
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
        switch (mode) {
            case PAIR: pair(c); break;
            case IDLE: idle(c); break;
            case RECV: flower(c); bold(c, "- Click to Receive -", 36 * unit(), Math.round(getHeight() * .755f)); break;
            case TEXT: text(c); break;
        }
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

    private void idle(Canvas c) { flower(c); link(c); }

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
        c.drawBitmap(petals, 0, 0, null);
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
        if (t0 == 0) { t0 = SystemClock.uptimeMillis(); beep.decode(BODY0, BODY1); }
        long t = SystemClock.uptimeMillis() - t0;
        float w = getWidth(), lh = size * LINE;
        boolean done = t >= BODY1;
        if (t < BODY0) noise(c, t < FULL ? 1 : 1 - (float) (t - FULL) / (BODY0 - FULL));
        if (t < FULL) { postInvalidateDelayed(STEP); return; }

        float top = maxScroll > 0 ? w * .19f - scroll : (w - lines.size() * lh) / 2, wide = 0;
        font(size);
        for (String l : lines) wide = Math.max(wide, p.measureText(l));
        float left = Math.round((w - wide) / 2);
        c.save();
        if (maxScroll > 0) c.clipRect(0, w * .17f, w, w * .83f);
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

        postInvalidateDelayed(done ? 530 - (t - BODY1) % 530 : STEP);
    }
}
