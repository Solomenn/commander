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
    private static final String RULE =
        "你是一位有 ADHD、容易拖延的人的管家。他难在开始，不难在知道道理。\n"
        + "每一步的写法：\n"
        + "1. 只写一个看得见的身体动作或一次点击，用动词开头，例如“打开电脑上的论文 PDF”；不写“准备”“开始”“思考”“整理思路”这类看不出做没做完的话。\n"
        + "2. 不超过 28 个字，写明具体的东西、数量或停在哪里，做完没做完一眼能判断。\n"
        + "3. m 是大约要几分钟，整数，1 到 15。\n"
        + "4. 语气冷静、确定，像下达指令；不解释原因，不鼓励，不责备，不提拖延。\n"
        + "5. 不得要求危险、违法、伤害自己或他人的动作。不编造他没说过的文件名、人名和截止时间。\n";

    private static final String PLAN = RULE
        + "把他写的话拆成任务和步骤。他一次说了几件事就拆成几个任务，最多 5 个，最急的排第一。\n"
        + "每个任务 3 到 8 步。第一步必须小到不用想就能做，2 分钟以内。最后一步写清做到什么算结束。\n"
        + "title 是任务名，不超过 12 个字。who 用六个字以内点出他此刻的处境，以“者”结尾，中性，例如“书页未合者”“碗在水槽者”。\n"
        + "只输出 JSON：{\"tasks\":[{\"title\":\"\",\"who\":\"\",\"steps\":[{\"x\":\"\",\"m\":2}]}]}";

    private static final String SPLIT = RULE
        + "他卡在了其中一步。把这一步换成 2 到 3 个更小的步骤，合起来仍然做完这一步，不要做后面的步骤。\n"
        + "第一个新步骤必须 1 分钟以内，比原来明显更容易开始。\n"
        + "只输出 JSON：{\"steps\":[{\"x\":\"\",\"m\":1}]}";

    static JSONArray plan(SharedPreferences p, String what) throws Exception {
        String now = new SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(new Date());
        return json(p, PLAN, "现在是" + now + "。他写的话：\n" + what, "tasks");
    }

    static JSONArray split(SharedPreferences p, JSONObject task, String step) throws Exception {
        StringBuilder all = new StringBuilder();
        JSONArray s = task.getJSONArray("steps");
        for (int k = 0; k < s.length(); k++) all.append(k + 1).append(". ").append(s.getJSONObject(k).optString("x")).append('\n');
        return json(p, SPLIT, "任务：" + task.optString("title") + "\n全部步骤：\n" + all + "他卡在这一步：" + step, "steps");
    }

    /** LLM 没按 JSON 回答时再问一次，还不行就报错 */
    private static JSONArray json(SharedPreferences p, String system, String user, String field) throws Exception {
        for (int k = 0; ; k++) {
            String r = call(p, system, user);
            try {
                JSONArray a = new JSONObject(r.substring(r.indexOf('{'), r.lastIndexOf('}') + 1)).getJSONArray(field);
                if (a.length() > 0) return a;
            } catch (Exception ignored) { }
            if (k == 1) throw new Exception("LLM 没按格式回答，换个模型或再试一次");
        }
    }

    static String call(SharedPreferences p, String system, String user) throws Exception {
        String base = p.getString("base", ""), key = p.getString("key", ""), model = p.getString("model", "");
        if (base.isEmpty() || model.isEmpty()) throw new Exception("还没有填 LLM 接口");
        String url = base.replaceAll("/+$", "");
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";

        JSONObject body = new JSONObject().put("model", model).put("messages", new JSONArray()
            .put(new JSONObject().put("role", "system").put("content", system))
            .put(new JSONObject().put("role", "user").put("content", user)));
        if (url.contains("deepseek.com")) body.put("thinking", new JSONObject().put("type", "disabled"));

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(90000);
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
            String t = new JSONObject(r).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "");
            t = t.replaceAll("(?s)<think>.*?</think>", "").trim();
            if (t.isEmpty()) throw new Exception("LLM 返回了空内容");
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
