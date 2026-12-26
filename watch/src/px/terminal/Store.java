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

    static synchronized Store get(Context c) {
        if (one == null) one = new Store(c.getApplicationContext());
        return one;
    }

    private Store(Context c) {
        p = c.getSharedPreferences("px", 0);
        assets = c.getAssets();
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

    // ---- 还没收起的指令，先到先看 ----
    synchronized void push(String id, String text) {
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]"));
            a.put(new JSONObject().put("id", id).put("x", text));
            p.edit().putString("queue", a.toString()).putInt("rev", p.getInt("rev", 0) + 1).apply();
        } catch (Exception ignored) { }
    }

    /** 还没收起的指令，发给 iPhone 和 Mac。任务做完的那句话没有编号，不发 */
    synchronized JSONArray says() {
        JSONArray b = new JSONArray();
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]"));
            for (int k = 0; k < a.length(); k++) if (!a.getJSONObject(k).optString("id").isEmpty()) b.put(a.get(k));
        } catch (Exception ignored) { }
        return b;
    }

    synchronized boolean has(String id) {
        JSONArray a = says();
        for (int k = 0; k < a.length(); k++) if (a.optJSONObject(k).optString("id").equals(id)) return true;
        return false;
    }

    /** 收起编号是 id 的指令，不管是在哪一端收起的。本来就没有它时返回 false */
    synchronized boolean drop(String id) {
        try {
            JSONArray a = new JSONArray(p.getString("queue", "[]"));
            for (int k = 0; k < a.length(); k++) {
                JSONObject m = a.getJSONObject(k);
                if (id.isEmpty() || !m.optString("id").equals(id)) continue;
                a.remove(k);
                p.edit().putString("queue", a.toString()).putString("last", m.getString("x")).putInt("rev", p.getInt("rev", 0) + 1).apply();  // 待机时点一下能重看
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    synchronized JSONObject peek() {
        try { return new JSONArray(p.getString("queue", "[]")).optJSONObject(0); }
        catch (Exception e) { return null; }
    }

    // ---- 记忆：一份纯文字，每次纺织和拆小时交给 LLM；在 iPhone 和 Mac 上能看能改 ----
    // 以 [月-日] 开头的行是手表自动记的经过，只留最近 20 行；其余的行是他自己写的，或 LLM 从他的话里记下的。

    private static final int MEM_MAX = 6000, LOG_MAX = 20;

    String mem() { return p.getString("mem", ""); }

    /** 换成 iPhone 或 Mac 上改好的一份 */
    synchronized void setMem(String x) {
        x = x.trim();
        if (x.length() > MEM_MAX) x = x.substring(0, MEM_MAX);
        p.edit().putString("mem", x).putInt("mrev", p.getInt("mrev", 0) + 1).apply();
    }

    /** 记下 LLM 从他的话里挑出来的一行，加在经过的前面；已经有的不再记 */
    synchronized void learn(String line) {
        line = line.trim().replace('\n', ' ');
        String m = mem();
        if (line.isEmpty() || line.length() > 200 || line.startsWith("[") || ("\n" + m + "\n").contains("\n" + line + "\n")) return;
        int at = 0;
        for (String l : m.split("\n")) { if (isLog(l)) break; at += l.length() + 1; }
        at = Math.min(at, m.length());
        String head = m.substring(0, at).trim(), tail = m.substring(at).trim();
        setMem((head.isEmpty() ? "" : head + "\n") + line + (tail.isEmpty() ? "" : "\n" + tail));
    }

    /** 自动记一行经过，例如 [12-24] 已执行：hot20 第1题 */
    synchronized void log(String line) {
        String m = mem() + "\n[" + new java.text.SimpleDateFormat("MM-dd", java.util.Locale.CHINA).format(new java.util.Date()) + "] " + line;
        int extra = -LOG_MAX;
        for (String l : m.split("\n")) if (isLog(l)) extra++;
        StringBuilder b = new StringBuilder();
        for (String l : m.split("\n")) if (!isLog(l) || extra-- <= 0) b.append(l).append('\n');
        setMem(b.toString());
    }

    /** 撤回时去掉最后一行经过，前提是它说的就是这个任务 */
    synchronized void unlog(String title) {
        String m = mem(), l = m.substring(m.lastIndexOf('\n') + 1);
        if (isLog(l) && l.contains(title)) setMem(m.substring(0, m.length() - l.length()));
        try {                                                 // “已执行。此乃指令之意”还没看的话，也不用看了
            JSONArray a = new JSONArray(p.getString("queue", "[]")), b = new JSONArray();
            for (int k = 0; k < a.length(); k++) if (!a.getJSONObject(k).optString("id").isEmpty()) b.put(a.get(k));
            p.edit().putString("queue", b.toString()).apply();
        } catch (Exception ignored) { }
    }

    // ---- 设置，在 iPhone 和 Mac 上改 ----
    /** vib 震动：0 关 1 轻 2 重；snd 声音：0 关 1 开；nud 同一步最多提醒几次：0、1、3；lock 执行一步时锁屏：0 关 1 开 */
    int set(String k) { return p.getInt("set_" + k, k.equals("vib") ? 2 : k.equals("nud") ? 3 : 1); }

    JSONObject sets() throws Exception {
        JSONObject o = new JSONObject();
        for (String k : new String[]{"vib", "snd", "nud", "lock"}) o.put(k, set(k));
        return o;
    }

    private static boolean isLog(String l) { return l.matches("\\[\\d\\d-\\d\\d\\] .*"); }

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
