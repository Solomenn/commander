package px.terminal;

import android.graphics.*;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Random;

/** 终端屏幕里字后面的东西，和网页上的一样：往下落的数据流；正在拆小时一行往左、一行往右的乱码流；屏幕边缘的微光；指令到时扫过的亮线 */
final class Stream {
    private static final String JUNK = "!#$%&*+/<=>?@[]^{|}~0123456789ABCDEFGHKMNPRSTVXYZ";

    /** 一条往下落的字：横向位置、最下面一个字的位置、每秒落多少、有几个字、从哪个字开始 */
    private static final class Drop { float x, y, v; int n, k; }

    private final ArrayList<Drop> drops = new ArrayList<>();
    private final Random rnd = new Random();
    private final Paint p = new Paint();
    private Paint rim;
    private long last;

    Stream(Typeface pixel) { p.setTypeface(pixel); p.setTextAlign(Paint.Align.CENTER); }

    private static String at(int k) { int i = Math.floorMod(k, JUNK.length()); return JUNK.substring(i, i + 1); }

    /** 数据流。字很暗，越往上越淡 */
    void fall(Canvas c, float w, float u) {
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(.1f, (now - last) / 1000f), cell = 24 * u, row = 28 * u;
        last = now;
        while (drops.size() < 11) {
            Drop d = new Drop();
            d.x = (rnd.nextInt((int) (w / cell)) + .5f) * cell;
            d.y = rnd.nextFloat() * w * 1.4f - w * .4f;
            d.v = (28 + rnd.nextFloat() * 60) * u;
            d.n = 5 + rnd.nextInt(9);
            d.k = rnd.nextInt(999);
            drops.add(d);
        }
        p.setTextSize(24 * u);
        p.setColor(0xFF58C7DA);
        for (Drop d : drops) {
            d.y += d.v * dt;
            for (int k = 0; k < d.n; k++) {
                float y = ((int) Math.floor(d.y / row) - k) * row;
                if (y < 0 || y > w + row) continue;
                p.setAlpha(Math.round(255 * .17f * (1 - k / (float) d.n)));
                c.drawText(at(d.k + k * 17 + (int) (now / 900 % 9973)), d.x, y, p);
            }
        }
        drops.removeIf(d -> d.y - d.n * row > w);
    }

    /** 正在拆小 */
    void busy(Canvas c, float w, float u) {
        long t = SystemClock.uptimeMillis() % 3600000;
        float cell = 24 * u;
        p.setTextSize(24 * u);
        p.setColor(0xFF3C9DB0);
        int n = 0;
        for (float y = 18 * u; y < w; y += 32 * u, n++) {
            int way = n % 2 == 0 ? -1 : 1;
            float run = t * .056f * u * way, off = run % cell;
            for (int k = -1; k <= w / cell + 1; k++) {
                int h = (k - (int) (run / cell)) * 7919 + n * 104729 + (int) (t / (260 + n % 5 * 90)) * 31;
                p.setAlpha(Math.round(255 * (.3f + Math.floorMod(h, 7) * .05f)));
                c.drawText(at(h), k * cell + off, y + 9 * u, p);
            }
        }
    }

    /** 屏幕边缘往里透的一点光 */
    void rim(Canvas c, float w) {
        if (rim == null) {
            rim = new Paint();
            rim.setShader(new RadialGradient(w / 2, w / 2, w / 2, new int[]{0x0012B4DC, 0x0012B4DC, 0x0A12B4DC, 0x1E12B4DC}, new float[]{0, .78f, .92f, 1}, Shader.TileMode.CLAMP));
        }
        c.drawRect(0, 0, w, w, rim);
    }

    /** 指令到了：一道亮线 620 毫秒从上扫到下。t 是到了多少毫秒 */
    void sweep(Canvas c, float w, long t) {
        if (t >= 620) return;
        float y = -.05f * w + 1.2f * w * t / 620f, h = w * .15f;
        Paint q = new Paint();
        q.setShader(new LinearGradient(0, y - h, 0, y, 0x0012B4DC, 0x557FE9FF, Shader.TileMode.CLAMP));
        c.drawRect(0, y - h, w, y, q);
        q.setShader(null);
        q.setColor(0xFFD6FFFF);
        c.drawRect(0, y, w, y + w * .006f, q);
    }

    /** 画面横着抖两下：t 毫秒时偏多少 */
    static float jitter(long t, float u) { return t < 70 ? -16 * u : t < 140 ? 12 * u : t < 210 ? -7 * u : t < 280 ? 4 * u : 0; }
}
