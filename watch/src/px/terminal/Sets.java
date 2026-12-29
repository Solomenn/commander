package px.terminal;

import android.graphics.*;
import org.json.JSONObject;
import java.util.ArrayList;

/**
 * 设置页。一行写一样：名字和现在的值，点一下换成下一个值；时间那一行点左边的减号、右边的加号。
 * 改了马上生效，iPhone 和 Mac 上也跟着变。
 */
final class Sets extends Page {
    private static final String[][] ALL = {{"fine", "粗细", "粗", "中", "细"}, {"vib", "震动", "关", "轻", "重"}, {"snd", "声音", "关", "开"}, {"nud", "提醒", "关", "1次", "3次"}, {"lock", "锁屏", "关", "开"}};
    private static final int[][] VALUES = {{0, 1, 2}, {0, 1, 2}, {0, 1}, {0, 1, 3}, {0, 1}};

    private int down = -1;                                    // 手指按在第几行；-1 = 没按着

    Sets(Screen v, Store st, Typeface pixel) { super(v, st, pixel); }

    /** 现在有哪几行。没有任务就没有合上双目，没有正在做的一步就没有时间 */
    private ArrayList<String> rows() {
        ArrayList<String> l = new ArrayList<>();
        if (Tasks.head(st) != null) l.add("pause");
        if (Tasks.step(st) != null) l.add("time");
        for (String[] a : ALL) l.add(a[0]);
        l.add("pair");
        return l;
    }

    private float high() { return v.getHeight() * .15f; }
    /** 第一行的上边：行少时整列居中，行多时从屏高的 0.17 开始 */
    @Override float top() { return Math.max(v.getHeight() * .17f, (v.getHeight() - total()) / 2); }
    @Override float total() { return rows().size() * high(); }

    private int at(float y) {
        int n = rows().size(), k = (int) Math.floor((y + scroll - top()) / high());
        return k >= 0 && k < n ? k : -1;
    }

    @Override void press(float x, float y) { down = at(y); v.invalidate(); }
    @Override void release() { down = -1; v.invalidate(); }

    /** 点了一下 */
    @Override void tap(float x, float y) {
        int k = at(y);
        release();
        if (k < 0) return;
        String r = rows().get(k);
        try {
            if (r.equals("time")) {
                int by = x < v.getWidth() * .36f ? -1 : x > v.getWidth() * .64f ? 1 : 0;
                JSONObject now = Tasks.step(st);
                if (by == 0 || now == null) return;
                Tasks.time(st, Tasks.head(st).optString("id"), now.optString("s"), next(now.optInt("m", 5), by));
            } else if (r.equals("pair")) { v.pair(); return; }
            else if (r.equals("pause")) Tasks.pause(st, !Tasks.paused(st));
            else for (int i = 0; i < ALL.length; i++) if (ALL[i][0].equals(r)) {
                int j = index(i), to = VALUES[i][(j + 1) % VALUES[i].length];
                Tasks.set(st, r, to);
                if (r.equals("vib")) Link.buzz(v.getContext(), 0, 90, 70, 90, 70, 260);     // 改了震动、声音就当场试一下
                if (r.equals("snd")) v.sample();
            }
        } catch (Exception ignored) { }
        v.changed(false);
        scroll(0);
    }

    private int index(int i) {
        for (int j = 0; j < VALUES[i].length; j++) if (VALUES[i][j] == st.set(ALL[i][0])) return j;
        return 0;
    }

    /** 和网页一样：5 分钟以内一次 1 分钟，30 分钟以内一次 5 分钟，再往上一次 10 分钟 */
    private static int next(int m, int by) {
        int g = by > 0 ? (m < 5 ? 1 : m < 30 ? 5 : 10) : (m <= 5 ? 1 : m <= 30 ? 5 : 10);
        int to = by > 0 ? (m / g + 1) * g : ((m + g - 1) / g - 1) * g;
        return Math.max(1, Math.min(180, to));
    }

    @Override void draw(Canvas c) {
        ArrayList<String> l = rows();
        float h = high(), w = v.getWidth(), y = top() - scroll;
        for (int k = 0; k < l.size(); k++, y += h) {
            float base = y + h / 2 + 13 * unit();
            if (base < 0 || y > v.getHeight()) continue;
            String r = l.get(k);
            boolean on = k == down;
            if (r.equals("time")) {
                row(c, "时间", Tasks.step(st).optInt("m", 5) + "分", base, on);
                mid(c, "-", w * .17f, base, INK, on);
                mid(c, "+", w * .83f, base, INK, on);
            } else if (r.equals("pair")) mid(c, "二维码", w / 2, base, INK, on);
            else if (r.equals("pause")) {
                String t = Tasks.paused(st) ? "睁开双目" : "合上双目";
                mid(c, t, w / 2, base, INK, on);
            } else for (int i = 0; i < ALL.length; i++) if (ALL[i][0].equals(r)) row(c, ALL[i][1], ALL[i][2 + index(i)], base, on);
        }
    }

    /** 名字暗，值亮，两样合起来居中 */
    private void row(Canvas c, String name, String value, float base, boolean on) {
        float gap = 28 * unit(), a = wide(name, 36), b = wide(value, 36), x = (v.getWidth() - a - gap - b) / 2;
        put(c, name, x, base, 36, NAME, on);
        put(c, value, x + a + gap, base, 36, INK, on);
    }
}
