package px.timer;

import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;

/** 到点叫他：设闹钟，到点亮屏、震动或响、打开画面。有倒计时或番茄钟在走时，留一条通知，系统就不会把它关掉 */
public final class Ring extends Service {
    static volatile Runnable changed = () -> { };
    private static final int MINUTE = 60000;                      // 没人点的话，震多久自己停
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable quiet = this::hush;
    static volatile boolean ringing;                          // 正在一直震
    /** 熄屏时屏上是指令计时吗：是，再亮屏就直接回到它，不停在锁屏或表盘；他自己退出去的，就不回。和指令终端一样 */
    static volatile boolean front;
    private final BroadcastReceiver lit = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (front) show(); }
    };

    /** what：check 看有没有到点的，重设闹钟；hush 别震了 */
    static void act(Context c, String what) { c.startForegroundService(new Intent(c, Ring.class).putExtra("what", what)); }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onCreate() { registerReceiver(lit, new IntentFilter(Intent.ACTION_SCREEN_ON)); }
    @Override public void onDestroy() { unregisterReceiver(lit); }

    @Override public int onStartCommand(Intent i, int f, int id) {
        Clock k = new Clock(this);
        int ring = k.check(Clock.now.getAsLong()), n = k.next();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("run", "计时中", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel in = new NotificationChannel("over", "到点", NotificationManager.IMPORTANCE_HIGH);
        in.enableVibration(false);
        in.setSound(null, null);
        nm.createNotificationChannel(in);
        Notification.Builder b = new Notification.Builder(this, "run").setSmallIcon(R.drawable.icon).setContentTitle("指令计时").setContentIntent(open());
        if (n >= 0) b.setWhen(k.due(n)).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true);
        startForeground(1, b.build());

        AlarmManager am = getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getForegroundService(this, 1, new Intent(this, Ring.class).putExtra("what", "check"), PendingIntent.FLAG_UPDATE_CURRENT);
        if (n < 0) am.cancel(pi); else am.setAlarmClock(new AlarmManager.AlarmClockInfo(k.due(n), open()), pi);      // 闹钟这一级：熄屏省电时也准点

        if (i != null && "hush".equals(i.getStringExtra("what"))) hush();
        if (ring != Clock.SILENT) ring(ring == Clock.LONG);
        changed.run();
        if (n < 0) rest();
        return START_STICKY;
    }

    private void ring(boolean on) {
        on |= ringing;                                            // 另一种正在一直震：不打断
        h.removeCallbacks(quiet);
        PowerManager.WakeLock scr = getSystemService(PowerManager.class).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "px:timer");
        scr.acquire(on ? MINUTE : 8000);
        buzz(this, on);
        beep(this, on);
        ringing = on;
        if (on) h.postDelayed(quiet, MINUTE);
        getSystemService(NotificationManager.class).notify(2, new Notification.Builder(this, "over").setSmallIcon(R.drawable.icon).setContentTitle("指令计时")
            .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true).setContentIntent(open()).setFullScreenIntent(open(), true).build());
        show();
    }

    /** 把画面打开到最前面，锁屏上也能显示 */
    private void show() {
        try { startActivity(new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    /** 没有要等的了，就停；屏上还是指令计时的话先留着，等亮屏 */
    private void rest() { if (!ringing && !front) { stopForeground(true); stopSelf(); } }

    private static final AudioAttributes ALARM = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build();      // 闹钟这一级：开着勿扰也震、也响

    /** 震一遍，on 是一直震。力度看设置：重是最大力度；轻是力度小，每下只震一半时间；关是不震 */
    static void buzz(Context c, boolean on) {
        int v = new Clock(c).set("vib"), a = v == 1 ? 110 : 255;
        if (v == 0) return;
        long[] t = v == 1 ? new long[]{0, 45, 115, 45, 115, 130, 830} : new long[]{0, 90, 70, 90, 70, 260, 700};
        c.getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(t, new int[]{0, a, 0, a, 0, a, 0}, on ? 0 : -1), ALARM);
    }

    private static AudioTrack track;
    /** 响一遍，on 是一直响；设置里关着就不响。和震动一个节奏，哔声和指令终端的一样：四个很尖的高音叠在一起，95 毫秒，由弱变强 */
    static synchronized void beep(Context c, boolean on) {
        still();
        if (new Clock(c).set("snd") == 0) return;
        int sr = 22050, n = 95 * sr / 1000;
        int all = 1280 * sr / 1000;
        byte[] s = new byte[all * 2];                             // 一个点两个字节，低的在前
        for (int at : new int[]{0, 160, 320, 425}) for (int i = 0; i < n; i++) {
            float t = i / (float) n, v = t < .03f ? t * 10 : t < .45f ? .3f + (t - .03f) * 1.667f : t < .72f ? 1 : (1 - t) / .28f, x = 0;
            for (int f : new int[]{7300, 8200, 9200, 9750}) x += .16f * v * (float) Math.sin(2 * Math.PI * f * i / sr);
            int y = (int) (x * 30000), j = (at * sr / 1000 + i) * 2;
            s[j] = (byte) y;
            s[j + 1] = (byte) (y >> 8);
        }
        try {
            track = new AudioTrack.Builder().setAudioAttributes(ALARM).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.length)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build();
            track.write(s, 0, s.length);
            if (on) track.setLoopPoints(0, all, -1);
            track.play();
        } catch (Exception e) { still(); }                        // 放不出声：不能连累震动和亮屏
    }
    private static synchronized void still() { if (track != null) { try { track.release(); } catch (Exception ignored) { } track = null; } }

    private void hush() {
        h.removeCallbacks(quiet);
        getSystemService(NotificationManager.class).cancel(2);
        if (!ringing) return;
        ringing = false;
        getSystemService(Vibrator.class).cancel();
        still();
        if (new Clock(this).next() < 0) rest();
    }

    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0); }
}
