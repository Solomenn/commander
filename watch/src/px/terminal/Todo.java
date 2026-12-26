package px.terminal;

import android.graphics.*;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/**
 * 左滑出来的任务页，和网页上的任务列表一样：最上面的是正在做的任务。
 *   拖动   按着左边的横条，或在任务上按住一会儿，上下拖
 *   点任务 展开全部步骤，再点收起
 *   点一步 改做这一步，回到终端；点做过的一步，到终端上看它，任务不变；长按一步：没做完的变成完成，做完的取消完成，任务的顺序不动；点现在这一步没有反应
 *   固定   点亮后做完不消失，变暗留在最下面；点右边的“重来”，回到最前面从第一步再做
 *   固定时间   和固定二选一：点了用滚轮选几点，每天到点自己回到最前面；没到点时在最下面，右边是几点，点它就改
 *   微调   跟 LLM 说怎么改这个任务，它当场改；它回的话也在这个任务下面，点了接着说
 *   ×      废止这个任务
 *   纺织   写一件事，LLM 拆成步骤；它的提问，点一下就能答；没拆成的，点一下再纺织一次；点右边的 ×，不要这件事了
 * 换了一步或废止以后，最上面出现撤回；完成以后，出现取消完成；过了 20 秒，离开这一页或列表变了才去掉，不在眼前突然跳走。
 */
final class Todo extends Page {
    private static final int UNDO = 20000;
    private static final char TASK = 't', STEP = 's', GROUP = 'g', PIN = 'k', TUNE = 'i', KILL = 'x', BACK = 'u', FAIL = 'f', NEW = 'n', PLAN = 'p';

    private static final class Row {
        char kind;
        int task, step;
        float y, h, left;
        ArrayList<String> lines;
        String count;
        float part;                                           // 做完了几成
    }

    private interface Job { void run() throws Exception; }

    private final ArrayList<Row> rows = new ArrayList<>();
    private JSONArray all = new JSONArray();                  // 前 live 个是要做的，后面的是做完的固定任务
    private int live;
    private ArrayList<Link.Plan> plans = new ArrayList<>();
    private String made = "", open = "", fail = "";           // made：rows 是按什么情况排出来的；open：展开的是哪个任务
    private Row down;                                         // 手指按着的一行
    private boolean grip;
    private Job undo;
    private long undoAt;
    private String word = "撤回";                             // 那一行写什么：撤回，或取消完成
    private int from = -1, to;                                // 正在拖第几个任务、松手会排到第几个；-1 = 没在拖
    private float half;                                       // 拖着的那一行高的一半
    private float dragY, hold;                                // 拖着的那一行的上边；手指离这个上边多远

    Todo(Screen v, Store st, Typeface pixel) { super(v, st, pixel); }

    @Override float top() { return v.getHeight() * .17f; }
    @Override float total() { build(); return rows.isEmpty() ? 0 : rows.get(rows.size() - 1).y + rows.get(rows.size() - 1).h; }
    private float line() { return 44 * unit(); }
    private float left() { return v.getWidth() * .185f; }
    private float right() { return v.getWidth() * .86f; }

    @Override void reset() { old(); open = fail = ""; super.reset(); }

    /** 把一段字排成几行，每行不超过 w 宽 */
    private ArrayList<String> wrap(String t, float w, int most) {
        ArrayList<String> l = new ArrayList<>();
        p.setTextSize(36 * unit());
        for (int a = 0; a < t.length(); ) {
            int b = a + Math.max(1, p.breakText(t, a, t.length(), true, w, null));
            while (b < t.length() && b > a + 1 && "，。、；：！？）》”’,.;:!?)".indexOf(t.charAt(b)) >= 0) b--;
            if (l.size() == most - 1 && b < t.length()) { l.add(t.substring(a, b - 1) + "…"); break; }
            l.add(t.substring(a, b));
            a = b;
        }
        if (l.isEmpty()) l.add("");
        return l;
    }

    private Row add(char kind, int task, int step, ArrayList<String> lines, float left, float pad) {
        Row r = new Row(), z = rows.isEmpty() ? null : rows.get(rows.size() - 1);
        r.kind = kind; r.task = task; r.step = step; r.lines = lines; r.left = left;
        r.y = z == null ? 0 : z.y + z.h;
        r.h = lines.size() * line() + pad * unit();
        rows.add(r);
        return r;
    }

