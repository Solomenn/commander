package px.terminal;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 调用用户填的 LLM 接口（OpenAI 兼容的 /chat/completions）：拆任务，或者把卡住的一步再拆小。 */
final class Llm {
    /** 提示词在 assets 里，网页的试用模式读的是同一份：rule 是共同的规则，后面接 plan（拆任务）或 split（把一步拆小） */
    private static String prompt(Store st, String name) throws Exception {
        return read(st.assets.open("rule.txt")) + read(st.assets.open(name + ".txt"));
    }

    /** 返回 {tasks}，或者 {ask}：有个名字它不认识，要先问一句 */
    static JSONObject plan(Store st, String what) throws Exception {
        String now = new SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(new Date());
        boolean asked = what.contains("\n问：");                  // 已经问过一次，这次一定要拆
        StringBuilder have = new StringBuilder();
        JSONArray a = Tasks.all(st);
        for (int k = 0; k < a.length(); k++) {
            int[] g = Tasks.marks(a.getJSONObject(k));
            have.append(a.getJSONObject(k).optString("title")).append("，做完 ").append(Tasks.count(g)).append('/').append(g.length).append('\n');
        }
        JSONArray r = Tasks.rest(st);
        for (int k = 0; k < r.length(); k++) have.append(r.getJSONObject(k).optString("title")).append("，固定的，上一遍做完了\n");
        return json(st.p, prompt(st, "plan"), "任务表里已经有的：\n" + (have.length() == 0 ? "（空）\n" : have) + "\n现在是" + now + "。他写的话：\n" + what
            + (asked ? "\n\n你已经问过了，“答：”后面是他的回答。不要再问，按已有的信息拆。" : ""), "tasks", !asked, "high");
    }

    /** 按他说的话改一个任务。返回要改的那几样，或者 {ask}：回他一句话 */
    static JSONObject tune(Store st, JSONObject t, String what) throws Exception {
        StringBuilder all = new StringBuilder();
        JSONArray s = t.getJSONArray("steps");
        for (int k = 0; k < s.length(); k++) all.append(k + 1).append(". ").append(s.getJSONObject(k).optString("x")).append("（").append(s.getJSONObject(k).optInt("m")).append(" 分钟")
            .append(s.getJSONObject(k).optBoolean("d") ? "，已做完" : k == t.optInt("i") ? "，做到这一步" : "").append("）\n");
        String now = new SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(new Date());
        return json(st.p, prompt(st, "tune"), "任务：" + t.optString("title") + (t.has("c") ? "，每天 " + Tasks.clock(t.optInt("c")) + " 重来" : t.has("e") ? "，固定" : "") + words(t)
            + "\n步骤：\n" + all + "\n现在是" + now + "。他说：\n" + what, "", true, "high");
    }

    /** 写 day 那天的总结 */
    static String sum(Store st, String day) throws Exception {
        String r = call(st.p, read(st.assets.open("day.txt")), Log.tell(day, Log.day(st, day)), "").trim();
        return r.length() > 300 ? r.substring(0, 300) : r;
    }

    /** 定这个任务时他写的话；以前的任务没存，就是空的 */
    private static String words(JSONObject t) { return t.optString("w").isEmpty() ? "" : "\n他原来写的话：\n" + t.optString("w"); }

    static JSONArray split(Store st, JSONObject task, String step) throws Exception {
        StringBuilder all = new StringBuilder();
        JSONArray s = task.getJSONArray("steps");
        int i = task.optInt("i");
        for (int k = Math.max(0, i - 3); k < Math.min(s.length(), i + 4); k++) all.append(k + 1).append(". ")
            .append(s.getJSONObject(k).optString("x")).append(s.getJSONObject(k).optBoolean("d") ? "（已做完）" : "").append('\n');
        String of = s.getJSONObject(i).optString("px");            // 这一步本身就是拆出来的：说明它原来属于哪一步
        return json(st.p, prompt(st, "split"), "任务：" + task.optString("title") + "，共 " + s.length() + " 步" + words(task) + "\n前后几步：\n" + all
            + (of.isEmpty() ? "" : "这一步是从“" + of + "”里拆出来的，还是太难。\n") + "他做不动的是这一步：" + step,
            "steps", false, "low").getJSONArray("steps");
    }

