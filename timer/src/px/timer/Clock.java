package px.timer;

import android.content.*;

/**
 * 三种计时，各走各的，存在手表上。k：0 倒计时，1 正计时，2 番茄钟；3 是固定那一页，它自己不走，点了哪个就交给倒计时去走。
 * 存的是几点几分到头（正计时是从几点几分开始），不是一秒一秒数，所以熄屏、退出、重启都不会不准。
 */
final class Clock {
    static final int IDLE = 0, RUN = 1, PAUSE = 2, OVER = 3;       // OVER：倒计时走完了；番茄钟休息完，等着开始下一个
    static final int SILENT = 0, SHORT = 1, LONG = 2;              // 到点怎么震：不震、震一下（专注完了，休息已经开始）、一直震到点一下屏幕

    static java.util.function.LongSupplier now = System::currentTimeMillis;      // 现在几点；测试时换成能快进的
    private final SharedPreferences p;
    private final Log log;
    Clock(Context c) { p = c.getSharedPreferences("t", 0); log = new Log(c); for (int k = 0; k < 4; k += 3) if (pick(k, 0) == 0 && pick(k, 1) == 0) p.edit().putInt("n" + k + 1, 5).commit(); }

    /** 设置里选的。vib 震动：0 关 1 轻 2 重；snd 声音：0 关 1 开；lit 开着时屏幕常亮：0 关 1 开；long 第四个专注后面休息几分钟 */
    int set(String x) { return p.getInt("set_" + x, x.equals("vib") ? 2 : x.equals("lit") ? 1 : x.equals("long") ? 15 : 0); }
    void set(String x, int v) { p.edit().putInt("set_" + x, v).commit(); }

    int state(int k) { return p.getInt("s" + k, IDLE); }
    private long at(int k) { return p.getLong("at" + k, 0); }      // 走着：几点到头（正计时：从几点开始）。停着：还剩多少（正计时：走了多少）毫秒
    private void set(int k, int s, long at) { p.edit().putInt("s" + k, s).putLong("at" + k, at).commit(); }

    // ---- 记录：走着的一段一段先攒在 g0、g1、g2 里，做完或终止时写进 Log ----
    private org.json.JSONArray runs(int k) { try { return new org.json.JSONArray(p.getString("g" + k, "[]")); } catch (org.json.JSONException e) { return new org.json.JSONArray(); } }
    /** 开始走，或合上双目后接着走 */
    private void from(int k, long t) { p.edit().putString("g" + k, runs(k).put(new org.json.JSONArray().put(t)).toString()).commit(); }
    /** 停下来了：给最后一段写上到几点 */
    private void to(int k, long t) {
        org.json.JSONArray g = runs(k), a = g.optJSONArray(g.length() - 1);
        if (a == null || a.length() != 1) return;
        a.put(t);
        p.edit().putString("g" + k, g.toString()).putLong("idle", t).commit();       // idle：最后一次停下来是几点
    }
    /** 这一次完了：写进记录。cut 是被终止的；番茄钟的休息不记 */
    private void note(int k, long t, boolean cut) {
        to(k, t);
        org.json.JSONArray g = runs(k), a = g.optJSONArray(g.length() - 1);
        if (a != null && !(k == 2 && rest())) log.add(k == 0 ? name().isEmpty() ? "倒计时" : name() : k == 1 ? "正计时" : "专注", g, a.optLong(1), cut);
        p.edit().remove("g" + k).commit();
    }

    static final int LAYER = 5 * 60000, MOST = 9;                 // 专注多久多一层花瓣，合上双目多久掉一层；最多几层

