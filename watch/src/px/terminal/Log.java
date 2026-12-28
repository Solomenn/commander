package px.terminal;

import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 每天做完的步骤，一天存一个文件（log/20261228.json）：{l: 一行行的记录, sum: LLM 写的总结}。
 * 做完一步是一行：n 这一行的编号，s 步骤编号，t 任务名，x 步骤，at 几点做完，T 从出现到做完一共多少毫秒，w 其中合上双目了多少毫秒，m 估的分钟数，e 整个任务做完了。
 * 合上双目是一行：k 是 "a"，b 从什么时候，at 到什么时候。
 */
final class Log {
    /** iPhone 或 Mac 上点的时刻。手表后来才收到时，按点的那一刻记 */
    static final ThreadLocal<Long> AT = new ThreadLocal<>();
    /** 改过、还没发给 iPhone 和 Mac 的那几天 */
    static final Set<String> dirty = Collections.synchronizedSet(new TreeSet<>());

    /** 存过几次。手表的页面看它变没变，决定要不要重新算 */
    static volatile int stamp;

    static long now() { Long t = AT.get(); return t == null ? System.currentTimeMillis() : t; }
    static String date(long t) { return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date(t)); }
    static String clock(long t) { return new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(t)); }
    /** 毫秒 → 38分、1小时52分；不到 1 分钟算 1 分钟 */
    static String span(long ms) { long m = Math.max(1, Math.round(ms / 60000.0)); return m < 60 ? m + "分" : m / 60 + "小时" + (m % 60 == 0 ? "" : m % 60 + "分"); }

    private static File file(Store st, String day) { return new File(st.logs, day + ".json"); }

    static synchronized JSONObject day(Store st, String day) {
        try { return new JSONObject(new String(Files.readAllBytes(file(st, day).toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { try { return new JSONObject().put("l", new JSONArray()).put("sum", ""); } catch (JSONException x) { return new JSONObject(); } }
    }

    static synchronized void save(Store st, String day, JSONObject o) {
        try {
            st.logs.mkdirs();
            if (o.optJSONArray("l") == null || o.optJSONArray("l").length() == 0) { file(st, day).delete(); dirty.add(day); stamp++; return; }   // 都取消了，这天就没有记录
            File t = new File(st.logs, day + ".tmp");
            Files.write(t.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            t.renameTo(file(st, day));
            dirty.add(day);
            stamp++;
        } catch (Exception ignored) { }
    }

    /** 有记录的日子，从早到晚 */
    static List<String> days(Store st) {
        List<String> l = new ArrayList<>();
        String[] f = st.logs.list();
        if (f != null) for (String x : f) if (x.matches("\\d{8}\\.json")) l.add(x.substring(0, x.length() - 5));
        Collections.sort(l);
        return l;
    }

    // ---- 周、月、年 ----

    /** day 那天所在的周、月、年的编号；kind 是 W、M、Y，D 就是那天自己。一周从周一开始 */
    static String key(char kind, String day) {
        if (kind == 'D') return day;
        if (kind != 'W') return kind + day.substring(0, kind == 'M' ? 6 : 4);
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(day.substring(0, 4)), Integer.parseInt(day.substring(4, 6)) - 1, Integer.parseInt(day.substring(6)));
        c.add(Calendar.DATE, -(c.get(Calendar.DAY_OF_WEEK) + 5) % 7);
        return "W" + date(c.getTimeInMillis());
    }

    /** 一周、一月、一年：r 从早到晚，周和月一项是一天，d 哪天，l 那天的记录；年一项是一个月，d 哪月，n 几步，e 做完几件事，ms 用了多少毫秒。tot 是整段的合计 */
    static JSONObject range(Store st, String key) {
        JSONObject o = new JSONObject();
        try {
            char kind = key.charAt(0);
            JSONArray r = new JSONArray(), all = new JSONArray();
            JSONObject now = null;
            for (String x : days(st)) {
                if (!key(kind, x).equals(key)) continue;
                JSONObject d = day(st, x);
                if (total(d).isEmpty()) continue;
                JSONArray l = d.getJSONArray("l");
                if (kind != 'Y') r.put(new JSONObject().put("d", x).put("l", l));
                else if (now == null || !now.optString("d").equals(x.substring(0, 6))) r.put(now = new JSONObject().put("d", x.substring(0, 6)).put("n", 0).put("e", 0).put("ms", 0));
                for (int k = 0; k < l.length(); k++) {
                    JSONObject q = l.getJSONObject(k);
                    all.put(q);
                    if (kind == 'Y' && !q.optString("k").equals("a")) now.put("n", now.optInt("n") + 1).put("e", now.optInt("e") + q.optInt("e")).put("ms", now.optLong("ms") + q.optLong("T") - q.optLong("w"));
                }
            }
            o.put("r", r).put("tot", total(new JSONObject().put("l", all)));
        } catch (Exception ignored) { }
        return o;
    }

    /** 那天从 0 点起，t 是第几个小时，例如 9.5 是 9 点半 */
    private static float hour(long t) { Calendar c = Calendar.getInstance(); c.setTimeInMillis(t); return c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f + c.get(Calendar.SECOND) / 3600f; }

    /** 时间线：一天的记录 → 一段一段的 {从几点, 到几点, 1 在做 或 0 合上双目}。只存了几点做完、用了多久，所以从做完的时刻往前推，遇到合上双目就跳过去 */
    static List<float[]> line(JSONArray l) {
        List<float[]> out = new ArrayList<>();
        List<long[]> shut = new ArrayList<>();
        for (int k = 0; l != null && k < l.length(); k++) if (l.optJSONObject(k).optString("k").equals("a")) shut.add(0, new long[]{l.optJSONObject(k).optLong("b"), l.optJSONObject(k).optLong("at")});
        for (int k = 0; l != null && k < l.length(); k++) {
            JSONObject r = l.optJSONObject(k);
            long at = r.optLong("at"), w = r.has("o") ? 0 : r.optLong("w"), left = r.optLong("T") - r.optLong("w"), to = at - w;
            if (r.optString("k").equals("a")) { seg(out, r.optLong("b"), at, at, 0); continue; }
            if (w > 0) seg(out, to, at, at, 0);
            for (long[] a : shut) {
                if (a[1] > to) continue;
                if (left <= to - a[1]) break;
                seg(out, a[1], to, at, 1);
                left -= to - a[1];
                to = a[0];
            }
            if (left > 0) seg(out, to - left, to, at, 1);
        }
        out.sort((a, b) -> Float.compare(a[2], b[2]));         // 在做的画在上面
        return out;
    }
    /** 前一天的那部分不画 */
    private static void seg(List<float[]> out, long a, long b, long at, int on) {
        String day = date(at);
        if (b <= a || !date(b).equals(day)) return;
        out.add(new float[]{date(a).equals(day) ? hour(a) : 0, hour(b), on});
    }

    /** 20261228 → 12月28日，202612 → 12月 */
    static String name(String d) { return Integer.parseInt(d.substring(4, 6)) + "月" + (d.length() > 6 ? Integer.parseInt(d.substring(6)) + "日" : ""); }
    /** 编号 → 屏上的名字：12月28日 - 1月3日、2026年12月、2026年 */
    static String title(String key) {
        char k = key.charAt(0);
        if (k == 'Y') return key.substring(1) + "年";
        if (k == 'M') return key.substring(1, 5) + "年" + Integer.parseInt(key.substring(5)) + "月";
        if (k != 'W') return name(key);
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(key.substring(1, 5)), Integer.parseInt(key.substring(5, 7)) - 1, Integer.parseInt(key.substring(7)) + 6);
        return name(key.substring(1)) + " - " + name(date(c.getTimeInMillis()));
    }

    // ---- 计时：ls 屏上是哪一步，lb 从什么时候出现，lw 其中合上双目多少毫秒，lp 从什么时候合上双目（0 是睁着），lu 换走的步骤各用了多少毫秒 ----

    private static JSONObject used(Store st) { try { return new JSONObject(st.p.getString("lu", "{}")); } catch (Exception e) { return new JSONObject(); } }

    /** 现在屏上的这一步，到 t 为止用了多少毫秒，不算合上双目 */
    private static long spent(Store st, long t) {
        long p = st.p.getLong("lp", 0);
        return Math.max(0, (p > 0 ? p : t) - st.p.getLong("lb", t) - st.p.getLong("lw", 0));
    }

    /** 换了一步，或合上、睁开双目时调用。step 是第一个任务做到的那一步，没有任务是空的 */
    static synchronized void track(Store st, String step, boolean paused) {
        try {
            long t = now(), p = st.p.getLong("lp", 0);
            String was = st.p.getString("ls", "");
            if (paused && p == 0) st.p.edit().putLong("lp", t).apply();
            if (!paused && p > 0) {
                st.p.edit().putLong("lp", 0).putLong("lw", st.p.getLong("lw", 0) + Math.max(0, t - p)).apply();
                if (t - p >= 60000 && !was.isEmpty() && date(p).equals(date(t))) {                 // 跨过零点的是睡觉，不记
                    JSONObject d = day(st, date(t));
                    d.getJSONArray("l").put(new JSONObject().put("k", "a").put("b", p).put("at", t));
                    save(st, date(t), d);
                }
            }
            if (step.equals(was)) return;
            JSONObject u = used(st);
            if (!was.isEmpty()) { while (u.length() > 200) u.remove(u.keys().next()); u.put(was, u.optLong(was) + spent(st, t)); }
            st.p.edit().putString("lu", u.toString()).putString("ls", step).putLong("lb", t).putLong("lw", 0).putLong("lp", paused ? t : 0).apply();
        } catch (Exception ignored) { }
    }

    /** 做完了任务 t 的 x 这一步。end：整个任务都做完了 */
    static synchronized void done(Store st, JSONObject t, JSONObject x, boolean end) {
        try {
            long now = now();
            String s = x.optString("s"), day = date(now);
            JSONObject u = used(st);
            boolean here = s.equals(st.p.getString("ls", ""));
            long all = u.optLong(s) + (here ? spent(st, now) : 0), away = Math.max(0, all - Math.max(30, 3 * x.optInt("m", 5)) * 60000L);
            u.remove(s);
            st.p.edit().putString("lu", u.toString()).apply();
            if (here) st.p.edit().putString("ls", "").putLong("lp", 0).apply();
            JSONObject d = day(st, day), r = new JSONObject().put("n", UUID.randomUUID().toString().substring(0, 8)).put("s", s).put("t", t.optString("title")).put("x", x.optString("x"))
                .put("at", now).put("T", all).put("w", away).put("m", x.optInt("m", 5));
            if (end) r.put("e", 1);
            if (away > 0 && !date(now - all).equals(day)) r.put("o", 1);                            // 隔了夜：多出来的不当成合上双目
            d.getJSONArray("l").put(r);
            save(st, day, d);
        } catch (Exception ignored) { }
    }

    /** 取消完成：去掉那一行，用过的时间留着，再做完时接着算，所以只剩最后一次完成的那一行 */
    static synchronized void undo(Store st, String s) {
        try {
            long ms = drop(st, s, now());
            if (ms < 0) return;
            JSONObject u = used(st);
            st.p.edit().putString("lu", u.put(s, u.optLong(s) + ms).toString()).apply();
        } catch (Exception ignored) { }
    }

    /** 去掉这一步今天的那一行，返回它用了多少毫秒；没有就看昨天的，还没有返回 -1。固定任务每天是同样的步骤，再往前的不动 */
    private static long drop(Store st, String s, long t) throws Exception {
        for (long back = 0; back < 2; back++) {
            String day = date(t - back * 86400000L);
            JSONObject d = day(st, day);
            JSONArray l = d.getJSONArray("l");
            for (int k = l.length() - 1; k >= 0; k--) {
                JSONObject r = l.getJSONObject(k);
                if (!r.optString("s").equals(s) || back > 0 && t - r.optLong("at") > 6 * 3600000L) continue;
                l.remove(k);
                save(st, day, d);
                return Math.max(0, r.optLong("T") - r.optLong("w"));
            }
        }
        return -1;
    }

    /** 把 day 那天编号是 n 的一行改成用了 m 分钟，少掉的算合上双目 */
    static synchronized void set(Store st, String day, String n, int m) {
        try {
            JSONObject d = day(st, day);
            JSONArray l = d.getJSONArray("l");
            for (int k = 0; k < l.length(); k++) if (l.getJSONObject(k).optString("n").equals(n)) l.getJSONObject(k).put("w", Math.max(0, l.getJSONObject(k).optLong("T") - Math.max(1, m) * 60000L)).remove("o");
            save(st, day, d);
        } catch (Exception ignored) { }
    }

    /** 合计：做完几步、几件事、一共多久、合上双目多久 */
    static String total(JSONObject d) {
        JSONArray l = d.optJSONArray("l");
        int n = 0, e = 0;
        long all = 0, away = 0;
        for (int k = 0; l != null && k < l.length(); k++) {
            JSONObject r = l.optJSONObject(k);
            if (r.optString("k").equals("a")) { away += r.optLong("at") - r.optLong("b"); continue; }
            n++;
            e += r.optInt("e");
            all += r.optLong("T") - r.optLong("w");
            if (!r.has("o")) away += r.optLong("w");
        }
        return n == 0 ? "" : "做完 " + n + " 步" + (e > 0 ? "，" + e + " 件事" : "") + (all > 0 ? "，共 " + span(all) : "") + (away > 0 ? "，合上双目 " + span(away) : "");
    }

    /** 发给 LLM 写总结的那一段 */
    static String tell(String day, JSONObject d) throws Exception {
        StringBuilder b = new StringBuilder("日期：" + new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(new SimpleDateFormat("yyyyMMdd", Locale.CHINA).parse(day)) + "\n合计：" + total(d) + "\n记录：\n");
        JSONArray l = d.getJSONArray("l");
        for (int k = 0; k < l.length(); k++) {
            JSONObject r = l.getJSONObject(k);
            if (r.optString("k").equals("a")) { b.append(clock(r.optLong("b"))).append(" 合上双目 ").append(span(r.optLong("at") - r.optLong("b"))).append('\n'); continue; }
            long ms = r.optLong("T") - r.optLong("w");
            b.append(clock(r.optLong("at"))).append(' ').append(r.optString("t")).append("：").append(r.optString("x")).append(ms > 0 ? "用了" + span(ms) + "，" : "").append("估 ").append(r.optInt("m")).append(" 分钟").append(r.has("e") ? "，这件事做完了" : "").append('\n');
        }
        return b.toString();
    }

    /** 最近一个过去了的日子，有记录、还没写总结；没有就是 null */
    static String unsummed(Store st) {
        String today = date(System.currentTimeMillis()), last = null;
        for (String x : days(st)) if (x.compareTo(today) < 0) last = x;
        if (last == null) return null;
        JSONObject d = day(st, last);
        return d.optString("sum").isEmpty() && !total(d).isEmpty() ? last : null;
    }
}
