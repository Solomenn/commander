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
 *   s 步骤编号，x 正文，m 大约几分钟，d 做完了，i 正在做第几步（从 0 数）。步骤的先后从不变动，先做后面的一步时只是 i 指过去。
 *   以前拆小过的，拆出来的小步还带着 p、px：原来那一步的编号和正文。算进度时，同一个 p 的几小步合起来算 1 步。
 */
final class Tasks {

    // ---- 固定的任务：带 e。做完不消失，步骤全部重置后放进 rest，排在列表最下面；点“重来”回到最前面，从第一步再做 ----

    /** 做完的固定任务 */
    static JSONArray rest(Store st) { try { return new JSONArray(st.p.getString("rest", "[]")); } catch (Exception e) { return new JSONArray(); } }
    private static void rest(Store st, JSONArray r) { st.p.edit().putString("rest", r.toString()).apply(); }

    /** 从 a 里取出编号是 id 的任务；没有就返回 null */
    private static JSONObject take(JSONArray a, String id) {
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k).optString("id").equals(id)) return (JSONObject) a.remove(k);
        return null;
    }

    private static JSONObject again(JSONObject t) throws Exception {
        JSONArray l = t.getJSONArray("steps");
        for (int k = 0; k < l.length(); k++) l.getJSONObject(k).remove("d");
        t.remove("did");
        return t.put("i", 0);
    }

    /** 固定，或取消固定 */
    static synchronized void pin(Store st, String id, boolean v) throws Exception {
        JSONArray a = all(st);
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.getJSONObject(k);
            if (t.optString("id").equals(id)) keep(t, v, -1);
        }
        JSONArray r = rest(st);
        for (int k = 0; k < r.length(); k++) if (r.getJSONObject(k).optString("id").equals(id)) { keep(r.getJSONObject(k), v, -1); if (!v) a.put(r.remove(k)); break; }
        rest(st, r);
        save(st, a);
    }

    // ---- 固定时间的任务：带 c（几点，从 0 点起的分钟数）和 due（下一次到点的时刻）。没到点时放在 rest，到点自己回来 ----
    // 和“固定”二选一。did 是最近一次点开或做完一步的时刻，到点时据此判断手上是不是正在做别的。

    /** 固定和固定时间只留一个；v 是固定，c 是几点，-1 表示没有 */
    private static void keep(JSONObject t, boolean v, int c) throws Exception {
        t.remove("e"); t.remove("c"); t.remove("due");
        if (v) t.put("e", 1);
        if (c >= 0) t.put("c", c).put("due", next(c, System.currentTimeMillis()));
    }

    /** after 以后第一次到 c 点是什么时刻 */
    private static long next(int c, long after) {
        java.util.Calendar d = java.util.Calendar.getInstance();
        d.setTimeInMillis(after);
        d.set(java.util.Calendar.HOUR_OF_DAY, c / 60); d.set(java.util.Calendar.MINUTE, c % 60); d.set(java.util.Calendar.SECOND, 0); d.set(java.util.Calendar.MILLISECOND, 0);
        if (d.getTimeInMillis() <= after) d.add(java.util.Calendar.DATE, 1);
        return d.getTimeInMillis();
    }

    /** LLM 写的 time，例如 "7:30"，换成从 0 点起的分钟数；没写或认不出来就是 -1 */
    private static int minutes(JSONObject o) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*(\\d{1,2})[:：](\\d{1,2})\\s*").matcher(o.optString("time"));
        if (!m.matches()) return -1;
        int h = Integer.parseInt(m.group(1)), n = Integer.parseInt(m.group(2));
        return h > 23 || n > 59 ? -1 : h * 60 + n;
    }

    static String clock(int c) { return c / 60 + (c % 60 < 10 ? ":0" : ":") + c % 60; }

    /** 定在每天 c 点；c 是 -1 就取消。还没动手的先放到下面，等到点 */
    static void clock(Store st, String id, int c) throws Exception { clock(st, id, c, false); }
    /** 正在做的留着，做完这遍再等到点；wait 是刚纺织出来的，直接去等 */
    private static synchronized void clock(Store st, String id, int c, boolean wait) throws Exception {
        JSONArray a = all(st), r = rest(st);
        JSONObject t = null;
        for (int k = 0; k < r.length(); k++) if (r.getJSONObject(k).optString("id").equals(id)) { t = r.getJSONObject(k); keep(t, false, c); if (c < 0) a.put(r.remove(k)); break; }      // 只是换个时间：排第几不变
        for (int k = 0; t == null && k < a.length(); k++) {
            if (!a.getJSONObject(k).optString("id").equals(id)) continue;
            t = a.getJSONObject(k);
            keep(t, false, c);
            if (c >= 0 && (wait || k > 0) && !t.has("did") && count(marks(t)) == 0) { a.remove(k); r.put(t); }
            break;
        }
        rest(st, r);
        save(st, a);
    }

    /** 编号是 id 的任务，两张表里都找；没有就返回 null */
    static JSONObject find(Store st, String id) {
        JSONObject t = take(all(st), id);
        return t != null ? t : take(rest(st), id);
    }

    /** 把 LLM 给的改动 o 用到任务上。was 是 LLM 看到的那一份，步骤编号按它算 */
    static synchronized void tune(Store st, JSONObject was, JSONObject o) throws Exception {
        String id = was.optString("id");
        JSONArray a = all(st), r = rest(st), old = was.getJSONArray("steps");
        int at = -1;
        JSONObject t = null;
        for (int k = 0; k < r.length(); k++) if (r.getJSONObject(k).optString("id").equals(id)) t = r.getJSONObject(k);
        for (int k = 0; k < a.length(); k++) if (a.getJSONObject(k).optString("id").equals(id)) { t = a.getJSONObject(k); at = k; }
        if (t == null) throw new Exception("这个任务已经不在了。");
        String before = t.toString();
        if (!o.optString("title").trim().isEmpty()) t.put("title", cut(o.optString("title"), 24));
        JSONArray raw = o.optJSONArray("steps");
        if (raw != null && raw.length() > 0) {
            JSONArray cur = t.getJSONArray("steps"), l = new JSONArray();
            boolean same = cur.length() == old.length();
            for (int k = 0; same && k < cur.length(); k++) same = cur.getJSONObject(k).optString("s").equals(old.getJSONObject(k).optString("s"));
            if (!same) throw new Exception("步骤刚刚变过，再说一次。");
            String now = stepOf(t) == null ? "" : stepOf(t).optString("s");
            java.util.Set<Integer> used = new java.util.HashSet<>();
            java.util.Set<String> fresh = new java.util.HashSet<>();
            for (int j = 0; j < raw.length(); j++) {
                JSONObject q = raw.getJSONObject(j);
                if (!q.has("k")) { JSONArray n = clean(new JSONArray().put(q), 100); for (int k = 0; k < n.length(); k++) { l.put(n.get(k)); fresh.add(n.getJSONObject(k).optString("s")); } continue; }
                int from = q.optInt("k"), to = Math.min(cur.length(), q.optInt("to", from));
                for (int k = Math.max(1, from); k <= to; k++) {
                    if (!used.add(k)) continue;
                    JSONObject x = cur.getJSONObject(k - 1);
                    if (from == to && !q.optString("x").trim().isEmpty()) x.put("x", cut(q.optString("x"), 60));
                    if (q.has("m")) x.put("m", Math.max(1, Math.min(180, q.optInt("m", 5))));
                    l.put(x);
                }
            }
            while (l.length() > 120) l.remove(l.length() - 1);
            int i = -1, first = -1;
            for (int k = 0; k < l.length(); k++) { if (!l.getJSONObject(k).optBoolean("d") && first < 0) first = k; if (l.getJSONObject(k).optString("s").equals(now)) i = k; }
            if (first < 0) throw new Exception("这样改就没有要做的步骤了。");
            if (i < 0) i = first;                              // 现在这一步删掉了：做第一个没做的
            while (i > 0 && fresh.contains(l.getJSONObject(i - 1).optString("s"))) i--;      // 紧挨着加在现在这一步前面的，先做
            t.put("steps", l).put("i", i);
        }
        st.p.edit().putString("tuned", before).putInt("tunedAt", at).apply();
        rest(st, r);
        save(st, a);
        if (o.has("time") && !o.isNull("time")) {
            int c = minutes(o);
            if (c >= 0 || t.has("c")) clock(st, id, c);
        }
        if (o.has("keep") && o.optBoolean("keep") != t.has("e")) pin(st, id, o.optBoolean("keep"));
    }

    /** 撤回微调：换回改之前的那一份，放回原来的位置 */
    /** iPhone 或 Mac 自己问完 LLM，把任务放进来。l 里每个：t 任务，r 放到下面等着，x 换掉哪个旧的；tuned 是微调，做到哪一步按现在的算。和网页的 OPS.put 一样 */
    static synchronized void put(Store st, JSONArray l, boolean tuned) throws Exception {
        for (int j = 0; j < l.length(); j++) {
            JSONObject e = l.getJSONObject(j), t = new JSONObject(e.getJSONObject("t").toString()), old = null;
            String x = e.optString("x"), id = x.isEmpty() ? t.optString("id") : x;
            JSONArray a = all(st), r = rest(st);
            int i = -1, z = -1;
            for (int k = 0; k < a.length(); k++) if (a.getJSONObject(k).optString("id").equals(id)) { i = k; old = a.getJSONObject(k); }
            for (int k = 0; k < r.length(); k++) if (r.getJSONObject(k).optString("id").equals(id)) { z = k; old = old == null ? r.getJSONObject(k) : old; }
            if (tuned && old == null) continue;
            if (old != null && x.isEmpty()) {
                JSONArray n = t.getJSONArray("steps"), o = old.getJSONArray("steps");
                int first = -1;
                for (int k = 0; k < n.length(); k++) {
                    JSONObject s = n.getJSONObject(k);
                    for (int m = 0; m < o.length(); m++) if (o.getJSONObject(m).optString("s").equals(s.optString("s"))) { if (o.getJSONObject(m).optBoolean("d")) s.put("d", true); else s.remove("d"); }
                    if (first < 0 && !s.optBoolean("d")) first = k;
                }
                if (first < 0) continue;
                if (old.has("did")) t.put("did", old.get("did"));
                if (n.getJSONObject(t.optInt("i")).optBoolean("d")) t.put("i", first);
            }
            if (tuned) st.p.edit().putString("tuned", old.toString()).putInt("tunedAt", i).apply();
            if (i >= 0) a.remove(i);
            if (z >= 0) r.remove(z);
            if (e.has("r")) r = into(r, z, t); else a = into(a, i, t);
            rest(st, r);
            save(st, a);
        }
    }
    /** 把 t 放到第 k 个；k 是 -1 就放最后 */
    private static JSONArray into(JSONArray a, int k, JSONObject t) {
        JSONArray n = new JSONArray();
        for (int j = 0; j < a.length(); j++) { if (j == k) n.put(t); n.put(a.opt(j)); }
        if (k < 0 || k >= a.length()) n.put(t);
        return n;
    }

    static synchronized void untune(Store st, String id) throws Exception {
        String g = st.p.getString("tuned", "");
        if (g.isEmpty() || !new JSONObject(g).optString("id").equals(id)) return;
        JSONArray a = all(st), r = rest(st), b = new JSONArray();
        take(a, id); take(r, id);
        int at = Math.min(st.p.getInt("tunedAt", 0), a.length());
        if (at < 0) r.put(new JSONObject(g));
        for (int k = 0; k <= a.length(); k++) { if (k == at) b.put(new JSONObject(g)); if (k < a.length()) b.put(a.get(k)); }
        st.p.edit().remove("tuned").apply();
        rest(st, r);
        save(st, b);
    }

    /** 最早一个到点的时刻；没有就是 0 */
    static long ringAt(Store st) {
        long at = 0;
        for (JSONArray l : new JSONArray[]{all(st), rest(st)}) for (int k = 0; k < l.length(); k++) { long d = l.optJSONObject(k).optLong("due"); if (d > 0 && (at == 0 || d < at)) at = d; }
        return at;
    }

    /** 到点的任务回到最前面，从第一步做起；半小时内还在做别的，就排在它后面。0 没有到点的；1 有；2 有，而且排到了最前面 */
    static synchronized int ring(Store st) {
        long now = System.currentTimeMillis(), at = ringAt(st);
        if (at == 0 || at > now) return 0;
        try {
            JSONArray a = all(st), r = rest(st);
            List<JSONObject> l = new ArrayList<>(), hit = new ArrayList<>();
            for (int k = 0; k < a.length(); k++) l.add(a.getJSONObject(k));
            for (int k = r.length() - 1; k >= 0; k--) if (r.getJSONObject(k).optLong("due", now + 1) <= now) hit.add((JSONObject) r.remove(k));
            for (JSONObject t : l) if (t.optLong("due", now + 1) <= now) hit.add(t);
            hit.sort((x, y) -> Long.compare(x.optLong("due"), y.optLong("due")));
            for (JSONObject t : hit) {
                t.put("due", next(t.optInt("c"), now));
                again(t);
                l.remove(t);
                l.add(!paused(st) && !l.isEmpty() && now - l.get(0).optLong("did") < 1800000L ? 1 : 0, t);
            }
            rest(st, r);
            st.p.edit().putString("opened", "").putBoolean("paused", false).apply();       // 又是一条新指令，要重新点开；合着双目也睁开
            save(st, new JSONArray(l));
            return hit.contains(l.get(0)) ? 2 : 1;
        } catch (Exception e) { return 0; }
    }

    /** 取消完成：去掉划线，这个任务回到这一步，任务的顺序不动。做完的固定任务先回到要做的里面，排在最后，别的步骤还是做完的 */
    static synchronized void back(Store st, String id, String s) throws Exception {
        JSONArray a = all(st), r = rest(st);
        JSONObject z = take(r, id);
        if (z != null) {
            JSONArray l = z.getJSONArray("steps");
            boolean in = false;
            for (int j = 0; j < l.length(); j++) if (l.getJSONObject(j).optString("s").equals(s)) in = true;
            if (!in) return;
            for (int j = 0; j < l.length(); j++) l.getJSONObject(j).put("d", true);
            rest(st, r);
            a.put(z);
        }
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.getJSONObject(k);
            JSONArray l = t.getJSONArray("steps");
            for (int j = 0; t.optString("id").equals(id) && j < l.length(); j++) {
                JSONObject x = l.getJSONObject(j);
                if (!x.optString("s").equals(s) || !x.optBoolean("d")) continue;
                x.remove("d");
                t.put("i", j);
                Log.undo(st, s);
                grace(st, -1);
                save(st, a);
                return;
            }
        }
    }

    /** 完成 id 里的 s 这一步，任务的顺序不动。返回 true：整个任务都做完了 */
    static synchronized boolean tick(Store st, String id, String s) throws Exception {
        JSONArray a = all(st);
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.getJSONObject(k), now = stepOf(t);
            if (!t.optString("id").equals(id)) continue;
            JSONArray l = t.getJSONArray("steps");
            int at = -1, left = 0;
            for (int j = 0; j < l.length(); j++) { if (l.getJSONObject(j).optString("s").equals(s)) at = j; else if (!l.getJSONObject(j).optBoolean("d")) left++; }
            if (at < 0 || l.getJSONObject(at).optBoolean("d")) return false;
            if (left == 0) {
                boolean paused = paused(st);
                go(st, id, s);
                done(st, s);
                if (paused) pause(st, true);
                return true;
            }
            String next = now.optString("s");
            if (at == t.optInt("i")) { l.getJSONObject(at).put("d", true); next = l.getJSONObject(next(t)).optString("s"); l.getJSONObject(at).remove("d"); }
            seat(st, id, next, k, s);
            return false;
        }
        return false;
    }

    /** 任务排第几、做到哪一步。撤回“换一步”、完成不是正在做的一步时用：s 是要做到的那一步；d 是要算做完的那一步，没有就是空的。任务不在了就不动，返回 false */
    static synchronized boolean seat(Store st, String id, String s, int to, String d) throws Exception {
        JSONArray a = all(st), b = new JSONArray();
        JSONObject t = take(a, id);
        if (t == null) return false;
        JSONArray l = t.getJSONArray("steps");
        for (int j = 0; j < l.length(); j++) if (l.getJSONObject(j).optString("s").equals(s) && !l.getJSONObject(j).optBoolean("d")) t.put("i", j);
        for (int j = 0; !d.isEmpty() && j < l.length(); j++) {
            JSONObject x = l.getJSONObject(j);
            if (x.optString("s").equals(d) && !x.optBoolean("d") && j != t.optInt("i")) { x.put("d", true); Log.done(st, t, x, false); grace(st, 1); }
        }
        int at = Math.max(0, Math.min(to, a.length()));
        for (int k = 0; k <= a.length(); k++) { if (k == at) b.put(t); if (k < a.length()) b.put(a.get(k)); }
        save(st, b);
        return true;
    }

    /** 撤回“重来”：放回做完的那些里 */
    static synchronized void nap(Store st, String id) throws Exception {
        JSONArray a = all(st);
        JSONObject t = take(a, id);
        if (t == null) return;
        rest(st, rest(st).put(again(t)));
        save(st, a);
    }

    static JSONArray all(Store st) {
        try {
            JSONArray a = new JSONArray(st.p.getString("tasks", "[]"));
            for (int k = 0; k < a.length(); k++) {            // 旧版存的任务没有 d：i 前面的都算做完
                JSONObject t = a.getJSONObject(k);
                JSONArray l = t.getJSONArray("steps");
                for (int j = 0; j < l.length(); j++) {        // 旧版把序号写死了：第8份：做完第7题 → 做完第8题
                    String x = l.getJSONObject(j).optString("x");
                    if (x.startsWith("第")) l.getJSONObject(j).put("x", x.replaceFirst("^第(\\d+)份：(.*?)第\\s*\\d+", "$2第$1"));
                }
                if (t.has("v")) continue;
                for (int j = 0; j < t.optInt("i"); j++) t.getJSONArray("steps").getJSONObject(j).put("d", true);
                t.put("v", 2);
            }
            return a;
        } catch (Exception e) { return new JSONArray(); }
    }

    static boolean paused(Store st) { return st.p.getBoolean("paused", false); }

    /** 正在做的任务；没有就返回 null */
    static JSONObject head(Store st) { return all(st).optJSONObject(0); }

    /** 正在做的那一步；没有任务或暂停时返回 null */
    static JSONObject step(Store st) { return paused(st) ? null : stepOf(head(st)); }

    private static JSONObject stepOf(JSONObject t) { return t == null ? null : t.optJSONArray("steps").optJSONObject(t.optInt("i")); }

    // ---- 加护：做完一步加 1 层，最多 9 层；倒计时走完还没做完，减 1 层，重新倒计时，直到 0 层。暂停时不计时；每天零点从 0 开始 ----

    private static String today() { return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA).format(new java.util.Date()); }

    static JSONObject fate(Store st) throws Exception {
        return new JSONObject().put("g", st.p.getInt("fg", 0)).put("day", st.p.getString("fday", ""))
            .put("step", st.p.getString("fstep", "")).put("r", round(st))
            .put("hs", st.p.getString("fhs", "")).put("hu", st.p.getLong("fhu", 0));
    }

    private static void grace(Store st, int by) { st.p.edit().putInt("fg", Math.max(0, Math.min(9, st.p.getInt("fg", 0) + by))).apply(); }

    /** 换了一步，或到了新的一天：从现在重新倒计时。合上双目时记下是哪一步（fhs）、已经用了多少毫秒（fhu），睁开时还是这一步，就接着走 */
    private static boolean track(Store st) {
        JSONObject on = stepOf(head(st));
        Log.track(st, on == null ? "" : on.optString("s"), paused(st));
        JSONObject s = step(st);
        String now = s == null ? "" : s.optString("s"), day = today();
        boolean fresh = !day.equals(st.p.getString("fday", ""));
        if (!fresh && now.equals(st.p.getString("fstep", ""))) return false;
        JSONObject at = stepOf(head(st));
        long t = System.currentTimeMillis(), used = Math.max(0, t - round(st));
        String was = st.p.getString("fstep", "");
        android.content.SharedPreferences.Editor e = st.p.edit().putString("fday", day).putString("fstep", now)
            .putLong("fr", !now.isEmpty() && now.equals(st.p.getString("fhs", "")) ? t - st.p.getLong("fhu", 0) : t);
        if (!now.isEmpty()) e.putString("fhs", "");
        else if (paused(st) && at != null && !was.isEmpty() && was.equals(at.optString("s"))) e.putString("fhs", was).putLong("fhu", used);
        if (fresh) e.putInt("fg", 0);
        e.apply();
        return true;
    }

    /** 这一轮倒计时从什么时候开始 */
    private static long round(Store st) { return st.p.getLong("fr", 0); }

    /** 现在这一步给多少毫秒 */
    private static long span(Store st) { JSONObject s = step(st); return 60000L * Math.max(1, s == null ? 5 : s.optInt("m", 5)); }

    /** 这一轮倒计时什么时候走完；没有步骤就是 0 */
    static long lateAt(Store st) { return step(st) == null ? 0 : round(st) + span(st); }

    /** 下一次要减加护的时刻；没有步骤，或加护已经是 0，就是 0 */
    static long dueAt(Store st) { return st.p.getInt("fg", 0) > 0 ? lateAt(st) : 0; }

    /** 改一步的时间；只有数字不同的其他步也跟着改，例如第 7 题改成 20 分钟，后面几题也是 */
    static synchronized void time(Store st, String id, String s, int m) throws Exception {
        JSONArray a = all(st);
        for (int k = 0; k < a.length(); k++) {
            if (!a.getJSONObject(k).optString("id").equals(id)) continue;
            JSONArray l = a.getJSONObject(k).getJSONArray("steps");
            String like = null;
            for (int j = 0; j < l.length(); j++) if (l.getJSONObject(j).optString("s").equals(s)) like = l.getJSONObject(j).optString("x").replaceAll("\\d+", "");
            for (int j = 0; j < l.length(); j++) if (!l.getJSONObject(j).has("d") && l.getJSONObject(j).optString("x").replaceAll("\\d+", "").equals(like)) l.getJSONObject(j).put("m", Math.max(1, Math.min(180, m)));
        }
        save(st, a);
        if (!s.equals(st.p.getString("fstep", ""))) return;
        if (st.p.getLong("nudgeAt", 0) > 0 && lateAt(st) > System.currentTimeMillis()) st.p.edit().putLong("nudgeAt", lateAt(st)).apply();
    }

    /** 倒计时走完就减 1 层加护，重新倒计时，再走完再减，直到加护为 0。0 什么都没变；1 换了一步或换了一天；2 减了加护。变了就换版本号，关着的页面下次打开也能收到 */
    static synchronized int late(Store st) {
        int hit = track(st) ? 1 : 0;
        while (dueAt(st) > 0 && System.currentTimeMillis() >= dueAt(st) - 1000) { st.p.edit().putLong("fr", lateAt(st)).apply(); grace(st, -1); hit = 2; }
        if (hit > 0) st.p.edit().putInt("rev", st.p.getInt("rev", 0) + 1).apply();
        return hit;
    }

    private static void save(Store st, JSONArray a) {
        st.p.edit().putString("tasks", a.toString()).putInt("rev", st.p.getInt("rev", 0) + 1).apply();
        track(st);
        plan(st);
    }

    private static String id() { return UUID.randomUUID().toString().substring(0, 8); }

    private static String cut(String s, int n) { s = s.trim().replace('\n', ' '); return s.length() > n ? s.substring(0, n) : s; }

    private static JSONArray clean(JSONArray in, int max) throws Exception {
        JSONArray out = new JSONArray();
        for (int k = 0; k < in.length() && out.length() < max; k++) {
            JSONObject o = in.getJSONObject(k);
            String x = o.optString("x");
            boolean many = o.has("from") && o.has("to");              // 带范围的一条，例如 做完第{n}题，1 到 20：展开成 20 步
            int a = many ? o.optInt("from") : 0, b = many ? o.optInt("to") : 0;
            if (many) x = slot(x, o.optInt("from"));
            for (int n = a; n <= b && out.length() < max; n++) {
                String y = cut(many ? x.replace("{n}", "" + n) : x, 60);
                if (!y.isEmpty()) out.put(new JSONObject().put("s", id()).put("x", y).put("m", Math.max(1, Math.min(90, o.optInt("m", 5)))));
            }
        }
        return out;
    }

    /** 把 LLM 拆好的任务排到最后。say 是他写的话，答过提问的带着问和答：跟着任务一起存，微调时发给 LLM */
    static synchronized void add(Store st, JSONArray raw, String say) throws Exception {
        String words = say.replaceFirst("\n粗细：[粗中细]", "").trim();
        JSONArray a = all(st);
        java.util.Map<String, Integer> times = new java.util.LinkedHashMap<>();
        java.util.Set<String> fresh = new java.util.HashSet<>();      // 新拆出来的
        for (int k = 0; k < raw.length() && k < 5; k++) {
            JSONObject o = raw.getJSONObject(k);
            JSONArray steps = o.has("steps") ? clean(o.getJSONArray("steps"), 100) : new JSONArray(), r = rest(st);
            JSONObject old = null;                            // 任务表里已经有的同一件事
            int in = -1, wait = -1;                           // 它在 a 里排第几；不在 a 里时，在 rest 里排第几
            String same = o.optString("same").trim();
            for (int j = 0; !same.isEmpty() && old == null && j < a.length(); j++) if (a.getJSONObject(j).optString("title").equals(same)) { old = a.getJSONObject(j); in = j; }
            for (int j = 0; !same.isEmpty() && old == null && j < r.length(); j++) if (r.getJSONObject(j).optString("title").equals(same)) { old = r.getJSONObject(j); wait = j; }
            if (steps.length() == 0) {                        // 没有步骤：只是给已经有的事定时间
                if (old != null && minutes(o) >= 0) times.put(old.optString("id"), minutes(o));
                continue;
            }
            String id = id();
            fresh.add(id);
            if (minutes(o) >= 0) times.put(id, minutes(o));     // 他说了每天几点：放到下面，等到点
            JSONObject t = new JSONObject().put("id", id).put("title", cut(o.optString("title", "未命名"), 24))
                .put("who", cut(o.optString("who", "受令者"), 10)).put("steps", steps).put("i", 0).put("v", 2).put("w", words);
            if (old == null) { a.put(t); continue; }
            for (String f : new String[]{"e", "c", "due"}) if (old.has(f)) t.put(f, old.get(f));       // 换掉旧的：原来的固定、固定时间留着
            if (in >= 0) a.put(in, t);
            else if (t.has("c")) rest(st, r.put(wait, t));    // 还在等着到点的，接着等
            else { r.remove(wait); rest(st, r); a.put(t); }
        }
        save(st, a);
        for (java.util.Map.Entry<String, Integer> e : times.entrySet()) clock(st, e.getKey(), e.getValue(), fresh.contains(e.getKey()));
    }

    /** 完成编号是 s 的这一步。s 不是正在做的那一步时不动，返回 false（例如 iPhone 和手表先后都点了 CLEAR ）。 */
    static synchronized boolean done(Store st, String s) {
        try {
            JSONArray a = all(st);
            JSONObject t = a.optJSONObject(0), now = stepOf(t);
            if (now == null || !now.optString("s").equals(s)) return false;
            String was = t.toString();
            now.put("d", true);
            Log.done(st, t, now, next(t) < 0);
            t.put("did", System.currentTimeMillis());
            track(st);
            grace(st, 1);
            int next = next(t);
            if (next >= 0) t.put("i", next);
            else { a.remove(0); gone(st, was, 0, true); st.push("", "致... “" + t.optString("title") + "”已执行。此乃指令之意。"); if (t.has("e") || t.has("c")) rest(st, rest(st).put(again(t)));
                if (t.has("c") && t.optLong("due") - System.currentTimeMillis() < 6 * 3600000L) { JSONArray r = rest(st); JSONObject z = r.getJSONObject(r.length() - 1); rest(st, r.put(r.length() - 1, z.put("due", next(z.optInt("c"), z.optLong("due"))))); } }   // 提前做完了，今天这个点就不再来
            save(st, a);
            return true;
        } catch (Exception e) { return false; }
    }

    /** 做完一步后做哪一步：先做完同一步拆出来的其他小步，再接着往后做，后面都做完了才回头补前面没做的；都做完了是 -1 */
    private static int next(JSONObject t) {
        JSONArray s = t.optJSONArray("steps");
        String g = group(s.optJSONObject(t.optInt("i")));
        for (int k = 0; k < s.length(); k++) if (!s.optJSONObject(k).optBoolean("d") && group(s.optJSONObject(k)).equals(g)) return k;
        for (int k = t.optInt("i") + 1; k < s.length(); k++) if (!s.optJSONObject(k).optBoolean("d")) return k;
        for (int k = 0; k < s.length(); k++) if (!s.optJSONObject(k).optBoolean("d")) return k;
        return -1;
    }

    /** 记住刚做完或刚废止的任务，撤回时放回原来的位置。记最近 10 个：网页撤回这一个以前，手表上可能又做完或废止了另一个。at 是原来排第几，done 是做完的 */
    private static void gone(Store st, String task, int at, boolean done) {
        try {
            JSONObject t = new JSONObject(task);
            JSONArray l = goners(st);
            forget(l, t.optString("id"));
            l.put(new JSONObject().put("t", t).put("at", at).put("done", done));
            while (l.length() > 10) l.remove(0);
            st.p.edit().putString("goners", l.toString()).remove("gone").apply();
        } catch (Exception ignored) { }
    }
    private static JSONArray goners(Store st) { try { return new JSONArray(st.p.getString("goners", "[]")); } catch (Exception e) { return new JSONArray(); } }
    /** 从 l 里取出编号是 id 的那一个；没有就返回 null */
    private static JSONObject forget(JSONArray l, String id) {
        for (int k = 0; k < l.length(); k++) if (l.optJSONObject(k).optJSONObject("t").optString("id").equals(id)) return (JSONObject) l.remove(k);
        return null;
    }

    /** 撤回：把刚做完或刚废止的任务放回去，自动记的那一行经过也去掉 */
    static synchronized void undo(Store st, String id) throws Exception {
        JSONArray l = goners(st);
        JSONObject g = forget(l, id);
        if (g == null || take(all(st), id) != null) return;   // 没记着；或已经在任务里了，例如固定的任务又重来了
        JSONObject t = g.getJSONObject("t");
        JSONArray a = all(st), b = new JSONArray(), r = rest(st);
        take(r, id);
        int at = Math.min(g.optInt("at"), a.length());
        if (at < 0) r.put(t);                                 // 本来就在做完的那些里
        rest(st, r);
        for (int k = 0; k <= a.length(); k++) { if (k == at) b.put(t); if (k < a.length()) b.put(a.get(k)); }
        if (g.optBoolean("done")) { Log.undo(st, stepOf(t).optString("s")); grace(st, -1); }
        st.p.edit().putString("goners", l.toString()).apply();
        st.unsay();
        save(st, b);
    }

    /** 不要拆小拆出来的几小步了，并回原来的一步。p 是原来那一步的编号 */
    static synchronized void join(Store st, String id, String p) throws Exception {
        JSONArray a = all(st);
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.getJSONObject(k), one = null;
            if (!t.optString("id").equals(id)) continue;
            JSONArray old = t.getJSONArray("steps"), steps = new JSONArray();
            for (int j = 0; j < old.length(); j++) {
                JSONObject x = old.getJSONObject(j);
                if (!x.optString("p").equals(p)) { steps.put(x); continue; }
                if (one == null) { steps.put(one = new JSONObject().put("s", p).put("x", x.optString("px")).put("m", 0)); t.put("i", steps.length() - 1); }
                one.put("m", x.optInt("pm", one.optInt("m") + x.optInt("m")));
            }
            if (one == null) return;
            t.put("steps", steps);
            save(st, a);
            first(st, id);
            return;
        }
    }

    /** 把这个任务挪到第一个 */
    static synchronized void first(Store st, String id) { st.p.edit().putBoolean("paused", false).apply(); move(st, id, true); }
    static synchronized void remove(Store st, String id) {
        JSONArray a = all(st);
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.optJSONObject(k);
            if (!t.optString("id").equals(id)) continue;
            gone(st, t.toString(), k, false);
        }
        JSONArray r = rest(st);
        JSONObject z = take(r, id);
        if (z != null) { gone(st, z.toString(), -1, false); rest(st, r); save(st, a); return; }
        move(st, id, false);
    }

    /** 改做编号是 s 的那一步，任务也挪到第一个。这一步做过的话变回没做，用来退回点错的 CLEAR */
    static synchronized void go(Store st, String id, String s) throws Exception {
        JSONArray a = all(st), r = rest(st);
        JSONObject z = take(r, id);
        if (z != null) { a.put(z); rest(st, r); st.p.edit().putString("opened", "").apply(); }             // 做完的固定任务，重来
        for (int k = 0; k < a.length(); k++) {
            JSONObject t = a.getJSONObject(k);
            if (!t.optString("id").equals(id)) continue;
            JSONArray l = t.getJSONArray("steps");
            for (int j = 0; j < l.length(); j++) if (l.getJSONObject(j).optString("s").equals(s)) { if (l.getJSONObject(j).remove("d") != null) { Log.undo(st, s); grace(st, -1); } t.put("i", j); }
            save(st, a);
            first(st, id);
            return;
        }
    }

    private static String group(JSONObject x) { return x.optString("p", x.optString("s")); }

    /** 每一步的样子：0 没做，1 做完，2 正在做；拆出来的几小步合起来算 1 步 */
    static int[] marks(JSONObject t) {
        JSONArray s = t.optJSONArray("steps");
        java.util.LinkedHashMap<String, Integer> g = new java.util.LinkedHashMap<>();
        for (int k = 0; k < s.length(); k++) {
            JSONObject x = s.optJSONObject(k);
            int v = k == t.optInt("i") ? 2 : x.optBoolean("d") ? 1 : 0, was = g.getOrDefault(group(x), v);
            g.put(group(x), v == 2 || was == 2 ? 2 : Math.min(v, was));
        }
        int[] r = new int[g.size()];
        int n = 0;
        for (int v : g.values()) r[n++] = v;
        return r;
    }

    /** 带范围的一条里，序号该写在哪儿。模型常忘了写 {n}，写成第一份的号码：做完第7题 → 做完第{n}题。和 try.js 的 slot 一样 */
    static String slot(String x, int from) {
        x = x.replaceAll("[{｛]\\s*\\w+\\s*[}｝]", "{n}");
        if (x.contains("{n}")) return x;
        for (String r : new String[]{"第\\s*\\d+\\s*(?:到|至|-|~|～|—)+\\s*第?\\s*\\d+", "第\\s*(?:\\d+|[nNxX])(?!\\d)", "(?<!\\d)" + from + "(?!\\d)"})
            if (java.util.regex.Pattern.compile(r).matcher(x).find()) return x.replaceFirst(r, r.startsWith("第") ? "第{n}" : "{n}");
        return x.replaceAll("[。.]?\\s*$", "") + "，第{n}份。";
    }

    /** 现在这步是第几步，从 1 数 */
    static int at(int[] marks) { for (int k = 0; k < marks.length; k++) if (marks[k] == 2) return k + 1; return 1; }

    /** 做完了几步 */
    static int count(int[] marks) { int n = 0; for (int v : marks) if (v == 1) n++; return n; }

    /** 把这个任务排到第 to 个（从 0 数）。最前面因此换了任务就返回 true，暂停也随之结束 */
    static synchronized boolean place(Store st, String id, int to) {
        JSONArray a = all(st);
        List<Object> l = new ArrayList<>();
        Object hit = null;
        for (int k = 0; k < a.length(); k++) { if (a.optJSONObject(k).optString("id").equals(id)) hit = a.opt(k); else l.add(a.opt(k)); }
        if (hit == null) return false;
        l.add(Math.max(0, Math.min(to, l.size())), hit);
        boolean head = l.get(0) != a.opt(0);
        if (head) st.p.edit().putBoolean("paused", false).apply();
        save(st, new JSONArray(l));
        return head;
    }

    private static void move(Store st, String id, boolean keep) {
        JSONArray a = all(st), b = new JSONArray();
        JSONObject hit = null;
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k).optString("id").equals(id)) hit = a.optJSONObject(k);
        if (hit == null) return;
        if (keep) b.put(hit);
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k) != hit && !a.optJSONObject(k).optString("id").equals(id)) b.put(a.optJSONObject(k));
        save(st, b);
    }

    static synchronized void set(Store st, String k, int v) {
        st.p.edit().putInt("set_" + k, v).apply();
        save(st, all(st));
    }

    static synchronized void pause(Store st, boolean v) {
        st.p.edit().putBoolean("paused", v).apply();
        save(st, all(st));
        if (!v && nudgeAt(st) > 0 && opened(st, step(st)) && lateAt(st) > System.currentTimeMillis()) st.p.edit().putLong("nudgeAt", lateAt(st)).apply();      // 提醒也按剩下的时间
    }

    // ---- 提醒：看过这一步之后，过了它大约要的时间还没点 CLEAR ，就再震一次 ----

    static boolean opened(Store st, JSONObject step) { return step != null && step.optString("s").equals(st.p.getString("opened", "")); }

    /** 手表上点开了这一步，从现在开始算时间 */
    static void open(Store st, JSONObject step) {
        if (opened(st, step)) return;
        st.p.edit().putString("opened", step.optString("s")).apply();
        JSONArray a = all(st);
        try { if (a.length() > 0) { a.getJSONObject(0).put("did", System.currentTimeMillis()); save(st, a); } } catch (Exception ignored) { }
        plan(st);
    }

    /** 重新定下一次提醒的时间：点开过的，按它的分钟数；没点开的，5 分钟后 */
    private static void plan(Store st) {
        JSONObject s = step(st);
        long at = s == null || st.set("nud") == 0 ? 0 : System.currentTimeMillis() + 60000L * (opened(st, s) ? s.optInt("m", 5) : 5);
        st.p.edit().putLong("nudgeAt", at).putInt("nudges", 0).apply();
    }

    static long nudgeAt(Store st) { return st.p.getLong("nudgeAt", 0); }

    /** 到提醒时间了吗。是：记一次，并定好下一次；提醒满 3 次后不再提醒，等他自己回来。 */
    static boolean nudge(Store st) {
        JSONObject s = step(st);
        long at = nudgeAt(st), now = System.currentTimeMillis();
        if (s == null || at == 0 || now < at - 3000) return false;
        int n = st.p.getInt("nudges", 0) + 1;
        st.p.edit().putInt("nudges", n).putLong("nudgeAt", n >= st.set("nud") ? 0 : now + 60000L * Math.max(5, s.optInt("m", 5))).apply();
        return true;
    }

    /** 发给 iPhone 和 Mac 的任务表：压缩后切成几份，每份加密后不超过中转站一条消息的 4096 字节 */
    static List<String> parts(Store st) throws Exception {
        JSONArray r = rest(st);
        return zip(r.length() == 0 ? all(st).toString() : new JSONObject().put("a", all(st)).put("rest", r).toString());
    }

    static List<String> zip(String x) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream d = new java.util.zip.DeflaterOutputStream(o)) { d.write(x.getBytes(StandardCharsets.UTF_8)); }
        String z = android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP);
        List<String> out = new ArrayList<>();
        for (int k = 0; k < z.length(); k += 2700) out.add(z.substring(k, Math.min(z.length(), k + 2700)));
        return out;
    }
}