    private static ArrayList<String> one(String t) { ArrayList<String> l = new ArrayList<>(); l.add(t); return l; }

    /** 任务表、展开的任务、撤回变了才重排 */
    private void build() {
        String now = key();
        if (now.equals(made)) return;
        old();
        made = key();
        fill();
    }

    /** 过了 20 秒的撤回不要了 */
    private void old() { if (undo != null && SystemClock.uptimeMillis() - undoAt > UNDO) undo = null; }

    private String key() {
        return st.p.getInt("rev", 0) + "|" + open + "|" + (undo != null) + word + "|" + fail + "|" + Link.planTurn + "|" + (from >= 0) + v.getWidth();
    }

    private void fill() {
        rows.clear();
        all = Tasks.all(st);
        live = all.length();
        JSONArray z = Tasks.rest(st);
        for (int k = 0; k < z.length(); k++) all.put(z.opt(k));
        add(NEW, -1, -1, one("+ 纺织"), left(), 30);            // 拖的时候这几行也留着，列表不会往上缩
        plans = new ArrayList<>(Link.plans);
        for (int k = 0; k < plans.size(); k++) if (plans.get(k).to.isEmpty()) plan(k);
        if (!fail.isEmpty()) add(FAIL, -1, -1, wrap(fail, right() - left(), 4), left(), 20);
        if (undo != null) add(BACK, -1, -1, one(word), left(), 26);
        for (int k = 0; k < all.length(); k++) {
            JSONObject t = all.optJSONObject(k);
            int[] g = Tasks.marks(t);
            boolean wait = k >= live && t.has("c");           // 等着到点的
            String n = k < live ? Tasks.at(g) + "/" + g.length : wait ? Tasks.clock(t.optInt("c")) : "重来";
            Row r = add(TASK, k, -1, wrap(t.optString("title"), right() - left() - wide(n, k < live ? 24 : 36) - 14 * unit(), 2), left(), 44);
            r.count = n;
            r.part = wait ? 0 : k >= live ? 1 : g.length == 0 ? 0 : Tasks.count(g) / (float) g.length;
            if (from < 0) for (int i = 0; i < plans.size(); i++) if (plans.get(i).to.equals(t.optString("id"))) plan(i);      // 正在微调它
            if (!t.optString("id").equals(open) || from >= 0) continue;
            add(PIN, k, -1, one("固定"), left(), 26);
            add(TUNE, k, -1, one("微调"), left(), 26);
            JSONArray s = t.optJSONArray("steps");
            String group = "";
            for (int i = 0; i < s.length(); i++) {
                JSONObject x = s.optJSONObject(i);
                String q = x.optString("p");
                if (!q.isEmpty() && !q.equals(group)) add(GROUP, k, i, wrap(x.optString("px"), right() - left(), 9), left(), 20);
                group = q;
                float in = left() + (q.isEmpty() ? 0 : 26 * unit());
                add(STEP, k, i, wrap(x.optString("x"), right() - in, 9), in, 20);
            }
            add(KILL, k, -1, one(""), left(), 26);
        }
    }

    /** 第 k 件正在交给 LLM 的事：原话，下面是乱码、它的话或没成的原因 */
    private void plan(int k) {
        Link.Plan q = plans.get(k);
        ArrayList<String> l = wrap(q.x, right() - left() - 44 * unit(), 2);
        Row r = add(PLAN, k, l.size(), l, left(), 24);
        String more = q.err.isEmpty() ? q.ask : q.err;
        if (more.isEmpty()) l.add("");                        // 正在拆：这一行画四个乱码
        else { l.addAll(wrap(more, right() - left(), 5)); l.add(q.err.isEmpty() ? "答" : q.to.isEmpty() ? "再纺织一次" : "再改一次"); }
        r.h = l.size() * line() + 24 * unit();
    }

