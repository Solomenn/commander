package px.terminal;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** 调用用户填的 LLM 接口（OpenAI 兼容的 /chat/completions）。 */
final class Llm {
    private static final String STYLE =
        "你是一台纺织指令的织机，向佩戴终端的人下达一条指令。\n"
        + "格式固定为：致... 某某者，指令正文。开头的“致...”用三个英文句点，后面空一格，“某某者”用六个字以内点出收到指令的人此刻的一个特征或处境。\n"
        + "正文两到四个短句，全文不超过 50 个字；语气冷静、确定、不解释原因；把普通的事写得具体到有些古怪，"
        + "给出明确的时间、数量、方位或先后顺序，让人能照着做，也能判断自己做没做到。\n"
        + "例：致... 书页未合者，今晚十点前读完第三章。合上书，把它转半圈，封底朝上放好。\n"
        + "对方给了事情时，指令必须真的让他去做那件事，不改动其中的时间、地点、数量；没给时，由你决定一件几分钟内能完成的小事。\n"
        + "不得要求任何危险（包括去高处、水边、马路上做动作）、违法、伤害自己或他人、打扰陌生人的行为。\n"
        + "只输出指令正文，不加引号、标题和说明。";

    static String write(SharedPreferences p, String hint) throws Exception {
        String base = p.getString("base", ""), key = p.getString("key", ""), model = p.getString("model", "");
        if (base.isEmpty() || model.isEmpty()) throw new Exception("还没有填 LLM 接口");
        String url = base.replaceAll("/+$", "");
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";

        JSONObject body = new JSONObject().put("model", model).put("messages", new JSONArray()
            .put(new JSONObject().put("role", "system").put("content", STYLE))
            .put(new JSONObject().put("role", "user").put("content",
                hint.trim().isEmpty() ? "没有指定的事。请下达一条指令。" : "要让他做的事：" + hint)));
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
            return t.length() > 400 ? t.substring(0, 400) : t;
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
