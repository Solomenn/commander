package px.terminal;

import android.app.*;
import android.content.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 一直连着中转服务，收 iPhone / Mac 发来的消息，再把结果发回去。 */
public final class Link extends Service {
    static volatile boolean online;
    static volatile String fail = "";                         // 手表上点“解读”没成的原因，画面显示一次后清空
    static volatile boolean splitting;                        // 正在让 LLM 把点了“解读”的一步拆小
    static volatile Runnable changed = () -> { };

    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final ExecutorService llm = Executors.newSingleThreadExecutor();
    private Store st;
    private Thread loop;
    private volatile boolean stop;
    private volatile long lastLine;
    private volatile HttpURLConnection conn;
    private PowerManager.WakeLock cpu;

    static void start(Context c) { act(c, "wake", ""); }

    /** 让服务做一件事。what：wake 确认连接并检查提醒；sync 任务表变了，告诉 iPhone 和 Mac；stuck 把编号是 arg 的一步拆小 */
    static void act(Context c, String what, String arg) {
        if (what.equals("stuck")) splitting = true;
        c.startForegroundService(new Intent(c, Link.class).putExtra("what", what).putExtra("arg", arg));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        st = Store.get(this);
        cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "px:msg");
        cpu.setReferenceCounted(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("link", "接收中", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel in = new NotificationChannel("in", "指令", NotificationManager.IMPORTANCE_HIGH);
        in.enableVibration(false);
        in.setSound(null, null);
        nm.createNotificationChannel(in);
        startForeground(1, new Notification.Builder(this, "link").setSmallIcon(R.drawable.icon)
            .setContentTitle("指令终端").setContentIntent(openMain()).build());
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { reconnect(); }
        });
    }

    @Override public int onStartCommand(Intent i, int f, int id) {
        getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 600000, PendingIntent.getBroadcast(this, 0, new Intent(this, Wake.class), 0));
        String what = i == null || i.getStringExtra("what") == null ? "wake" : i.getStringExtra("what");
        if (what.equals("sync")) sync();
        if (what.equals("stuck")) stuck(i.getStringExtra("arg"), "");
        if (Tasks.nudge(st)) announce();
        alarm();
        if (loop == null) { loop = new Thread(this::run, "link"); loop.start(); }
        else if (SystemClock.elapsedRealtime() - lastLine > 100000) { cpu.acquire(20000); reconnect(); }
        return START_STICKY;
    }

    /** 按任务表里定好的时间设下一次提醒的闹钟 */
    private void alarm() {
        AlarmManager am = getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(this, 1, new Intent(this, Wake.class).setAction("nudge"), 0);
        long at = Tasks.step(st) == null ? 0 : Tasks.nudgeAt(st);
        if (at == 0) am.cancel(pi); else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
    }

    /** 任务表变了：发给 iPhone 和 Mac，重设闹钟，刷新手表画面 */
    private void sync() {
        try {
            java.util.List<JSONArray> ps = Tasks.parts(st);
            for (int k = 0; k < ps.size(); k++) send(new JSONObject().put("t", "tasks").put("rev", st.p.getInt("rev", 0))
                .put("k", k).put("n", ps.size()).put("a", ps.get(k)).put("pause", Tasks.paused(st)));
        } catch (Exception ignored) { }
        alarm();
        changed.run();
    }

    /** 把编号是 s 的一步拆小。id 是 iPhone 或 Mac 发来的消息编号；手表上点的没有编号 */
    private void stuck(String s, String id) {
        splitting = true;
        changed.run();
        llm.execute(() -> {
            try {
                JSONObject now = Tasks.step(st);
                if (now == null || !now.optString("s").equals(s)) { sync(); return; }
                Tasks.replace(st, s, Llm.split(st.p, Tasks.head(st), now.optString("x")));
                splitting = false;
                sync();
                if (!id.isEmpty()) announce();
            } catch (Exception e) { if (id.isEmpty()) fail = why(e); state(id, "err", why(e)); }
            finally { splitting = false; changed.run(); }
        });
    }

    @Override public void onDestroy() { stop = true; reconnect(); out.shutdown(); llm.shutdown(); }

    private void reconnect() {
        HttpURLConnection c = conn;
        new Thread(() -> { if (c != null) c.disconnect(); }).start();
        Thread t = loop;
        if (t != null) t.interrupt();
    }

    private void setOnline(boolean b) { if (online != b) { online = b; changed.run(); } }

    private void run() {
        int wait = 1;
        while (!stop) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(st.relay() + "/" + st.topic()
                    + "/json?since=" + st.p.getLong("since", 0)).openConnection();
                conn = c;
                c.setConnectTimeout(15000);
                c.setReadTimeout(100000);             // 中转服务每 45 秒左右发一次心跳，100 秒没动静就算断了
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                for (String line; !stop && (line = r.readLine()) != null; ) {
                    lastLine = SystemClock.elapsedRealtime();
                    wait = 1;
                    setOnline(true);
                    JSONObject o = new JSONObject(line);
                    if (o.getString("event").equals("message")) { cpu.acquire(100000); message(o); }
                }
            } catch (Exception ignored) {
            } finally { HttpURLConnection c = conn; if (c != null) c.disconnect(); }
            setOnline(false);
            if (stop) return;
            try { Thread.sleep(wait * 1000L); } catch (InterruptedException e) { wait = 1; }
            wait = Math.min(wait * 2, 60);
        }
    }

    private void message(JSONObject env) {
        String mid = env.optString("id");
        ArrayList<String> seen = new ArrayList<>(Arrays.asList(st.p.getString("seen", "").split(",")));
        if (seen.contains(mid)) return;
        seen.add(mid);
        while (seen.size() > 60) seen.remove(0);
        st.p.edit().putString("seen", String.join(",", seen)).putLong("since", env.optLong("time")).apply();

        try {
            JSONObject m = new JSONObject(st.open(env.getString("message")));
            if (!m.optString("f").equals("c")) return;                 // 手表自己发的，跳过
            String id = m.optString("id"), x = m.optString("x");
            if (!st.p.getBoolean("paired", false)) { st.p.edit().putBoolean("paired", true).apply(); changed.run(); }
            switch (m.optString("t")) {
                case "hi":
                    send(new JSONObject().put("t", "on").put("id", id).put("m", st.p.getString("model", "")));
                    if (m.optInt("rev", -1) != st.p.getInt("rev", 0)) sync();
                    break;
                case "say": if (!x.trim().isEmpty()) { st.push(id, x.trim()); state(id, "got", ""); announce(); } break;
                case "plan": llm.execute(() -> {
                    try {
                        boolean free = Tasks.head(st) == null;
                        Tasks.add(st, Llm.plan(st.p, x));
                        state(id, "ok", "");
                        sync();
                        if (free) announce();                          // 手上有任务时不打断，新任务排在后面
                    } catch (Exception e) { state(id, "err", why(e)); }
                }); break;
                case "done":
                    boolean moved = Tasks.done(st, m.optString("s"));
                    sync();                                            // 没有这一步时也回一份任务表，让网页对上
                    if (moved) announce();
                    break;
                case "stuck": stuck(m.optString("s"), id); break;
                case "first": Tasks.first(st, x); sync(); announce(); break;
                case "del": Tasks.remove(st, x); sync(); break;
                case "pause": Tasks.pause(st, m.optBoolean("v")); sync(); break;
                case "cfg":
                    SharedPreferences.Editor e = st.p.edit().putString("base", m.optString("base").trim()).putString("model", m.optString("model").trim());
                    if (!m.optString("key").isEmpty()) e.putString("key", m.optString("key").trim());
                    e.apply();
                    llm.execute(() -> {
                        try { Llm.call(st.p, "只回一个字。", "好"); state(id, "ok", st.p.getString("model", "")); }
                        catch (Exception ex) { state(id, "err", why(ex)); }
                    });
            }
        } catch (Exception ignored) { }                                // 解不开的消息不是配对设备发的
    }

    private static String why(Exception e) {
        if (e instanceof java.net.UnknownHostException) return "手表连不上这个 LLM 地址，检查地址和网络。";
        if (e instanceof java.net.SocketTimeoutException) return "LLM 没有回应，再试一次。";
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    /** 亮屏、震动、打开画面。没有要看的东西时不动 */
    private void announce() {
        if (st.peek() == null && Tasks.step(st) == null) return;
        PowerManager.WakeLock scr = getSystemService(PowerManager.class).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "px:screen");
        scr.acquire(8000);
        getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(new long[]{0, 90, 70, 90, 70, 260, 500, 90, 70, 90, 70, 260}, -1));
        getSystemService(NotificationManager.class).notify(2, new Notification.Builder(this, "in").setSmallIcon(R.drawable.icon)
            .setContentTitle("指令已送达").setCategory(Notification.CATEGORY_CALL).setAutoCancel(true)
            .setContentIntent(openMain()).setFullScreenIntent(openMain(), true).build());
        try { startActivity(new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
        changed.run();
    }

    private PendingIntent openMain() {
        return PendingIntent.getActivity(this, 0, new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0);
    }

    private void state(String id, String s, String x) {
        try { send(new JSONObject().put("t", "st").put("id", id).put("s", s).put("x", x)); } catch (Exception ignored) { }
    }

    private void send(JSONObject m) { post(this, out, m); }

    /** 加密后发给中转服务；失败时隔几秒再试，最多 5 次。 */
    static void post(Context ctx, ExecutorService ex, JSONObject m) {
        Store s = Store.get(ctx);
        ex.execute(() -> {
            for (int k = 0; k < 5; k++) {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(s.relay() + "/" + s.topic()).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(15000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.getOutputStream().write(s.seal(m.put("f", "w").toString()).getBytes(StandardCharsets.UTF_8));
                    if (c.getResponseCode() == 200) return;
                } catch (Exception ignored) {
                } finally { if (c != null) c.disconnect(); }
                SystemClock.sleep(2000L * (k + 1));
            }
        });
    }
}
