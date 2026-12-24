package px.terminal;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 任务表，存在手表上，iPhone 和 Mac 显示的是它的副本。
 * 排第一的任务是正在做的；每个任务是 {id, title, who, steps:[{s, x, m}], i}：
 *   s 步骤编号，x 正文，m 大约几分钟，i 正在做第几步（从 0 数）。
 */
final class Tasks {
    private static final int MAX_NUDGE = 3;                   // 同一步最多提醒几次

    static JSONArray all(Store st) {
        try { return new JSONArray(st.p.getString("tasks", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static boolean paused(Store st) { return st.p.getBoolean("paused", false); }

    /** 正在做的任务；没有就返回 null */
    static JSONObject head(Store st) { return all(st).optJSONObject(0); }

    /** 正在做的那一步；没有任务或暂停时返回 null */
    static JSONObject step(Store st) { return paused(st) ? null : stepOf(head(st)); }

    private static JSONObject stepOf(JSONObject t) { return t == null ? null : t.optJSONArray("steps").optJSONObject(t.optInt("i")); }

    private static void save(Store st, JSONArray a) {
        st.p.edit().putString("tasks", a.toString()).putInt("rev", st.p.getInt("rev", 0) + 1).apply();
        plan(st);
    }

    private static String id() { return UUID.randomUUID().toString().substring(0, 8); }

    private static String cut(String s, int n) { s = s.trim().replace('\n', ' '); return s.length() > n ? s.substring(0, n) : s; }

    private static JSONArray clean(JSONArray in, int max) throws Exception {
        JSONArray out = new JSONArray();
        for (int k = 0; k < in.length() && out.length() < max; k++) {
            JSONObject o = in.getJSONObject(k);
            String x = cut(o.optString("x"), 60);
            if (!x.isEmpty()) out.put(new JSONObject().put("s", id()).put("x", x).put("m", Math.max(1, Math.min(30, o.optInt("m", 5)))));
        }
        return out;
    }

    /** 把 LLM 拆好的任务排到最后 */
    static synchronized void add(Store st, JSONArray raw) throws Exception {
        JSONArray a = all(st);
        for (int k = 0; k < raw.length() && k < 5; k++) {
            JSONObject o = raw.getJSONObject(k);
            JSONArray steps = clean(o.getJSONArray("steps"), 10);
            if (steps.length() == 0) continue;
            a.put(new JSONObject().put("id", id()).put("title", cut(o.optString("title", "未命名"), 24))
                .put("who", cut(o.optString("who", "受令者"), 10)).put("steps", steps).put("i", 0));
        }
        save(st, a);
    }

    /** 完成编号是 s 的这一步。s 不是正在做的那一步时不动，返回 false（例如 iPhone 和手表先后都点了已执行）。 */
    static synchronized boolean done(Store st, String s) {
        try {
            JSONArray a = all(st);
            JSONObject t = a.optJSONObject(0), now = stepOf(t);
            if (now == null || !now.optString("s").equals(s)) return false;
            if (t.optInt("i") + 1 < t.getJSONArray("steps").length()) t.put("i", t.optInt("i") + 1);
            else { a.remove(0); st.push("", "致... " + t.optString("who") + "，“" + t.optString("title") + "”已执行。此乃指令之意。"); st.log("已执行：" + t.optString("title")); }
            save(st, a);
            return true;
        } catch (Exception e) { return false; }
    }

    /** 用更小的几步换掉编号是 s 的这一步 */
    static synchronized void replace(Store st, String s, JSONArray raw) throws Exception {
        JSONArray a = all(st), small = clean(raw, 4), steps = new JSONArray();
        JSONObject t = a.optJSONObject(0), now = stepOf(t);
        if (now == null || !now.optString("s").equals(s) || small.length() == 0) return;
        JSONArray old = t.getJSONArray("steps");
        for (int k = 0; k < old.length(); k++) {
            if (k != t.optInt("i")) steps.put(old.get(k));
            else for (int j = 0; j < small.length(); j++) steps.put(small.get(j));
        }
        t.put("steps", steps);
        st.log("做不动，换成了更小的几步：“" + now.optString("x") + "”（" + t.optString("title") + "）");
        save(st, a);
    }

    /** 把这个任务挪到第一个 */
    static synchronized void first(Store st, String id) { move(st, id, true); }
    static synchronized void remove(Store st, String id) { move(st, id, false); }

    private static void move(Store st, String id, boolean keep) {
        JSONArray a = all(st), b = new JSONArray();
        JSONObject hit = null;
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k).optString("id").equals(id)) hit = a.optJSONObject(k);
        if (hit == null) return;
        if (keep) b.put(hit);
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k) != hit && !a.optJSONObject(k).optString("id").equals(id)) b.put(a.optJSONObject(k));
        save(st, b);
    }

    static synchronized void pause(Store st, boolean v) {
        st.p.edit().putBoolean("paused", v).apply();
        save(st, all(st));
    }

    // ---- 提醒：看过这一步之后，过了它大约要的时间还没点已执行，就再震一次 ----

    static boolean opened(Store st, JSONObject step) { return step != null && step.optString("s").equals(st.p.getString("opened", "")); }

    /** 手表上点开了这一步，从现在开始算时间 */
    static void open(Store st, JSONObject step) {
        if (opened(st, step)) return;
        st.p.edit().putString("opened", step.optString("s")).apply();
        plan(st);
    }

    /** 重新定下一次提醒的时间：点开过的，按它的分钟数；没点开的，5 分钟后 */
    private static void plan(Store st) {
        JSONObject s = step(st);
        long at = s == null ? 0 : System.currentTimeMillis() + 60000L * (opened(st, s) ? s.optInt("m", 5) : 5);
        st.p.edit().putLong("nudgeAt", at).putInt("nudges", 0).apply();
    }

    static long nudgeAt(Store st) { return st.p.getLong("nudgeAt", 0); }

    /** 到提醒时间了吗。是：记一次，并定好下一次；提醒满 3 次后不再提醒，等他自己回来。 */
    static boolean nudge(Store st) {
        JSONObject s = step(st);
        long at = nudgeAt(st), now = System.currentTimeMillis();
        if (s == null || at == 0 || now < at - 3000) return false;
        int n = st.p.getInt("nudges", 0) + 1;
        st.p.edit().putInt("nudges", n).putLong("nudgeAt", n >= MAX_NUDGE ? 0 : now + 60000L * Math.max(5, s.optInt("m", 5))).apply();
        return true;
    }

    /** 分成几份发给 iPhone 和 Mac：中转站一条消息最多 4096 字节，加密后会变长，所以每份正文不超过 2700 字节 */
    static List<JSONArray> parts(Store st) {
        List<JSONArray> out = new ArrayList<>();
        JSONArray a = all(st), cur = new JSONArray();
        int size = 0;
        for (int k = 0; k < a.length(); k++) {
            int n = a.optJSONObject(k).toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (cur.length() > 0 && size + n > 2700) { out.add(cur); cur = new JSONArray(); size = 0; }
            cur.put(a.optJSONObject(k));
            size += n;
        }
        out.add(cur);
        return out;
    }
}