    /** 展开的任务往下滑时，任务名停在屏幕上边，点它就折叠。现在不用停就返回 null */
    private Row pinned() {
        if (open.isEmpty() || from >= 0) return null;
        for (int k = 0; k < rows.size(); k++) {
            Row r = rows.get(k);
            if (r.kind != TASK || !all.optJSONObject(r.task).optString("id").equals(open)) continue;
            float end = total();                              // 这个任务展开到哪里为止
            for (int j = k + 1; j < rows.size(); j++) if (rows.get(j).kind == TASK) { end = rows.get(j).y; break; }
            return r.y + top() - scroll < PIN_Y * unit() && end + top() - scroll > PIN_Y * unit() + r.h ? r : null;
        }
        return null;
    }
    private static final int PIN_Y = 58;

    private Row at(float y) {
        build();
        Row top = pinned();
        if (top != null && y < PIN_Y * unit() + top.h) return top;
        float q = y + scroll - top();
        for (Row r : rows) if (q >= r.y && q < r.y + r.h) return r;
        return null;
    }

    @Override void press(float x, float y) {
        fail = "";
        down = at(y);
        grip = down != null && down.kind == TASK && x < left() && down.task < live && live > 1;
        v.invalidate();
    }
    @Override void release() { down = null; grip = false; v.invalidate(); }

    @Override void tap(float x, float y) {
        Row r = down;
        release();
        if (r == null) return;
        try {
            if (r.kind == BACK) { Job j = undo; undo = null; j.run(); v.changed(false); scroll(0); return; }
            if (r.kind == FAIL) return;
            Main m = (Main) v.getContext();
            if (r.kind == NEW) { m.write("", x1 -> { Link.weave(m, null, x1); v.invalidate(); }); return; }
            if (r.kind == PLAN) {
                Link.Plan q = plans.get(r.task);
                if (x > right() - 56 * unit() && y + scroll - top() - r.y < line() + 20 * unit()) Link.unweave(m, q);     // 右边的 ×
                else if (!q.err.isEmpty()) Link.weave(m, q, "");
                else if (!q.ask.isEmpty()) m.write(q.ask, x1 -> { Link.weave(m, q, x1); v.invalidate(); });
                v.invalidate();
                return;
            }
            JSONObject t = all.getJSONObject(r.task);
            String id = t.optString("id");
            if (r.kind == TASK && r.task >= live && x > right() - wide("重来", 36) - 20 * unit()) { if (t.has("c")) ask(id, t); else again(id, t.getJSONArray("steps").getJSONObject(0).optString("s")); return; }
            if (r.kind == TASK) { open = open.equals(id) ? "" : id; made = ""; scroll(0); return; }
            if (r.kind == PIN) {
                int was = t.optInt("c", -1);                   // 原来定的几点：点错了能撤回
                if (x < second() - 14 * unit()) Tasks.pin(st, id, !t.has("e"));                    // 点亮后做完不消失
                else if (t.has("c")) Tasks.clock(st, id, -1);
                else { ask(id, t); return; }
                if (was >= 0) later(() -> Tasks.clock(st, id, was));
                v.changed(false);
                return;
            }
            if (r.kind == TUNE) {
                if (t.has("c") && x >= second() - 14 * unit()) ask(id, t);                           // 点的是几点：改时间
                else ((Main) v.getContext()).tune(id, x1 -> { Link.weave(v.getContext(), null, x1, id); v.invalidate(); });
                return;
            }
            if (r.kind == KILL && x < right() - 56 * unit()) return;
            if (r.kind == KILL) {
                Tasks.remove(st, id);
                later(() -> Tasks.undo(st, id));
                v.changed(false);
                scroll = 0;
                return;
            }
            JSONObject s = t.getJSONArray("steps").getJSONObject(r.step), now = Tasks.step(st);
            if (r.kind == GROUP && any(t, s.optString("p"))) return;                                // 拆出来的小步已经做过：点了只是看
            if (r.kind == GROUP) { Tasks.join(st, id, s.optString("p")); v.changed(false); scroll(0); return; }
            String step = s.optString("s");
            if (r.task >= live) { if (t.has("c")) again(id, step); else v.look(t, s); return; }     // 做完的固定任务：点了只是看，要重来点“重来”
            if (s.optBoolean("d") && r.step != t.optInt("i")) { v.look(t, s); return; }            // 做过的一步：到终端上看，不改任务
            if (r.task == 0 && now != null && now.optString("s").equals(step)) return;      // 现在这一步：点了没有反应
            go(t, r.task, step);
        } catch (Exception ignored) { }
    }

