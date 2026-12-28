package px.terminal;

import android.graphics.*;
import org.json.*;
import java.util.*;

/** 设置右边的一页：和接收指令的画面一样，一朵花，下面是今天、这周、这月、今年做完的，新的在上面。以前的和总结在 iPhone、Mac 上看 */
@SuppressWarnings("unchecked")
final class Today extends Page {
    private JSONObject d = new JSONObject();
    private String today = "";
    private static final String KINDS = "DWMY", WORDS = "日周月年";
    private int kind;
    /** 算好的是哪一段、算的时候 Log 存过几次。一年要读很多文件，放在后台算 */
    private String have = "";
    private volatile JSONObject span = new JSONObject();

    Today(Screen v, Store st, Typeface pixel) { super(v, st, pixel); }

    private JSONObject was;
    private JSONArray rows = new JSONArray();
    private final List<Object[]> lines = new ArrayList<>();        // 时间线，一天一条：{日子, 一段一段的}
    private long most = 1;                                         // 用得最久的那一步（年是那个月）多少毫秒，它的横线画满
    /** 记录变了才重新排一遍。新的在上面；周和月每天先是日期；一步里合上双目过的，下面另有一行合上双目；整件事做完，先是这件事的名字和 _CLEAR_ */
    private void arrange(String key) {
        if (was == d) return;
        was = d;
        rows = new JSONArray();
        lines.clear();
        most = 1;
        JSONArray r = d.optJSONArray("r");
        try {
            if (kind == 0) { JSONArray l = d.optJSONArray("l"); day(l); lines.add(new Object[]{key, Log.line(l)}); return; }
            for (int k = r == null ? -1 : r.length() - 1; k >= 0; k--) {
                JSONObject q = r.getJSONObject(k);
                if (kind == 3) { rows.put(q); most = Math.max(most, q.optLong("ms")); continue; }
                rows.put(new JSONObject().put("k", "h").put("d", q.optString("d")));
                day(q.getJSONArray("l"));
                lines.add(new Object[]{q.optString("d"), Log.line(q.getJSONArray("l"))});
            }
        } catch (JSONException ignored) { }
    }
    private void day(JSONArray l) throws JSONException {
        for (int k = l == null ? -1 : l.length() - 1; k >= 0; k--) {
            JSONObject r = l.getJSONObject(k);
            if (r.has("e")) rows.put(new JSONObject().put("k", "e").put("t", r.optString("t")));
            rows.put(r);
            if (r.optLong("w") > 0 && !r.has("o")) rows.put(new JSONObject().put("k", "w").put("w", r.optLong("w")));
            if (!r.optString("k").equals("a")) most = Math.max(most, r.optLong("T") - r.optLong("w"));
        }
    }
    /** 时间线那一块有多高 */
    private float chart() { return kind == 3 || lines.isEmpty() ? 0 : (lines.size() * 34 + 52) * unit(); }

