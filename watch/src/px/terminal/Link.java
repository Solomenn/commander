package px.terminal;

import android.app.*;
import android.content.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.*;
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
    static volatile Runnable changed = () -> { };

    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final ExecutorService llm = Executors.newSingleThreadExecutor();
    private Store st;
    private Thread loop;
    private volatile boolean stop;
    private volatile long lastLine;
    private volatile HttpURLConnection conn;
    private PowerManager.WakeLock cpu;

    static void start(Context c) { c.startForegroundService(new Intent(c, Link.class)); }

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
        if (loop == null) { loop = new Thread(this::run, "link"); loop.start(); }
        else if (SystemClock.elapsedRealtime() - lastLine > 100000) { cpu.acquire(20000); reconnect(); }
        return START_STICKY;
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
                case "hi": send(new JSONObject().put("t", "on").put("m", st.p.getString("model", ""))); break;
                case "say": arrive(id, x); break;
                case "ask": llm.execute(() -> {
                    try { arrive(id, Llm.write(st.p, x)); } catch (Exception e) { state(id, "err", why(e)); }
                }); break;
                case "cfg":
                    SharedPreferences.Editor e = st.p.edit().putString("base", m.optString("base").trim()).putString("model", m.optString("model").trim());
                    if (!m.optString("key").isEmpty()) e.putString("key", m.optString("key").trim());
                    e.apply();
                    llm.execute(() -> {
                        try { Llm.write(st.p, "喝一口水"); state(id, "ok", st.p.getString("model", "")); }
                        catch (Exception ex) { state(id, "err", why(ex)); }
                    });
            }
        } catch (Exception ignored) { }                                // 解不开的消息不是配对设备发的
    }

    private static String why(Exception e) {
        if (e instanceof java.net.UnknownHostException) return "手表连不上这个 LLM 地址";
        if (e instanceof java.net.SocketTimeoutException) return "LLM 太久没有回应";
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private void arrive(String id, String text) {
        if (text.trim().isEmpty()) return;
        st.push(id, text.trim());
        state(id, "got", text.trim());
        PowerManager.WakeLock scr = getSystemService(PowerManager.class).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "px:screen");
        scr.acquire(8000);
        getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(
            new long[]{0, 90, 70, 90, 70, 260, 500, 90, 70, 90, 70, 260, 500, 90, 70, 90, 70, 260}, -1));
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