    /** 原来那一步拆出来的几小步里，有没有做过的 */
    private static boolean any(JSONObject t, String p) {
        JSONArray l = t.optJSONArray("steps");
        for (int k = 0; k < l.length(); k++) if (l.optJSONObject(k).optString("p").equals(p) && l.optJSONObject(k).optBoolean("d")) return true;
        return false;
    }

    /** 改做 step 这一步，这个任务排到最前面；t 是它原来的样子，排第 n 个。上面出现撤回 */
    private void go(JSONObject t, int n, String step) throws Exception {
        String id = t.optString("id"), was = t.getJSONArray("steps").getJSONObject(t.optInt("i")).optString("s");
        boolean paused = Tasks.paused(st);
        Tasks.go(st, id, step);
        later(() -> { Tasks.seat(st, id, was, n, ""); Tasks.pause(st, paused); });
        v.changed(true);
    }

    /** 固定时间和它下面的几点从这里写起 */
    private float second() { return left() + wide("固定", 36) + 36 * unit(); }

    private void ask(String id, JSONObject t) {
        ((Main) v.getContext()).clock(t.optInt("c", 450), c -> { try { int was = t.optInt("c", -1); Tasks.clock(st, id, c); if (was >= 0 && was != c) later(() -> Tasks.clock(st, id, was)); v.changed(false); } catch (Exception ignored) { } });
    }

    /** 做完的固定任务重来：回到最前面，从 step 这一步做起 */
    private void again(String id, String step) throws Exception {
        Tasks.go(st, id, step);
        later(() -> Tasks.nap(st, id));
        v.changed(true);
    }

    private void later(Job j) {
        undo = j;
        word = "撤回";
        undoAt = SystemClock.uptimeMillis();
    }

    /** 拆小没成 */
    void tuned(String id) { later(() -> Tasks.untune(st, id)); }
    void failed(String why) { fail = why; v.invalidate(); }

    // ---- 拖动排序 ----
    @Override boolean onGrip() { return grip; }
    @Override boolean dragging() { return from >= 0; }

    /** 长按一步：没做完的变成完成，做完的取消完成。还没到点的任务不算 */
    @Override void held() {
        if (down == null || down.kind != STEP) return;
        JSONObject t = all.optJSONObject(down.task), s = t.optJSONArray("steps").optJSONObject(down.step);
        int n = down.task;
        if (n >= live && t.has("c")) return;
        String id = t.optString("id"), step = s.optString("s");
        down = null;                                          // 松手时不再算点了一下
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        undo = null;
        try {
            boolean paused = Tasks.paused(st);
            if (n >= live || s.optBoolean("d")) Tasks.back(st, id, step);
            else if (Tasks.tick(st, id, step)) { later(() -> { Tasks.undo(st, id); Tasks.place(st, id, n); if (paused) Tasks.pause(st, true); }); word = "取消完成"; }
            v.changed(false);
        } catch (Exception ignored) { }
    }

    /** 终端上刚完成的那一步改成拆小了：不用取消完成了 */
    void uncleared() { undo = null; }

    /** 在终端上完成了一步：这里最上面出现“取消完成”。last：整个任务都做完了 */
    void cleared(String id, String step, boolean last) {
        later(() -> { if (last) Tasks.undo(st, id); else Tasks.go(st, id, step); });
        word = "取消完成";
    }

    @Override boolean grab(float y) {
        if (down == null || down.kind != TASK || down.task >= live || live < 2) return false;
        from = to = down.task;
        open = "";                                            // 开始拖就折起来，拖完也不再展开
        build();                                              // 拖的时候展开的步骤先收起
        Row r = task(from);
        scroll = Math.max(0, Math.min(r.y + r.h / 2 + top() - y, Math.max(0, top() + total() - v.getHeight() * .83f)));      // 折起来以后，这一行还在手指下面
        half = r.h / 2;
        hold = y - (r.y + top() - scroll);                    // 刚抓住时这一行不动，手指动了它才动
        dragY = y - hold;
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        v.invalidate();
        return true;
    }