    /** 画时间线：同一个钟点上下对齐，亮的是在做，暗的是合上双目 */
    private void line(Canvas c, float y) {
        float u = unit(), x0 = (kind == 0 ? 83 : 122) * u, x1 = (kind == 0 ? 383 : 392) * u, lo = 24, hi = 0;
        for (Object[] o : lines) for (float[] a : (List<float[]>) o[1]) { lo = Math.min(lo, a[0]); hi = Math.max(hi, a[1]); }
        if (hi <= lo) return;
        lo = (float) Math.floor(lo); hi = Math.min(24, (float) Math.ceil(hi));
        if (hi - lo < 2) { hi = Math.min(24, lo + 2); lo = hi - 2; }
        int gap = 6;
        for (int g : new int[]{6, 4, 3, 2, 1}) if ((hi - lo) / g <= 5) gap = g;
        float q = (x1 - x0) / (hi - lo), num = kind == 0 ? y + 58 * u : y + 20 * u;   // 好几天时钟点写在最上面
        if (kind > 0) y += 28 * u;
        float end = y + lines.size() * 34 * u;
        p.setStyle(Paint.Style.FILL);
        p.clearShadowLayer();
        for (int h = (int) Math.ceil(lo / gap) * gap; h <= hi; h += gap) {
            p.setColor(0xFF12303A);
            c.drawRect(x0 + (h - lo) * q, y, x0 + (h - lo) * q + u, end, p);
            put(c, "" + h, x0 + (h - lo) * q - wide("" + h, 24) / 2, num, 24, NAME, false);
        }
        for (Object[] o : lines) {
            if (y < v.getHeight() && y > -34 * u) {
                if (kind > 0) { String t = Integer.parseInt(((String) o[0]).substring(6)) + "日"; put(c, t, x0 - 14 * u - wide(t, 24), y + 26 * u, 24, NAME, false); }
                p.setColor(0xFF12303A);
                c.drawRect(x0, y + 17 * u, x1, y + 18 * u, p);
                for (float[] a : (List<float[]>) o[1]) { p.setColor(a[2] > 0 ? CYAN : 0xFF24505C); c.drawRect(x0 + (a[0] - lo) * q, y + 12 * u, Math.max(x0 + (a[1] - lo) * q, x0 + (a[0] - lo) * q + 2 * u), y + 22 * u, p); }
            }
            y += 34 * u;
        }
    }
    /** 一步用了多久画成一条横线，用得最久的画满 */
    private void bar(Canvas c, float y, long ms) {
        float u = unit(), x = 113 * u;
        p.setStyle(Paint.Style.FILL);
        p.clearShadowLayer();
        p.setColor(0xFF12303A);
        c.drawRect(x, y, x + 240 * u, y + 3 * u, p);
        p.setColor(CYAN);
        c.drawRect(x, y, x + Math.max(2 * u, 240 * u * ms / most), y + 3 * u, p);
    }
    private float high() { return 100 * unit(); }
    @Override float top() { return Math.round(v.getHeight() * .65f); }
    @Override float total() { return chart() + rows.length() * high() + 100 * unit(); }
    @Override void press(float x, float y) { }
    @Override void release() { v.invalidate(); }
    @Override void reset() { kind = 0; super.reset(); }
    /** 点日、周、月、年 */
    @Override void tap(float x, float y) {
        float u = unit(), at = y - (top() - scroll - 44 * u);
        int k = (int) Math.floor((x - v.getWidth() / 2f) / (66 * u)) + 2;
        if (Math.abs(at) > 30 * u || k < 0 || k > 3 || k == kind) return;
        kind = k;
        scroll = 0;
        v.invalidate();
    }

    /** 今天所在的周、月、年的合计；还没算好就先给空的，算好了再画一次 */
    private JSONObject span(String key) {
        String want = key + "/" + Log.stamp;
        if (!want.equals(have)) {
            if (!have.startsWith(key + "/")) span = new JSONObject();
            have = want;
            new Thread(() -> { JSONObject o = Log.range(st, key); if (want.equals(have)) span = o; v.postInvalidate(); }).start();
        }
        return span;
    }

