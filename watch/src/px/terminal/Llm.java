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
        "你替一个有 ADHD 的人把事情拆成步骤，手表一次只给他看一步。他难在开始，也难在一件事太大、看不见头。\n"
        + "\n怎样才算拆得好：\n"
        + "1. 他只照着步骤做、别的什么都不做，事情就真的做完了。先想清楚这件事做完是什么样子，再倒推要经过哪几段活，每一段活是一步。\n"
        + "2. 每一步都让事情往前走。删掉这一步事情照样能做完，就不要写它。翻到末尾看看、念一遍标题、保存、关窗口、收拾桌面，都属于这一类，除非那就是他要做的事。\n"
        + "3. 每一步做完要留下一个看得见的结果，他自己能判断做没做完。要动脑的事，写成动脑之后留下的东西，例如写出思路、列出条目、跑通代码，不写“思考”“理解”“熟悉”“准备”。\n"
        + "4. 按这件事真实的做法来拆。做题、写作、改代码、家务、办手续，各有各的工序，用懂行的人会用的工序。\n"
        + "5. 用他的话和记忆里的名字称呼东西。不知道的文件名、页码、软件名不要编，写“题目”“草稿”就行。\n"
        + "6. 可能卡很久的一步，写明到几分钟还没成就怎么办，例如“想满 15 分钟仍无思路，就看题解”。\n"
        + "7. 不得要求危险、违法、伤害自己或他人的动作。\n"
        + "\n每一步的文字 x：一句话，动词起头，不超过 30 个字，数字用阿拉伯数字。口气冷静、确定、略带书面语；只下令，不解释、不鼓励、不责备，不用感叹号，不说“请”“试着”“可以”。看得懂比像指令重要。\n"
        + "m 是做完这一步大约要几分钟，整数，1 到 30，照实估。\n"
        + "\n记忆是他写给你的，或以前记下的。先读记忆再拆：里面有名词的意思、他用的东西、他的习惯；以 [月-日] 开头的行是最近做过什么、在哪种步骤上做不动，做过的不要重做，做不动的那种写法不要再用。记忆和这次的事无关时不要硬套。\n";

    private static final String PLAN = RULE
        + "\n现在把他写的话拆成任务。他一次说了几件事就拆成几个任务，最多 5 个，最急的排第一。\n"
        + "一件事一次坐下来做不完（例如一整套题、一本书、一篇论文），这个任务只排这一次的份量，总共 30 到 60 分钟，title 写明是哪一份，例如“第3题”“第2章前半”；从记忆里上次做到的地方接着排。\n"
        + "步数按事情需要来定，小事 2 到 3 步，大事不超过 8 步。第一步 2 分钟以内，而且就是这件事真正的开头。\n"
        + "\n两个例子，只学拆法，不要照抄字句：\n"
        + "他写“把买大的鞋退了” → 在订单里提交退货，选好上门取件时间(3)；鞋装回原盒，吊牌放进去，封上箱子(5)；把箱子交给取件的人，拿到运单号(3)。\n"
        + "他写“写周报” → 打开周报文档，写上本周日期(1)；翻看本周聊天和提交记录，列出做过的事，不修饰(8)；从中选出 3 件，每件补 1 句结果(8)；写下周要做的 2 件事(4)；发给组长(1)。\n"
        + "\n有一种情况先不拆，改成问他：话里有一个名字或缩写，你不确定指什么，记忆里也没有，而且猜错了整个拆法就错了。只问一句，直接问，不超过 40 个字。凭常识能猜准的不要问，时间、偏好、细节不要问。\n"
        + "\ntitle 是任务名，直白，不超过 14 个字。"
        + "who 是对他的称呼，会写成“致... 某某者，”：3 到 6 个字，从这件事里取一个看得见的画面，以“者”结尾，不带褒贬，例如“书页未合者”“碗在水槽者”。\n"
        + "remember 是值得长期记住的事，每条一行，写成离开这次对话也看得懂的一句话，例如“周报：写在飞书文档，周五发给组长”。只记他亲口说的、以后还用得上的；记忆里已有的、只跟今天有关的、你猜的，都不记。没有就留空。\n"
        + "\n只输出 JSON。goal 写在最前面，用一句话写这件事做完是什么样子。\n"
        + "拆：{\"tasks\":[{\"goal\":\"\",\"title\":\"\",\"who\":\"\",\"steps\":[{\"x\":\"\",\"m\":2}]}],\"remember\":[]}\n"
        + "问：{\"ask\":\"\"}";

    private static final String SPLIT = RULE
        + "\n他做不动其中一步。把这一步换成 2 到 3 个更小的步骤，合起来正好做完这一步，不重复前面做过的，也不做后面的。\n"
        + "先判断他为什么做不动：太大，就只切出最前面的一小块；不知道怎么做，就把具体做法写进步骤里；太烦，就缩短到几分钟就停。\n"
        + "第一个新步骤 1 分钟以内，要比原来那步明显更容易动手，而且真的是那一步的开头。\n"
        + "只输出 JSON：{\"steps\":[{\"x\":\"\",\"m\":1}]}";

    private static String memory(Store st) { return "记忆：\n" + (st.mem().isEmpty() ? "（空）" : st.mem()) + "\n\n"; }

    /** 返回 {tasks, remember}，或者 {ask}：有个名字它不认识，要先问一句 */
    static JSONObject plan(Store st, String what) throws Exception {
        String now = new SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(new Date());
        boolean asked = what.contains("\n问：");                  // 已经问过一次，这次一定要拆
        return json(st.p, PLAN, memory(st) + "现在是" + now + "。他写的话：\n" + what
            + (asked ? "\n\n你已经问过了，“答：”后面是他的回答。不要再问，按已有的信息拆。" : ""), "tasks", !asked, "high");
    }

    static JSONArray split(Store st, JSONObject task, String step) throws Exception {
        StringBuilder all = new StringBuilder();
        JSONArray s = task.getJSONArray("steps");
        for (int k = 0; k < s.length(); k++) all.append(k + 1).append(". ").append(s.getJSONObject(k).optString("x"))
            .append(k < task.optInt("i") ? "（已做完）" : "").append('\n');
        return json(st.p, SPLIT, memory(st) + "任务：" + task.optString("title") + "\n全部步骤：\n" + all + "他做不动的是这一步：" + step,
            "steps", false, "low").getJSONArray("steps");
    }

    /** LLM 没按 JSON 回答时再问一次，还不行就报错 */
    private static JSONObject json(SharedPreferences p, String system, String user, String field, boolean mayAsk, String effort) throws Exception {
        for (int k = 0; ; k++) {
            String r = call(p, system, user, effort);
            try {
                JSONObject o = new JSONObject(r.substring(r.indexOf('{'), r.lastIndexOf('}') + 1));
                if (mayAsk && !o.optString("ask").trim().isEmpty() || o.getJSONArray(field).length() > 0) return o;
            } catch (Exception ignored) { }
            if (k == 1) throw new Exception("LLM 答非所问，再试一次或换个模型。");
        }
    }

    /** effort 是 DeepSeek 的思考程度：low 或 high；空的表示不思考。别家接口不带这两个参数 */
    static String call(SharedPreferences p, String system, String user, String effort) throws Exception {
        String base = p.getString("base", ""), key = p.getString("key", ""), model = p.getString("model", "");
        if (base.isEmpty() || model.isEmpty()) throw new Exception("尚未填写 LLM 接口。");
        String url = base.replaceAll("/+$", "");
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";

        JSONObject body = new JSONObject().put("model", model).put("messages", new JSONArray()
            .put(new JSONObject().put("role", "system").put("content", system))
            .put(new JSONObject().put("role", "user").put("content", user)));
        if (url.contains("deepseek.com")) {
            body.put("thinking", new JSONObject().put("type", effort.isEmpty() ? "disabled" : "enabled"));
            if (!effort.isEmpty()) body.put("reasoning_effort", effort);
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