    private Row task(int k) { for (Row r : rows) if (r.kind == TASK && r.task == k) return r; return null; }

    @Override void drag(float y) {
        dragY = y - hold;
        float edge = v.getHeight() * .2f;
        if (y < edge) scroll = Math.max(0, scroll - 8 * unit());
        if (y > v.getHeight() - edge) scroll = Math.max(0, Math.min(Math.max(0, top() + total() - v.getHeight() * .83f), scroll + 8 * unit()));
        float mid = dragY + half + scroll - top();
        int n = 0;
        for (Row r : rows) if (r.kind == TASK && r.task < live && r.task != from && mid + (r.task > from ? half : -half) > r.y + r.h / 2) n++;      // 盖过半行就换位置
        if (n != to) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        to = n;
        v.invalidate();
    }

    @Override void drop(boolean ok) {
        int a = from, b = to;
        from = -1;
        down = null;
        if (ok && a != b) { Tasks.place(st, all.optJSONObject(a).optString("id"), b); v.changed(false); }
        v.invalidate();
    }

    // ---- 画 ----
    @Override void draw(Canvas c) {
        build();
        float w = v.getWidth(), off = top() - scroll;
        Row held = from >= 0 ? task(from) : null;
        for (Row r : rows) {
            if (r == held) continue;
            float y = r.y + off;
            if (from >= 0 && r.kind == TASK) {             // 给拖着的那一行让出位置
                if (r.task > from && r.task <= to) y -= held.h;
                if (r.task < from && r.task >= to) y += held.h;
            }
            if (y < v.getHeight() && y + r.h > 0) row(c, r, y, r == down);
        }
        Row top = pinned();
        if (top != null) {
            p.clearShadowLayer();
            p.setColor(0xFF000000);
            c.drawRect(0, 0, w, PIN_Y * unit() + top.h - 6 * unit(), p);
            row(c, top, PIN_Y * unit(), top == down);
        }
        if (held != null) {                                   // 垫一块底色，不和下面的字叠在一起
            p.clearShadowLayer();
            p.setColor(0xFF0D131B);
            c.drawRect(v.getWidth() * .08f, dragY - 10 * unit(), v.getWidth() * .9f, dragY + held.h - 12 * unit(), p);
            row(c, held, dragY, true);
        }
    }