    @Override void draw(Canvas c) {
        String key = Log.key(KINDS.charAt(kind), Log.date(System.currentTimeMillis()));
        if (kind > 0) { d = span(key); today = ""; }
        else if (!today.equals(key + "/" + Log.stamp)) { d = Log.day(st, key); today = key + "/" + Log.stamp; }
        arrange(key);
        JSONArray l = rows;
        int dim = 0xFF2F5F6B;
        float u = unit(), y = top() - scroll;
        String[] t = (kind == 0 ? Log.total(d) : d.optString("tot")).split("，");
        boolean none = t[0].isEmpty();
        flower(c, (v.getWidth() - 108 * u) / 2, y - 236 * u, 4 * u, none ? 0xFF2B5964 : INK, !none);
        String name = Log.title(key);
        center(c, kind == 1 ? name : "- " + name + " -", y - 92 * u, 24, none ? NAME : INK, !none);
        for (int k = 0; k < 4; k++) put(c, WORDS.substring(k, k + 1), v.getWidth() / 2f + (66 * (k - 2) + 21) * u, y - 36 * u, 24, k == kind ? INK : 0xFF3A7683, k == kind);
        if (none) return;
        if (chart() > 0) line(c, y);
        y += chart();
        for (int k = 0; k < l.length(); k++, y += high()) {
            if (y > v.getHeight() || y + high() < 0) continue;
            JSONObject r = l.optJSONObject(k);
            if (kind == 3) {
                center(c, r.optInt("n") + " 步" + (r.optInt("e") > 0 ? "  " + r.optInt("e") + " 件事" : ""), y + 28 * u, 24, INK, false);
                center(c, Integer.parseInt(r.optString("d").substring(4)) + "月" + (r.optLong("ms") > 0 ? "  " + Log.span(r.optLong("ms")) : ""), y + 58 * u, 24, NAME, false);
                if (r.optLong("ms") > 0) bar(c, y + 70 * u, r.optLong("ms"));
                continue;
            }
            String what = r.optString("k");
            if (what.equals("h")) { center(c, "- " + Log.name(r.optString("d")) + " -", y + 52 * u, 24, INK, true); continue; }
            if (what.equals("e")) { center(c, cut(r.optString("t"), 300 * u), y + 28 * u, 24, NAME, false); center(c, "_CLEAR_", y + 58 * u, 24, NAME, false); continue; }
            boolean away = what.equals("a") || what.equals("w");
            long ms = what.equals("w") ? r.optLong("w") : away ? r.optLong("at") - r.optLong("b") : r.optLong("T") - r.optLong("w");
            String a = what.equals("w") ? "" : Log.clock(away ? r.optLong("b") : r.optLong("at")), m = ms > 0 ? Log.span(ms) : "";
            center(c, away ? "合上双目" : cut(r.optString("x"), 360 * u), y + 28 * u, 24, away ? dim : INK, false);
            center(c, a + (a.isEmpty() || m.isEmpty() ? "" : "  ") + m, y + 58 * u, 24, away ? dim : NAME, false);
            if (!away && ms > 0) bar(c, y + 70 * u, ms);
        }
        String rest = "";                                      // 合计：几步几件事一行，共多久一行，合上双目多久一行
        for (String x : t) {
            if (!x.startsWith("共") && !x.startsWith("合上")) { rest += (rest.isEmpty() ? "" : "  ") + x; continue; }
            if (!rest.isEmpty()) { center(c, rest, y + 28 * u, 24, NAME, false); rest = ""; y += 30 * u; }
            center(c, x, y + 28 * u, 24, x.startsWith("合上") ? dim : NAME, false);
            y += 30 * u;
        }
        if (!rest.isEmpty()) center(c, rest, y + 28 * u, 24, NAME, false);
    }

    private final Path path = new Path();
    private void flower(Canvas c, float x, float y, float q, int color, boolean glow) {
        path.reset();
        String[] f = Screen.FLOWER;
        for (int j = 0; j < f.length; j++) for (int i = 0; i < f[j].length(); i++) if (f[j].charAt(i) == '#') path.addRect(x + i * q, y + j * q, x + (i + 1) * q, y + (j + 1) * q, Path.Direction.CW);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        if (glow) p.setShadowLayer(v.getWidth() * .025f, 0, 0, GLOW); else p.clearShadowLayer();
        c.drawPath(path, p);
        p.clearShadowLayer();
    }

    private void center(Canvas c, String t, float base, float size, int color, boolean glow) { put(c, t, (v.getWidth() - wide(t, size)) / 2, base, size, color, glow); }

    private String cut(String t, float room) {
        if (wide(t, 24) <= room) return t;
        while (t.length() > 1 && wide(t + "…", 24) > room) t = t.substring(0, t.length() - 1);
        return t + "…";
    }
}
