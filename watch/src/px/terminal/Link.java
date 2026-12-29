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
    static volatile Runnable changed = () -> { };

    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final ExecutorService llm = Executors.newSingleThreadExecutor();
    private Store st;
    private Thread loop;
    private volatile boolean stop;
    private volatile long lastLine;
    private volatile HttpURLConnection conn;
    /** 熄屏时屏上是指令终端吗：是，再亮屏就直接回到它，不停在锁屏或表盘；他自己退出去的，就不回 */
    static boolean front;
    private final BroadcastReceiver lit = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (front) show();
            if (!online || SystemClock.elapsedRealtime() - lastLine > 60000) { cpu.acquire(20000); reconnect(); }      // 中转服务每 45 秒左右发一次心跳：超过 60 秒没动静，就是熄屏时断了
        }
    };

    private PowerManager.WakeLock cpu, awake;                  // cpu：收到消息后别睡；awake：LLM 在想时别睡。分开两个，免得收到一条消息就把等 LLM 的时间改短
    private android.net.wifi.WifiManager.WifiLock wifi;       // LLM 在想时别关 Wi-Fi
    private final java.util.Set<String> dropped = java.util.concurrent.ConcurrentHashMap.newKeySet();   // iPhone 或 Mac 上点了不拆、不等的消息编号
    private final Beep beep = new Beep();

    static volatile String tuned = "";   // 手表上刚说完、改好了的任务编号，任务页据此给出撤回

    /** 问 LLM，一次要等几十秒。这期间手表不睡、不关 Wi-Fi；连接断了就等网络回来再问，最多问 3 次。他不要了就不再问 */
    private JSONObject steady(String id, java.util.concurrent.Callable<JSONObject> ask) throws Exception {
        try {
            for (int k = 1; ; k++) {
                net(id);
                awake.acquire(400000);
                wifi.acquire();
                long t = SystemClock.elapsedRealtime();
                try { return ask.call(); }
                catch (java.io.IOException e) {
                    android.util.Log.w("px", "第 " + k + " 次问 LLM，" + (SystemClock.elapsedRealtime() - t) / 1000 + " 秒后断了", e);      // adb logcat -s px 看得到
                    if (!online && (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException)) { k--; wifi.release(); awake.release(); Thread.sleep(3000); continue; }      // 根本没连出去，中转站也连不上：是手表没网，不算问过
                    if (k == 3 || e instanceof java.net.SocketTimeoutException || dropped.contains(id)) throw e;
                }
                Thread.sleep(2000);
                state(id, "got", "");                         // 网页从现在重新算等了多久
            }
        } finally { wifi.release(); awake.release(); }
    }

    /** 手表没网就等着，任务页上写“等手表连上网”，连上了再往下走；他不要了就不等 */
    private void net(String id) throws Exception {
        Plan p = plan(id);
        while (getSystemService(ConnectivityManager.class).getActiveNetwork() == null || !online) {
            if (dropped.contains(id)) throw new java.io.IOException();
            if (p != null && !p.off) { p.off = true; planTurn++; changed.run(); }
            Thread.sleep(1000);
        }
        if (dropped.contains(id)) throw new java.io.IOException();
        if (p != null && p.off) { p.off = false; planTurn++; changed.run(); }
    }

    /** 交给 LLM 拆：拆好了放进任务表；它要问就把提问发给三端 */
    private void think(String id, String x, String to) {
        state(id, "got", "");
        llm.execute(() -> {
            try {
                if (!to.isEmpty()) {                           // 微调：按他说的改 to 这个任务
                    JSONObject t = Tasks.find(st, to), step = Tasks.step(st);
                    if (t == null) throw new Exception("这个任务已经不在了。");
                    JSONObject o = steady(id, () -> Llm.tune(st, t, x));
                    if (dropped.contains(id)) return;
                    String ask = o.optString("ask").trim();
                    if (!ask.isEmpty()) { state(id, "ask", ask); if (plan(id) != null) plan(id).ask = ask; return; }
                    Tasks.tune(st, t, o);
                    plans.remove(plan(id));
                    if (id.startsWith("w")) tuned = to;
                    state(id, "ok", "");
                    sync();
                    JSONObject is = Tasks.step(st);
                    if (is != null && (step == null || !step.optString("s").equals(is.optString("s")))) announce();
                    return;
                }
                JSONObject was = Tasks.head(st);
                JSONObject o = steady(id, () -> Llm.plan(st, x));
                if (dropped.contains(id)) return;
                JSONArray got = o.optJSONArray("tasks");
                if (got == null || got.length() == 0) { String ask = o.getString("ask").trim(); state(id, "ask", ask); if (plan(id) != null) plan(id).ask = ask; return; }
                Tasks.add(st, got, x);
                plans.remove(plan(id));                       // 任务已经在表里了，“正在编织”那一行去掉
                state(id, "ok", "");
                sync();
                JSONObject is = Tasks.head(st);
                if (is != null && (was == null || !was.optString("id").equals(is.optString("id")))) announce();                          // 手上有任务时不打断，新任务排在后面
            } catch (Exception e) { state(id, "err", why(e)); if (plan(id) != null) plan(id).err = why(e); }
            finally { planTurn++; changed.run(); }
        });
    }

    /** 手表上开始纺织、答了提问或不拆了，告诉 iPhone 和 Mac */
    private void tell(String what, String x, Plan p) {
        try { send(new JSONObject().put("t", what).put("id", p == null ? "" : p.id).put("x", x).put("d", p == null ? "" : p.x).put("to", p == null ? "" : p.to)); } catch (Exception ignored) { }
    }

    /** 一件正在纺织的事，哪一端发起的都算。x 是原话；say 是交给 LLM 的话，答过提问的带着问和答；ask 是 LLM 的提问；off 是手表没网，等着；err 是没拆成的原因；to 是要微调的任务编号，空的就是新的事 */
    static final class Plan { String id, x, say, to = "", ask = "", err = ""; boolean off; }
    static final java.util.List<Plan> plans = new java.util.concurrent.CopyOnWriteArrayList<>();
    static volatile int planTurn;                             // 上面这些每变一次加一，任务页据此重排

    private static Plan plan(String id) { for (Plan p : plans) if (p.id.equals(id)) return p; return null; }

    /** 手表上写了一件事（ask 是空的），或答了 LLM 的提问 */
    static void weave(Context c, Plan was, String x) { weave(c, was, x, was == null ? "" : was.to); }

    /** to 不是空的：x 是要怎么改这个任务 */
    static void weave(Context c, Plan was, String x, String to) {
        Plan p = new Plan();
        p.to = to;
        p.id = "w" + SystemClock.elapsedRealtime();
        p.x = was == null ? x : was.x;
        p.say = was == null ? to.isEmpty() ? x + "\n粗细：" + "粗中细".charAt(Store.get(c).set("fine")) : x : x.isEmpty() ? was.say : was.say + "\n问：" + was.ask + "\n答：" + x;
        if (was != null) unweave(c, was);
        plans.add(p);
        planTurn++;
        act(c, "plan", p.id);
    }

    /** 不拆了，三端都去掉这一行 */
    static void unweave(Context c, Plan p) { plans.remove(p); planTurn++; act(c, "drop", p.id); }

    static void start(Context c) { act(c, "wake", ""); }

    /** 让服务做一件事。what：wake 确认连接并检查提醒；sync 任务表变了，告诉 iPhone 和 Mac */
    static void act(Context c, String what, String arg) {
        c.startForegroundService(new Intent(c, Link.class).putExtra("what", what).putExtra("arg", arg));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        st = Store.get(this);
        cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "px:msg");
        cpu.setReferenceCounted(false);
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "px:llm");
        awake.setReferenceCounted(false);
        wifi = ((android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "px:llm");
        wifi.setReferenceCounted(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("link", "接收中", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel in = new NotificationChannel("in", "指令", NotificationManager.IMPORTANCE_HIGH);
        in.enableVibration(false);
        in.setSound(null, null);
        nm.createNotificationChannel(in);
        startForeground(1, new Notification.Builder(this, "link").setSmallIcon(R.drawable.icon)
            .setContentTitle("指令终端").setContentIntent(openMain()).build());
        registerReceiver(lit, new IntentFilter(Intent.ACTION_SCREEN_ON));
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { reconnect(); }
        });
    }

    @Override public int onStartCommand(Intent i, int f, int id) {
        getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 600000, PendingIntent.getBroadcast(this, 0, new Intent(this, Wake.class), 0));
        String what = i == null || i.getStringExtra("what") == null ? "wake" : i.getStringExtra("what");
        if (what.equals("sync")) sync();
        String step = i == null ? "" : i.getStringExtra("arg");
        if (what.equals("drop")) { dropped.add(step); tell("drop", step, null); }
        Plan mine = what.equals("plan") ? plan(step) : null;
        if (mine != null) { tell("plan", mine.say, mine); think(mine.id, mine.say, mine.to); }
        int ring = Tasks.ring(st), late = Tasks.late(st);
        if (late > 0 || ring > 0) { sync(); changed.run(); }
        if (Tasks.nudge(st) || ring == 2) announce();
        else if (late == 2 && st.set("nud") > 0) buzz(this, 0, 120, 90, 120);   // 倒计时走完：短震两下
        alarm();
        sum();
        if (loop == null) { loop = new Thread(this::run, "link"); loop.start(); }
        else if (SystemClock.elapsedRealtime() - lastLine > 100000) { cpu.acquire(20000); reconnect(); }
        return START_STICKY;
    }

    /** 按任务表里定好的时间设下一次提醒的闹钟 */
    private void alarm() {
        AlarmManager am = getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(this, 1, new Intent(this, Wake.class).setAction("nudge"), 0);
        long at = Tasks.step(st) == null ? 0 : Tasks.nudgeAt(st), k = Tasks.dueAt(st);
        if (k > 0 && (at == 0 || k < at)) at = k;             // 提醒和倒计时，哪个先到先为哪个醒
        k = Tasks.ringAt(st);
        if (k > 0 && (at == 0 || k < at)) at = k;             // 固定时间的任务到点
        if (at == 0) am.cancel(pi); else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
    }

    /** 任务表变了：发给 iPhone 和 Mac，重设闹钟，刷新手表画面 */
    private void sync() { sync(""); }

    /** ack 是引起这次变化的消息编号，网页据此知道哪些操作手表已经做了 */
    private void sync(String ack) {
        try {
            java.util.List<String> ps = Tasks.parts(st);
            for (int k = 0; k < ps.size(); k++) send(new JSONObject().put("t", "tasks").put("rev", st.p.getInt("rev", 0))
                .put("k", k).put("n", ps.size()).put("z", ps.get(k)).put("pause", Tasks.paused(st)).put("ack", ack).put("set", st.sets()).put("fate", Tasks.fate(st)));
        } catch (Exception ignored) { }
        for (String d : new ArrayList<>(Log.dirty)) log(d);
        alarm();
        changed.run();
    }

    /** 把 d 发给 iPhone 和 Mac：d 是一天，就发那天做完的步骤；是一周、一月、一年，就发每天的记录或每月的合计，还有整段的合计。days 是有记录的日子 */
    private void log(String d) {
        Log.dirty.remove(d);
        try {
            JSONObject o = Character.isDigit(d.charAt(0)) ? Log.day(st, d) : Log.range(st, d);
            java.util.List<String> ps = Tasks.zip(o.put("days", new JSONArray(Log.days(st))).toString());
            String id = "l" + SystemClock.elapsedRealtime() + d;
            for (int k = 0; k < ps.size(); k++) send(new JSONObject().put("t", "log").put("id", id).put("d", d).put("k", k).put("n", ps.size()).put("z", ps.get(k)));
        } catch (Exception ignored) { }
    }

    private boolean summing;
    /** 过了一天，让 LLM 写前一天的总结。连不上时下次再试，LLM 出错最多试 3 次 */
    private void sum() {
        String d = Log.unsummed(st);
        if (d == null || summing || !online || st.p.getString("model", "").isEmpty() || st.p.getString("sumDay", "").equals(d) && st.p.getInt("sumTry", 0) >= 3) return;
        st.p.edit().putInt("sumTry", st.p.getString("sumDay", "").equals(d) ? st.p.getInt("sumTry", 0) + 1 : 1).putString("sumDay", d).apply();
        summing = true;
        cpu.acquire(120000);
        llm.execute(() -> {
            try { String x = Llm.sum(st, d); synchronized (Log.class) { Log.save(st, d, Log.day(st, d).put("sum", x)); } log(d); }
            catch (Exception ignored) { }
            summing = false;
        });
    }

    @Override public void onDestroy() { unregisterReceiver(lit); stop = true; reconnect(); out.shutdown(); llm.shutdown(); }

    private void reconnect() {
        HttpURLConnection c = conn;
        new Thread(() -> { if (c != null) c.disconnect(); }).start();
        Thread t = loop;
        if (t != null) t.interrupt();
    }

    private void setOnline(boolean b) { if (online != b) { online = b; changed.run(); if (b) again(); } }

    private static final java.util.List<JSONObject> unsent = new ArrayList<>();      // 断网时试了 5 次也没发出去的消息
    /** 连上了：没发出去的再发。任务表和每天的记录发现在最新的，别的原样发；回答“在不在”的过时了，不发 */
    private void again() {
        ArrayList<JSONObject> l;
        synchronized (unsent) { l = new ArrayList<>(unsent); unsent.clear(); }
        java.util.LinkedHashSet<String> acks = new java.util.LinkedHashSet<>(), days = new java.util.LinkedHashSet<>();
        for (JSONObject m : l) switch (m.optString("t")) {
            case "tasks": acks.add(m.optString("ack")); break;
            case "log": days.add(m.optString("d")); break;
            case "on": break;
            default: send(m);
        }
        for (String a : acks) sync(a);
        for (String d : days) log(d);
    }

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

    /** 网页拆好的任务切成几段发来：先一段段存着，收齐了拼起来解压，返回原来那条消息；没齐就返回 null */
    private JSONObject whole(JSONObject m) throws Exception {
        String k = "part." + m.optString("x") + ".";
        int n = m.optInt("n");
        st.p.edit().putString(k + m.optInt("k"), m.optString("z")).commit();
        StringBuilder b = new StringBuilder();
        for (int j = 0; j < n; j++) { String z = st.p.getString(k + j, ""); if (z.isEmpty()) return null; b.append(z); }
        SharedPreferences.Editor e = st.p.edit();
        for (int j = 0; j < n; j++) e.remove(k + j);
        e.apply();
        java.io.InputStream in = new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(android.util.Base64.decode(b.toString(), android.util.Base64.DEFAULT)));
        return new JSONObject(Llm.read(in));
    }

    private void message(JSONObject env) {
        JSONObject m;
        try { m = new JSONObject(st.open(env.getString("message"))); } catch (Exception e) { return; }   // 解不开的消息不是配对设备发的
        st.p.edit().putLong("since", env.optLong("time")).apply();
        if (!m.optString("f").equals("c")) return;                     // 手表自己发的，跳过
        String mid = m.optString("id");                                // 用消息自己的编号去重：中转站重发时，信封上的编号可能不同
        ArrayList<String> seen = new ArrayList<>(Arrays.asList(st.p.getString("seen", "").split(",")));
        if (seen.contains(mid)) return;
        seen.add(mid);
        while (seen.size() > 60) seen.remove(0);
        st.p.edit().putString("seen", String.join(",", seen)).apply();

        try {
            if (m.optString("t").equals("part")) { m = whole(m); if (m == null) return; }
            String id = m.optString("id"), x = m.optString("x");
            long at = m.optLong("at"), now = System.currentTimeMillis();
            if (at > now - 12 * 3600000L && at < now) Log.AT.set(at);
            if (!st.p.getBoolean("paired", false)) { st.p.edit().putBoolean("paired", true).apply(); changed.run(); }
            switch (m.optString("t")) {
                case "hi":
                    send(new JSONObject().put("t", "on").put("id", id).put("m", st.p.getString("model", "")).put("v", 6));       // 2：认识 back 和 seat；3：back 也管做完的固定任务；4：记每天做完的步骤；5：有周、月、年；6：收得下网页拆好的任务
                    Tasks.late(st);
                    if (m.optInt("rev", -1) != st.p.getInt("rev", 0)) sync();
                    break;
                case "drop": dropped.add(x); if (plan(x) != null) { plans.remove(plan(x)); planTurn++; changed.run(); } break;                   // 不拆了：LLM 还在想的话，想出来的也不要
                case "move":                                           // 网页上拖动排序；最前面换了任务才震动
                    if (Tasks.place(st, x, m.optInt("to"))) { sync(id); announce(); } else sync(id);
                    break;
                case "undo": Tasks.undo(st, x); sync(id); announce(); break;
                case "join": Tasks.join(st, x, m.optString("s")); sync(id); announce(); break;
                case "plan":
                    if (!m.optString("d").isEmpty()) { Plan p = new Plan(); p.id = id; p.x = m.optString("d"); p.say = x; p.to = m.optString("to"); plans.add(p); planTurn++; changed.run(); }
                    think(id, x, m.optString("to"));
                    break;
                case "done":
                    boolean moved = Tasks.done(st, m.optString("s"));
                    sync(id);                                          // 没有这一步时也回一份任务表，让网页对上
                    if (moved) announce();
                    break;
                case "first": Tasks.first(st, x); sync(id); announce(); break;
                case "time": Tasks.time(st, x, m.optString("s"), m.optInt("m", 5)); sync(id); break;
                case "go": Tasks.go(st, x, m.optString("s")); sync(id); announce(); break;
                case "del": Tasks.remove(st, x); sync(id); break;
                case "put":
                    JSONObject had = Tasks.step(st);
                    Tasks.put(st, m.getJSONArray("l"), m.has("tuned"));
                    sync(id);
                    JSONObject has = Tasks.step(st);
                    if (has != null && (had == null || !had.optString("s").equals(has.optString("s")))) announce();
                    break;
                case "untune": Tasks.untune(st, x); sync(id); break;
                case "back": Tasks.back(st, x, m.optString("s")); sync(id); announce(); break;
                case "seat": if (Tasks.seat(st, x, m.optString("s"), m.optInt("to"), m.optString("d")) && m.has("v")) Tasks.pause(st, m.optBoolean("v")); sync(id); announce(); break;
                case "clock": Tasks.clock(st, x, m.optInt("c", -1)); sync(id); break;
                case "pin": Tasks.pin(st, x, m.optBoolean("v")); sync(id); break;
                case "nap": Tasks.nap(st, x); sync(id); break;
                case "set":                                            // 改了震动或声音就当场试一下
                    Tasks.set(st, m.optString("k"), m.optInt("v"));
                    sync(id);
                    if (m.optString("k").equals("vib")) buzz(this, 0, 90, 70, 90, 70, 260);
                    if (m.optString("k").equals("snd")) beep.decode(0, 260);
                    break;
                case "log": log(x); break;                           // 网页要看这一天，或这一周、月、年
                case "used": Log.set(st, m.optString("d"), x, m.optInt("m", 1)); log(m.optString("d")); break;
                case "pause": Tasks.pause(st, m.optBoolean("v")); sync(id); break;
                case "cfg":
                    SharedPreferences.Editor e = st.p.edit().putString("base", m.optString("base").trim()).putString("model", m.optString("model").trim());
                    if (!m.optString("key").isEmpty()) e.putString("key", m.optString("key").trim());
                    e.apply();
                    llm.execute(() -> {
                        try { Llm.call(st.p, "只回一个字。", "好", ""); state(id, "ok", st.p.getString("model", "")); }
                        catch (Exception ex) { state(id, "err", why(ex)); }
                    });
            }
        } catch (Exception ignored) {
        } finally { Log.AT.remove(); }
    }

    private static String why(Exception e) {
        if (e instanceof java.net.UnknownHostException) return "手表连不上这个 LLM 地址，检查地址和网络。";
        if (e instanceof java.net.SocketTimeoutException) return "LLM 没有回应，再试一次。";
        if (e instanceof java.io.IOException) return "和 LLM 的连接断了，再试一次。";
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    /** 亮屏、震动、打开画面。没有要看的东西时不动 */
    private void announce() {
        if (st.peek() == null && Tasks.step(st) == null) return;
        PowerManager.WakeLock scr = getSystemService(PowerManager.class).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "px:screen");
        scr.acquire(8000);
        buzz(this, 0, 90, 70, 90, 70, 260, 500, 90, 70, 90, 70, 260);
        getSystemService(NotificationManager.class).notify(2, new Notification.Builder(this, "in").setSmallIcon(R.drawable.icon)
            .setContentTitle("指令已送达").setCategory(Notification.CATEGORY_CALL).setAutoCancel(true)
            .setContentIntent(openMain()).setFullScreenIntent(openMain(), true).build());
        show();
        changed.run();
    }

    /** 把画面打开到最前面，锁屏上也能显示 */
    private void show() {
        try { startActivity(new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    /** 震动：t 是停、震、停、震……各多少毫秒。90 毫秒以上的用最大力度，短的轻一些。按闹钟的级别震，手表开着勿扰或关了触感也震 */
    static void buzz(Context c, long... t) {
        int v = Store.get(c).set("vib");
        if (v == 0) return;
        int[] a = new int[t.length];
        t = t.clone();
        for (int k = 1; k < t.length; k += 2) {
            a[k] = t[k] >= 90 ? 255 : 110;
            if (v == 1) {                                     // 轻：力度小，长的只震一半时间，省下的算进后面的停顿
                a[k] = t[k] >= 90 ? 110 : 60;
                if (t[k] >= 90) { long cut = t[k] / 2; t[k] -= cut; if (k + 1 < t.length) t[k + 1] += cut; }
            }
        }
        c.getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(t, a, -1),
            new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build());
    }

    private PendingIntent openMain() {
        return PendingIntent.getActivity(this, 0, new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0);
    }

    private void state(String id, String s, String x) {
        try { send(new JSONObject().put("t", "st").put("id", id).put("s", s).put("x", x)); } catch (Exception ignored) { }
    }

    private void send(JSONObject m) { post(this, out, m); }

    /** 加密后发给中转服务；失败时隔几秒再试，最多 5 次；还不行就留着，连上了再发。 */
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
            synchronized (unsent) { unsent.add(m); if (unsent.size() > 200) unsent.remove(0); }
        });
    }
}
