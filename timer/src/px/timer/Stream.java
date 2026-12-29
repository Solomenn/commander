package px.timer;

import android.graphics.*;
import android.os.SystemClock;

/** 字后面的东西，和指令终端一样：屏幕边缘的微光，扫过的亮线 */
final class Stream {
    private static final String JUNK = "!#$%&*+/<=>?@[]^{|}~0123456789ABCDEFGHKMNPRSTVXYZ";

    private Paint rim;

    static String at(int k) { int i = Math.floorMod(k, JUNK.length()); return JUNK.substring(i, i + 1); }

    /** 屏幕边缘往里透的一点光 */
    void rim(Canvas c, float w) {
        if (rim == null) {
            rim = new Paint();
            rim.setShader(new RadialGradient(w / 2, w / 2, w / 2, new int[]{0x0012B4DC, 0x0012B4DC, 0x0A12B4DC, 0x1E12B4DC}, new float[]{0, .78f, .92f, 1}, Shader.TileMode.CLAMP));
        }
        c.drawRect(0, 0, w, w, rim);
    }

    /** 开始和到点时：一道亮线 620 毫秒从上扫到下。t 是到了多少毫秒 */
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
