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
            File t = new File(st.logs, day + ".tmp");
            Files.write(t.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            t.renameTo(file(st, day));
            dirty.add(day);
        } catch (Exception ignored) { }
    }

    /** 有记录的日子，从早到晚 */
    static List<String> days(Store st) {
        List<String> l = new ArrayList<>();
        String[] f = st.logs.list();
        if (f != null) for (String x : f) if (x.endsWith(".json")) l.add(x.substring(0, x.length() - 5));
        Collections.sort(l);
        return l;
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
