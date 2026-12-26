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
 *   点一步 改做这一步，回到终端；点现在这一步，让 LLM 拆小；拆小时再点一下，不拆了
 *   ×      废止这个任务
 *   纺织   写一件事，LLM 拆成步骤；它的提问，点一下就能答；没拆成的，点一下再纺织一次；点右边的 ×，不要这件事了
 * 换了一步或废止以后，最上面出现撤回；过了 20 秒，离开这一页或列表变了才去掉，不在眼前突然跳走。
 */
final class Todo extends Page {
    private static final int UNDO = 20000;
    private static final char TASK = 't', STEP = 's', GROUP = 'g', KILL = 'x', BACK = 'u', FAIL = 'f', NEW = 'n', PLAN = 'p';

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
    private JSONArray all = new JSONArray();
    private ArrayList<Link.Plan> plans = new ArrayList<>();
    private String made = "", open = "", fail = "";           // made：rows 是按什么情况排出来的；open：展开的是哪个任务
    private Row down;                                         // 手指按着的一行
    private boolean grip;
    private Job undo;
    private long undoAt;
    private int from = -1, to;                                // 正在拖第几个任务、松手会排到第几个；-1 = 没在拖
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
        return st.p.getInt("rev", 0) + "|" + open + "|" + (undo != null) + "|" + fail + "|" + Link.planTurn + "|" + (from >= 0) + v.getWidth();
    }

    private void fill() {
        rows.clear();
        all = Tasks.all(st);
        if (from < 0) {
            add(NEW, -1, -1, one("+ 纺织"), left(), 30);
            plans = new ArrayList<>(Link.plans);
            for (int k = 0; k < plans.size(); k++) {
                Link.Plan q = plans.get(k);
                ArrayList<String> l = wrap(q.x, right() - left() - 44 * unit(), 2);
                Row r = add(PLAN, k, l.size(), l, left(), 24);
                String more = q.err.isEmpty() ? q.ask : q.err;
                if (more.isEmpty()) l.add("");                // 正在拆：这一行画四个乱码
                else { l.addAll(wrap(more, right() - left(), 5)); l.add(q.err.isEmpty() ? "答" : "再纺织一次"); }
                r.h = l.size() * line() + 24 * unit();
            }
        }
        if (!fail.isEmpty()) add(FAIL, -1, -1, wrap(fail, right() - left(), 4), left(), 20);
        if (undo != null) add(BACK, -1, -1, one("撤回"), left(), 26);
        for (int k = 0; k < all.length(); k++) {
            JSONObject t = all.optJSONObject(k);
            int[] g = Tasks.marks(t);
            String n = Tasks.at(g) + "/" + g.length;
            Row r = add(TASK, k, -1, wrap(t.optString("title"), right() - left() - wide(n, 24) - 14 * unit(), 2), left(), 44);
            r.count = n;
            r.part = g.length == 0 ? 0 : Tasks.count(g) / (float) g.length;
            if (!t.optString("id").equals(open) || from >= 0) continue;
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
            add(KILL, k, -1, one("×"), left(), 26);
        }
    }

    private Row at(float y) {
        build();
        float q = y + scroll - top();
        for (Row r : rows) if (q >= r.y && q < r.y + r.h) return r;
        return null;
    }

    @Override void press(float x, float y) {
        fail = "";
        down = at(y);
        grip = down != null && down.kind == TASK && x < left() && all.length() > 1;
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
            if (r.kind == TASK) { open = open.equals(id) ? "" : id; made = ""; scroll(0); return; }
            if (r.kind == KILL) {
                Tasks.remove(st, id);
                later(() -> Tasks.undo(st, id));
                v.changed(false);
                scroll = 0;
                return;
            }
            JSONObject s = t.getJSONArray("steps").getJSONObject(r.step), now = Tasks.step(st);
            if (r.kind == GROUP) { Tasks.join(st, id, s.optString("p")); v.changed(false); scroll(0); return; }
            String step = s.optString("s");
            if (r.task == 0 && now != null && now.optString("s").equals(step)) {                    // 现在这一步
                Link.act(v.getContext(), Link.splitting.equals(step) ? "unsplit" : "split", step);
                return;
            }
            JSONObject head = Tasks.head(st), was = head.getJSONArray("steps").getJSONObject(head.optInt("i"));
            boolean paused = Tasks.paused(st), again = s.optBoolean("d");
            Tasks.go(st, id, step);
            later(() -> {
                if (again) Tasks.done(st, step);              // 点的是做过的一步：重新算做完，加护也还回来
                Tasks.go(st, head.optString("id"), was.optString("s"));
                if (paused) Tasks.pause(st, true);
            });
            v.changed(true);
        } catch (Exception ignored) { }
    }

    private void later(Job j) {
        undo = j;
        undoAt = SystemClock.uptimeMillis();
    }

    /** 拆小没成 */
    void failed(String why) { fail = why; v.invalidate(); }

    // ---- 拖动排序 ----
    @Override boolean onGrip() { return grip; }
    @Override boolean dragging() { return from >= 0; }

    @Override boolean grab(float y) {
        if (down == null || down.kind != TASK || all.length() < 2) return false;
        from = to = down.task;
        build();                                              // 拖的时候展开的步骤先收起
        Row r = task(from);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, top() + total() - v.getHeight() * .83f)));
        hold = r.h / 2;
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
        float mid = dragY + hold + scroll - top();
        int n = 0;
        for (Row r : rows) if (r.kind == TASK && r.task != from && mid > r.y + r.h / 2) n++;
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
            if (held != null && r.kind == TASK) {             // 给拖着的那一行让出位置
                if (r.task > from && r.task <= to) y -= held.h;
                if (r.task < from && r.task >= to) y += held.h;
            }
            if (y < v.getHeight() && y + r.h > 0) row(c, r, y, r == down);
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
            boolean first = r.task == 0;
            if (all.length() > 1) grip(c, v.getWidth() * .125f, y + 23 * u, on ? INK : 0xFF4C5B70);
            for (int k = 0; k < r.lines.size(); k++) put(c, r.lines.get(k), r.left, base + k * line(), 36, first ? 0xFFF2F7FC : MUTE, on);
            put(c, r.count, right() - wide(r.count, 24), base, 24, first ? GOLD : 0xFFA08A55, false);
            ribbon(c, r.left, y + r.lines.size() * line() + 12 * u, right() - r.left, r.part, first);
            return;
        }
        if (r.kind == BACK) { put(c, "撤回", r.left, base, 36, GOLD, on); return; }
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
        if (r.kind == KILL) { cross(c, right() - 14 * u, y + 34 * u, on ? INK : MUTE); return; }
        JSONObject t = all.optJSONObject(r.task), s = t.optJSONArray("steps").optJSONObject(r.step);
        boolean now = r.kind == STEP && r.step == t.optInt("i"), done = r.kind == STEP && !now && s.optBoolean("d");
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