    /** LLM 没按 JSON 回答时再问一次，还不行就报错 */
    private static JSONObject json(SharedPreferences p, String system, String user, String field, boolean mayAsk, String effort) throws Exception {
        for (int k = 0; ; k++) {
            String r = call(p, system, user, effort);
            try {
                JSONObject o = new JSONObject(r.substring(r.indexOf('{'), r.lastIndexOf('}') + 1));
                if (mayAsk && !o.optString("ask").trim().isEmpty() || (field.isEmpty() ? o.has("steps") || o.has("title") || o.has("time") || o.has("keep") : o.getJSONArray(field).length() > 0)) return o;
            } catch (Exception ignored) { }
            if (k == 1) throw new Exception("LLM 答非所问，再试一次或换个模型。");
        }
    }

    /** effort 是 DeepSeek 的思考程度：low 或 high；空的表示不思考。别家接口不带这两个参数 */
    /** 拆任务和拆小时让 DeepSeek 能联网；它说这个模型不能联网（400），就不联网再问一次 */
    static String call(SharedPreferences p, String system, String user, String effort) throws Exception {
        boolean web = !effort.isEmpty() && p.getString("base", "").contains("deepseek.com");
        try { return call(p, system, user, effort, web); }
        catch (Exception e) { if (web && String.valueOf(e.getMessage()).startsWith("LLM 返回 400")) return call(p, system, user, effort, false); throw e; }
    }

    private static String call(SharedPreferences p, String system, String user, String effort, boolean web) throws Exception {
        String base = p.getString("base", ""), key = p.getString("key", ""), model = p.getString("model", "");
        if (base.isEmpty() || model.isEmpty()) throw new Exception("还没填 LLM 接口。");
        String url = base.replaceAll("/+$", "");
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";

        JSONObject body = new JSONObject().put("model", model).put("messages", new JSONArray()
            .put(new JSONObject().put("role", "system").put("content", system))
            .put(new JSONObject().put("role", "user").put("content", user)));
        if (url.contains("deepseek.com")) {
            body.put("thinking", new JSONObject().put("type", effort.isEmpty() ? "disabled" : "enabled"));
            if (!effort.isEmpty()) body.put("reasoning_effort", effort);
            if (web) body.put("tools", new JSONArray()          // DeepSeek 自己的服务器去搜、去读，搜不搜由模型定
                .put(new JSONObject().put("type", "deepseek_web_search").put("name", "deepseek_web_search"))
                .put(new JSONObject().put("type", "deepseek_read_url").put("name", "deepseek_read_url")));
        }

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(180000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            if (!key.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + key);
            c.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
            int code = c.getResponseCode();
            String r = read(code < 400 ? c.getInputStream() : c.getErrorStream());
            if (code >= 400) {
                String m = r;
                try { m = new JSONObject(r).getJSONObject("error").getString("message"); } catch (Exception ignored) { }
                throw new Exception("LLM 返回 " + code + "：" + (m.length() > 160 ? m.substring(0, 160) : m));
            }
            JSONObject bad = new JSONObject(r).optJSONObject("error");   // 联网搜到一半出错时，状态码还是 200
            if (bad != null) throw new Exception("LLM 出错：" + bad.optString("message"));
            String t = new JSONObject(r).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "");
            t = t.replaceAll("(?s)<think>.*?</think>", "").trim();
            if (t.isEmpty()) throw new Exception("LLM 只回了空白，再试一次。");
            return t;
        } finally { c.disconnect(); }
    }

    static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toString("UTF-8");
    }
}
