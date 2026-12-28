package px.terminal;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 手表上保存的东西：配对密钥、LLM 设置、还没看的指令；以及消息的加密和解密。 */
final class Store {
    static final String PAGE = "https://solomenn.github.io/commander/";
    private static final SecureRandom RND = new SecureRandom();
    private static Store one;
    final SharedPreferences p;
    final android.content.res.AssetManager assets;
    final java.io.File logs;                                  // 每天做完的步骤，一天一个文件

    static synchronized Store get(Context c) {
        if (one == null) one = new Store(c.getApplicationContext());
        return one;
    }

    private Store(Context c) {
        p = c.getSharedPreferences("px", 0);
        assets = c.getAssets();
        logs = new java.io.File(c.getFilesDir(), "log");
        if (p.contains("mem")) p.edit().remove("mem").remove("mrev").remove("mrevSent").apply();     // 旧版的记忆：不用了，清掉
        if (!p.contains("secret")) {
            byte[] b = new byte[16];
            RND.nextBytes(b);
            p.edit().putString("secret", hex(b)).putLong("since", System.currentTimeMillis() / 1000).apply();
        }
    }

    String secret() { return p.getString("secret", ""); }
    String relay() { return p.getString("relay", "https://relay.riellen.top:8443"); }
    String topic() { return "px" + hex(sha("topic:" + secret())).substring(0, 32); }
    String pairUrl() { return PAGE + "#" + secret(); }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    private static byte[] sha(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** 明文 → base64(12 字节随机数 + AES-GCM 密文) */
    String seal(String plain) throws Exception {
        byte[] iv = new byte[12];
        RND.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sha("enc:" + secret()), "AES"), new GCMParameterSpec(128, iv));
        byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = Arrays.copyOf(iv, 12 + body.length);
        System.arraycopy(body, 0, all, 12, body.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    String open(String sealed) throws Exception {
        byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(sha("enc:" + secret()), "AES"), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }

    // ---- 任务做完的那句话，还没看的排在这里 ----
    synchronized void push(String id, String text) {
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]"));
            a.put(new JSONObject().put("id", id).put("x", text));
            p.edit().putString("queue", a.toString()).putInt("rev", p.getInt("rev", 0) + 1).apply();
        } catch (Exception ignored) { }
    }

    synchronized JSONObject peek() {
        try { return new JSONArray(p.getString("queue", "[]")).optJSONObject(0); }
        catch (Exception e) { return null; }
    }

    /** 撤回时：“已执行。此乃指令之意”还没看的话，也不用看了 */
    synchronized void unsay() {
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]")), b = new JSONArray();
            for (int k = 0; k < a.length(); k++) if (!a.getJSONObject(k).optString("id").isEmpty()) b.put(a.get(k));
            p.edit().putString("queue", b.toString()).apply();
        } catch (Exception ignored) { }
    }

    // ---- 设置，手表左滑出来的设置页、iPhone 和 Mac 上都能改 ----
    /** vib 震动：0 关 1 轻 2 重；snd 声音：0 关 1 开；nud 同一步最多提醒几次：0、1、3；lock 执行一步时锁屏：0 关 1 开；fine 纺织时拆多细：0 粗 1 中 2 细 */
    int set(String k) { return p.getInt("set_" + k, k.equals("vib") ? 2 : k.equals("nud") ? 3 : 1); }

    JSONObject sets() throws Exception {
        JSONObject o = new JSONObject();
        for (String k : new String[]{"vib", "snd", "nud", "lock", "fine"}) o.put(k, set(k));
        return o;
    }


    /** 去掉排在最前的一条 */
    synchronized void pop() {
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]"));
            if (a.length() == 0) return;
            a.remove(0);
            p.edit().putString("queue", a.toString()).apply();
        } catch (Exception ignored) { }
    }
}