    private void row(Canvas c, Row r, float y, boolean on) {
        float u = unit(), base = y + 36 * u;
        if (r.kind == TASK) {
            boolean first = r.task == 0 && live > 0, over = r.task >= live;
            if (r.task < live && live > 1) grip(c, v.getWidth() * .125f, y + 23 * u, on ? INK : 0xFF4C5B70);
            for (int k = 0; k < r.lines.size(); k++) put(c, r.lines.get(k), r.left, base + k * line(), 36, first ? 0xFFF2F7FC : over ? 0xFF6A788A : MUTE, on);
            put(c, r.count, right() - wide(r.count, over ? 36 : 24), base, over ? 36 : 24, first || over ? GOLD : 0xFFA08A55, false);
            ribbon(c, r.left, y + r.lines.size() * line() + 12 * u, right() - r.left, r.part, first);
            return;
        }
        if (r.kind == BACK) { put(c, word, r.left, base, 36, GOLD, on); return; }
        if (r.kind == NEW) { put(c, r.lines.get(0), r.left, base, 36, INK, true); return; }
        if (r.kind == PLAN) {
            Link.Plan q = plans.get(r.task);
            boolean run = q.err.isEmpty() && q.ask.isEmpty();
            for (int k = 0; k < r.lines.size(); k++) {
                boolean title = k < r.step, act = !run && k == r.lines.size() - 1;      // act：能点的那几个字，和 + 纺织 一样亮
                put(c, run && !title ? v.junk(4) : r.lines.get(k), r.left, base + k * line(), 36, title ? 0xFFDCE5EE : act ? INK : q.err.isEmpty() ? CYAN : RED, act || run && !title || on);
            }
            cross(c, right() - 14 * u, y + 23 * u, on ? INK : MUTE);
            if (run) v.postInvalidateDelayed(90);             // 正在拆：字一直在乱码
            return;
        }
        if (r.kind == FAIL) { for (int k = 0; k < r.lines.size(); k++) put(c, r.lines.get(k), r.left, base + k * line(), 36, RED, false); return; }
        if (r.kind == PIN || r.kind == TUNE) {
            JSONObject t = all.optJSONObject(r.task);
            put(c, r.lines.get(0), r.left, base, 36, r.kind == PIN && t.has("e") ? GOLD : MUTE, on);
            if (r.kind == PIN) put(c, "固定时间", second(), base, 36, t.has("c") ? GOLD : MUTE, on);
            else if (t.has("c")) put(c, Tasks.clock(t.optInt("c")), second(), base, 36, INK, on);
            return;
        }
        if (r.kind == KILL) { cross(c, right() - 14 * u, y + 34 * u, on ? INK : MUTE); return; }
        JSONObject t = all.optJSONObject(r.task), s = t.optJSONArray("steps").optJSONObject(r.step);
        boolean now = r.kind == STEP && r.task < live && r.step == t.optInt("i"), done = r.kind == STEP && !now && (r.task >= live && !t.has("c") || s.optBoolean("d"));
        boolean busy = now && r.task == 0 && Link.splitting.equals(s.optString("s"));
        int color = r.kind == GROUP ? 0xFFDCE5EE : now ? CYAN : done ? 0xFF6A788A : MUTE;
        for (int k = 0; k < r.lines.size(); k++) {
            String x = r.lines.get(k);
            put(c, busy ? v.junk(x.length()) : x, r.left, base + k * line(), 36, color, now || on);
            if (done) { p.setColor(color); float m = Math.round(base + k * line() - 13 * u); c.drawRect(r.left, m, r.left + wide(x, 36), m + 2 * u, p); }
        }
        if (busy) v.postInvalidateDelayed(90);                // 正在拆小：字一直在乱码
    }

    /** 拖动用的横条：两列三排小竖点，和网页的一样 */
    private void grip(Canvas c, float x, float y, int color) {
        float u = unit();
        p.setColor(color);
        for (int a = -1; a <= 1; a += 2) for (int b = -1; b <= 1; b++) c.drawRect(x + a * 5 * u - 1.5f * u, y + b * 10 * u - 2 * u, x + a * 5 * u + 1.5f * u, y + b * 10 * u + 2 * u, p);
    }

    private void cross(Canvas c, float x, float y, int color) {
        float u = unit();
        p.setColor(color);
        for (int k = -5; k <= 5; k++) { c.drawRect(x + k * 2 * u, y + k * 2 * u, x + (k + 1) * 2 * u, y + (k + 1) * 2 * u, p); c.drawRect(x + k * 2 * u, y - k * 2 * u, x + (k + 1) * 2 * u, y - (k - 1) * 2 * u, p); }
    }

    /** 进度：织好的一段是细格子，没织的是稀疏的竖线，正在做的任务在交界处有一根亮线 */
    private void ribbon(Canvas c, float x, float y, float w, float part, boolean first) {
        float u = unit(), done = Math.round(w * part);
        int a = first ? 255 : 140;
        p.setColor(0xFF3B372D);
        for (float q = done; q < w; q += 6 * u) c.drawRect(x + q, y, x + q + 2 * u, y + 6 * u, p);
        p.setColor(0xFFF2F7FC); p.setAlpha(a);
        c.drawRect(x, y, x + done, y + 6 * u, p);
        p.setColor(0xFFB7B3A4); p.setAlpha(a);
        for (float q = 0; q < done; q += 2 * u) for (int k = 0; k < 3; k++) if ((Math.round(q / (2 * u)) + k) % 2 == 0) c.drawRect(x + q, y + k * 2 * u, Math.min(x + done, x + q + 2 * u), y + (k + 1) * 2 * u, p);
        p.setAlpha(255);
        if (first) { p.setColor(CYAN); p.setShadowLayer(v.getWidth() * .022f, 0, 0, GLOW); c.drawRect(x + done, y - 4 * u, x + done + 3 * u, y + 10 * u, p); p.clearShadowLayer(); }
    }
}