    /** 现在有几层花瓣。从今天零点起按先后算：专注每满 5 分钟多一层，最多 9 层；有合着双目的，而且三种计时没有一个在走，每满 5 分钟掉一层，一直掉到 0 层。
     *  番茄钟的休息不算专注；几样同时走，重叠的只算一次 */
    int layers(long now) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
        long end = c.getTimeInMillis(), have = 0;                 // end：算到几点了；have：攒了多少毫秒，5 分钟是一层
        java.util.List<long[]> l = new java.util.ArrayList<>();
        org.json.JSONArray d = log.read(Log.day(now)), g = lost();
        for (int j = 0; j < d.length(); j++) part(l, d.optJSONObject(j).optJSONArray("g"), now);
        for (int k = 0; k < 3; k++) if ((state(k) == RUN || state(k) == PAUSE) && !(k == 2 && rest())) part(l, runs(k), k != 1 && state(k) == RUN ? Math.min(now, at(k)) : now);
        l.sort((a, b) -> Long.compare(a[0], b[0]));
        java.util.List<Long> drop = new java.util.ArrayList<>();
        for (int j = 0; j < g.length(); j++) if (g.optLong(j) >= end) drop.add(g.optLong(j));
        for (long t : late(now)) if (t >= end && !drop.contains(t)) drop.add(t);
        java.util.Collections.sort(drop);
        int n = 0;
        for (long[] x : l) {
            long a = Math.max(end, x[0]), b = x[1];
            for (; n < drop.size() && drop.get(n) <= Math.max(a, b); n++) {
                long t = drop.get(n);
                if (t > a) { have = Math.min(MOST * LAYER, have + t - a); a = t; }
                have = Math.max(0, have - LAYER);
            }
            if (b > a) have = Math.min(MOST * LAYER, have + b - a);
            end = Math.max(end, Math.max(a, b));
        }
        for (; n < drop.size(); n++) have = Math.max(0, have - LAYER);
        return (int) (have / LAYER);
    }
    /** 有合着双目的，没有一个在走：从最后一次停下来算起，每满 5 分钟的那些时刻。最多 9 个，再多也已经是 0 层了 */
    private java.util.List<Long> late(long now) {
        java.util.List<Long> l = new java.util.ArrayList<>();
        boolean shut = false;
        for (int k = 0; k < 3; k++) { if (state(k) == RUN) return l; shut |= state(k) == PAUSE; }
        if (shut) for (long t = p.getLong("idle", 0) + LAYER; t <= now && l.size() < MOST; t += LAYER) l.add(t);
        return l;
    }
    /** 掉过层的那些时刻 */
    private org.json.JSONArray lost() { try { return new org.json.JSONArray(p.getString("lost", "[]")); } catch (org.json.JSONException e) { return new org.json.JSONArray(); } }
    /** 开始、接着走、终止以前：把掉层的那些时刻记下来。记过的不重记，两天以前的扔掉 */
    private void lose(long now) {
        java.util.List<Long> l = late(now);
        if (l.isEmpty()) return;
        org.json.JSONArray n = new org.json.JSONArray(), g = lost();
        for (int j = 0; j < g.length(); j++) if (now - g.optLong(j) < 172800000L && !l.contains(g.optLong(j))) n.put(g.optLong(j));
        for (long t : l) n.put(t);
        p.edit().putString("lost", n.toString()).commit();
    }
    /** 把 g 里的一段一段放进 l；还在走的那一段算到 now */
    private static void part(java.util.List<long[]> l, org.json.JSONArray g, long now) {
        for (int i = 0; g != null && i < g.length(); i++) { org.json.JSONArray a = g.optJSONArray(i); l.add(new long[]{a.optLong(0), a.optLong(1, now)}); }
    }

    // ---- 选好的长短：倒计时是分、秒，番茄钟是专注几分、休息几分 ----
    private static final int[][] FIRST = {{5, 0}, null, {25, 5}, {10, 0}}, STEP = {{1, 5}, null, {5, 1}, {1, 5}}, LOW = {{0, 0}, null, {5, 1}, {0, 0}}, HIGH = {{180, 55}, null, {90, 30}, {180, 55}};
    int pick(int k, int col) { return p.getInt("n" + k + col, FIRST[k][col]); }
    /** 往下数第 d 格是多少；没有这一格就返回 -1。秒转着圈选；0 分时没有 0 秒，最短 5 秒 */
    int near(int k, int col, int d) {
        int v = pick(k, col) + d * STEP[k][col];
        if (k != 2 && col == 1 && pick(k, 0) == 0) return (Math.floorMod(pick(k, 1) / 5 - 1 + d, 11) + 1) * 5;
        if (k != 2 && col == 1) return Math.floorMod(v, 60);
        return v < LOW[k][col] || v > HIGH[k][col] ? -1 : v;
    }
    boolean move(int k, int col, int d) {
        int v = near(k, col, d);
        if (v < 0 || v == pick(k, col)) return false;
        SharedPreferences.Editor e = p.edit().putInt("n" + k + col, v);
        if (k != 2 && col == 0 && v == 0 && pick(k, 1) == 0) e.putInt("n" + k + 1, 5).putBoolean("five" + k, true);      // 选到 0 分 0 秒：秒先变成 5；没碰过秒又转回 1 分，秒也回到 0
        else if (p.getBoolean("five" + k, false)) { if (col == 0) e.putInt("n" + k + 1, 0); e.putBoolean("five" + k, false); }
        e.commit();
        return true;
    }

    // ---- 番茄钟 ----
    boolean rest() { return p.getBoolean("rest", false); }
    int round() { return p.getInt("round", 0); }                  // 这一轮四个里的第几个，从 0 数
    /** 现在这一段多长：第四个专注后面的休息用设置里的长休息，不会比平时的休息短 */
    long whole(int k) {
        if (k == 0 && p.getLong("len", 0) > 0) return p.getLong("len", 0);
        if (k != 2) return (pick(k, 0) * 60 + pick(k, 1)) * 1000L;
        return (!rest() ? pick(2, 0) : round() == 3 ? Math.max(set("long"), pick(2, 1)) : pick(2, 1)) * 60000L;
    }

    /** 屏上写的毫秒数：倒计时和番茄钟是还剩多少，正计时是走了多少 */
    long show(int k, long now) {
        int s = state(k);
        if (s == RUN) return Math.max(0, k == 1 ? now - at(k) : at(k) - now);
        if (s == PAUSE) return at(k);
        return k == 1 || k == 0 && s == OVER ? 0 : whole(k);
    }

    /** 点一下：开始、暂停、接着走 */
    synchronized void tap(int k, long now) {
        int s = state(k);
        lose(now);
        if (s == RUN) { set(k, PAUSE, show(k, now)); to(k, now); }
        else if (s == PAUSE) { set(k, RUN, k == 1 ? now - at(k) : now + at(k)); from(k, now); }
        else if (k == 0 && s == OVER) clear(k);
        else if (k == 1) { set(k, RUN, now); from(k, now); }
        else if (whole(k) > 0) { set(k, RUN, now + whole(k)); from(k, now); }
    }

    /** 刚点开始，走了还不到 10 秒吗：多半是点错了。番茄钟的休息是自己开始的，不算 */
    boolean fresh(int k, long now) {
        if (state(k) != RUN || k == 2 && rest()) return false;
        long sum = 0;
        org.json.JSONArray g = runs(k);
        for (int i = 0; i < g.length(); i++) sum += g.optJSONArray(i).optLong(1, now) - g.optJSONArray(i).optLong(0);
        return sum < Log.LEAST;
    }
    /** 点错了：当作没开始过。番茄钟回到等着开始这一个，前面做完的留着 */
    synchronized void undo(int k) {
        if (k != 2 || round() == 0) { clear(k); return; }
        to(2, now.getAsLong());
        p.edit().remove("g2").commit();
        set(2, OVER, 0);
    }

    /** 不休息了：只结束这次休息，做完的几个留着，等他点一下开始下一个 */
    synchronized void skip() {
        lose(now.getAsLong());
        note(2, now.getAsLong(), true);
        p.edit().putBoolean("rest", false).putInt("round", (round() + 1) % 4).commit();
        set(2, OVER, 0);
    }

    /** 终止：回到没开始，番茄钟回到第一个 */
    synchronized void clear(int k) {
        lose(now.getAsLong());
        if (state(k) == RUN || state(k) == PAUSE) note(k, now.getAsLong(), k != 1);      // 正计时没有走完这回事，终止就是做完
        if (k == 0) p.edit().remove("name").remove("len").commit();
        if (k == 2) p.edit().putBoolean("rest", false).putInt("round", 0).commit();
        set(k, IDLE, 0);
    }

    // ---- 固定：存好名字和时长，点一下就用倒计时走，做完不消失 ----
    /** 倒计时正在走的是不是固定 */
    boolean fix() { return p.getLong("len", 0) > 0; }
    /** 倒计时正在走的固定叫什么；没起名字、不是固定，就是空的 */
    String name() { return p.getString("name", ""); }
    org.json.JSONArray fixed() { try { return new org.json.JSONArray(p.getString("fixed", "[]")); } catch (org.json.JSONException e) { return new org.json.JSONArray(); } }
    /** 存一个，时长是滚轮上选好的 */
    boolean add(String t) {
        if (whole(3) == 0) return false;
        try { p.edit().putString("fixed", fixed().put(new org.json.JSONObject().put("t", t).put("ms", whole(3))).toString()).commit(); } catch (org.json.JSONException ignored) { }
        return true;
    }
    void drop(int j) { org.json.JSONArray l = fixed(); l.remove(j); p.edit().putString("fixed", l.toString()).commit(); }
    /** 把废止的那个 o 放回第 j 个 */
    void put(int j, org.json.JSONObject o) {
        org.json.JSONArray l = fixed(), n = new org.json.JSONArray();
        for (int i = 0; i <= l.length(); i++) { if (i == Math.min(j, l.length())) n.put(o); if (i < l.length()) n.put(l.opt(i)); }
        p.edit().putString("fixed", n.toString()).commit();
    }
    /** 开始第 j 个。倒计时正走着、合着双目就不动它，返回 false；到点了的先收起来 */
    synchronized boolean start(int j, long now) {
        org.json.JSONObject o = fixed().optJSONObject(j);
        if (o == null || state(0) == RUN || state(0) == PAUSE) return false;
        lose(now);
        if (state(0) != IDLE) clear(0);
        p.edit().putString("name", o.optString("t")).putLong("len", o.optLong("ms")).commit();
        set(0, RUN, now + o.optLong("ms"));
        from(0, now);
        return true;
    }

    /** 到点了的往下走，返回该怎么震 */
    synchronized int check(long now) {
        int ring = SILENT;
        if (state(0) == RUN && now >= at(0)) { note(0, at(0), false); set(0, OVER, 0); ring = LONG; ended(0); }
        while (state(2) == RUN && now >= at(2)) {
            if (rest() || ring != LONG) ended(2);                  // 倒计时也刚到点、正一直震着：先给他看倒计时
            long end = at(2);
            note(2, end, false);
            if (!rest()) {                                         // 专注完：休息自己开始
                p.edit().putBoolean("rest", true).commit();
                set(2, RUN, end + whole(2));
                from(2, end);
                ring = Math.max(ring, SHORT);
            } else {                                               // 休息完：等他点一下，再开始下一个
                p.edit().putBoolean("rest", false).putInt("round", (round() + 1) % 4).commit();
                set(2, OVER, 0);
                ring = LONG;
            }
        }
        return ring;
    }

    /** 刚到点的是哪一种：记下来，画面看到了就翻到那一页，再改回 -1 */
    int ended() { return p.getInt("ended", -1); }
    void ended(int k) { p.edit().putInt("ended", k).commit(); }
    /** 打开画面时该看第几页。正看着的 n 在走：不动；有别的在走：看它；都没在走：正看着的合着双目或到点了就不动，不然看合着双目的那个；都没有：不动 */
    int where(int n) {
        if (n < 3 && state(n) == RUN) return n;
        for (int k : new int[]{0, 2, 1}) if (state(k) == RUN) return k;
        if (n < 3 && state(n) != IDLE) return n;
        for (int k : new int[]{0, 2, 1}) if (state(k) == PAUSE) return k;
        return n;
    }

    /** 最近一个到点的是哪一种；都没在走就是 -1 */
    int next() {
        boolean a = state(0) == RUN, b = state(2) == RUN;
        return a && (!b || at(0) <= at(2)) ? 0 : b ? 2 : -1;
    }
    long due(int k) { return at(k); }
}
