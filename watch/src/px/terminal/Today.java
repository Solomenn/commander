package px.terminal;

import android.graphics.*;
import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** 设置右边的一页：和接收指令的画面一样，一朵花，下面是今天做完的，新的在上面。每天的和总结在 iPhone、Mac 上看 */
final class Today extends Page {
    private JSONObject d = new JSONObject();

    Today(Screen v, Store st, Typeface pixel) { super(v, st, pixel); }

    /** 新的在上面；一步里合上双目过的，下面另有一行合上双目；整件事做完，先是这件事的名字和 _CLEAR_ */
    private JSONArray rows() {
        JSONArray l = d.optJSONArray("l"), a = new JSONArray();
        try {
            for (int k = l == null ? -1 : l.length() - 1; k >= 0; k--) {
                JSONObject r = l.getJSONObject(k);
                if (r.has("e")) a.put(new JSONObject().put("k", "e").put("t", r.optString("t")));
                a.put(r);
                if (r.optLong("w") > 0 && !r.has("o")) a.put(new JSONObject().put("k", "w").put("w", r.optLong("w")));
            }
        } catch (JSONException ignored) { }
        return a;
    }
    private float high() { return 92 * unit(); }
    @Override float top() { return Math.round(v.getHeight() * .56f); }
    @Override float total() { return rows().length() * high() + 70 * unit(); }
    @Override void press(float x, float y) { }
    @Override void release() { v.invalidate(); }
    @Override void tap(float x, float y) { }

    @Override void draw(Canvas c) {
        d = Log.day(st, Log.date(System.currentTimeMillis()));
        JSONArray l = rows();
        int dim = 0xFF2F5F6B;
        float u = unit(), y = top() - scroll;
        String[] t = Log.total(d).split("，");
        boolean none = t[0].isEmpty();
        flower(c, (v.getWidth() - 108 * u) / 2, y - 192 * u, 4 * u, none ? 0xFF2B5964 : INK, !none);
        center(c, "- " + new SimpleDateFormat("M月d日", Locale.CHINA).format(new Date()) + " -", y - 48 * u, 24, none ? NAME : INK, !none);
        if (none) return;
        for (int k = 0; k < l.length(); k++, y += high()) {
            if (y > v.getHeight() || y + high() < 0) continue;
            JSONObject r = l.optJSONObject(k);
            String kind = r.optString("k");
            if (kind.equals("e")) { center(c, cut(r.optString("t"), 300 * u), y + 28 * u, 24, NAME, false); center(c, "_CLEAR_", y + 58 * u, 24, NAME, false); continue; }
            boolean away = kind.equals("a") || kind.equals("w");
            long ms = kind.equals("w") ? r.optLong("w") : away ? r.optLong("at") - r.optLong("b") : r.optLong("T") - r.optLong("w");
            String a = kind.equals("w") ? "" : Log.clock(away ? r.optLong("b") : r.optLong("at")), m = ms > 0 ? Log.span(ms) : "";
            center(c, away ? "合上双目" : cut(r.optString("x"), 360 * u), y + 28 * u, 24, away ? dim : INK, false);
            center(c, a + (a.isEmpty() || m.isEmpty() ? "" : "  ") + m, y + 58 * u, 24, away ? dim : NAME, false);
        }
        String rest = "", shut = "";
        for (String x : t) if (x.startsWith("合上")) shut = x; else rest += (rest.isEmpty() ? "" : "  ") + x;
        center(c, cut(rest, 350 * u), y + 28 * u, 24, NAME, false);
        center(c, shut, y + 58 * u, 24, dim, false);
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
