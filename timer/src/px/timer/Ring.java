package px.timer;

import android.app.*;
import android.content.*;
import android.media.AudioAttributes;
import android.os.*;

/** 到点叫他：设闹钟，到点亮屏、震动、打开画面。有倒计时或番茄钟在走时，留一条通知，系统就不会把它关掉 */
public final class Ring extends Service {
    static volatile Runnable changed = () -> { };
    private static final int MINUTE = 60000;                      // 没人点的话，震多久自己停
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable quiet = this::hush;
    private boolean ringing;

    /** what：check 看有没有到点的，重设闹钟；hush 别震了 */
    static void act(Context c, String what) { c.startForegroundService(new Intent(c, Ring.class).putExtra("what", what)); }

    @Override public IBinder onBind(Intent i) { return null; }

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
        if (n < 0 && !ringing) { stopForeground(true); stopSelf(); }
        return START_STICKY;
    }

    private void ring(boolean on) {
        on |= ringing;                                            // 另一种正在一直震：不打断
        h.removeCallbacks(quiet);
        PowerManager.WakeLock scr = getSystemService(PowerManager.class).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "px:timer");
        scr.acquire(on ? MINUTE : 8000);
        long[] t = {0, 90, 70, 90, 70, 260, 700};
        getSystemService(Vibrator.class).vibrate(VibrationEffect.createWaveform(t, new int[]{0, 255, 0, 255, 0, 255, 0}, on ? 0 : -1),
            new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());       // 闹钟这一级：开着勿扰也震
        ringing = on;
        if (on) h.postDelayed(quiet, MINUTE);
        getSystemService(NotificationManager.class).notify(2, new Notification.Builder(this, "over").setSmallIcon(R.drawable.icon).setContentTitle("指令计时")
            .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true).setContentIntent(open()).setFullScreenIntent(open(), true).build());
        try { startActivity(new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    private void hush() {
        h.removeCallbacks(quiet);
        getSystemService(NotificationManager.class).cancel(2);
        if (!ringing) return;
        ringing = false;
        getSystemService(Vibrator.class).cancel();
        if (new Clock(this).next() < 0) { stopForeground(true); stopSelf(); }
    }

    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0); }
}
