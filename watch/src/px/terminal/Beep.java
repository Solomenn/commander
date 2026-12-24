package px.terminal;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.Random;

/** 现场合成蜂鸣声：破译时的碎响、正文开始定住时的两声、破译完的四声。 */
final class Beep {
    private static final int SR = 22050;
    private AudioTrack t;
    private int turn;                          // 每次破译或停止加一，过期的声音不再播

    /** head：正文开始定住的时刻；done：正文全部定住的时刻 */
    void decode(int head, int done) {
        stop();
        int me = turn;
        new Thread(() -> make(head, done, me)).start();       // 合成和开声道要花时间，不能卡住画面
    }

    private void make(int head, int done, int me) {
        short[] s = new short[(done + 500) * SR / 1000];
        Random r = new Random();
        for (int at = 0; at < done; at += 14 + r.nextInt(30)) tone(s, at, 2 + r.nextInt(5), 2000 + r.nextInt(6000), 2600);
        tone(s, head, 30, 1500, 7000);
        tone(s, head + 32, 40, 2500, 7000);
        for (int k = 0; k < 4; k++) tone(s, done + 60 + k * 80, 55, 1200, 7000);
        play(s, me);
    }

    private static void tone(short[] s, int at, int ms, int hz, int amp) {
        int a = at * SR / 1000, n = ms * SR / 1000;
        for (int i = 0; i < n && a + i < s.length; i++) s[a + i] = (short) ((i * 2L * hz / SR) % 2 == 0 ? amp : -amp);
    }

    private synchronized void play(short[] s, int me) {
        if (me != turn) return;
        try {
            t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(SR).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.length * 2).build();
            t.write(s, 0, s.length);
            t.play();
        } catch (Exception e) { t = null; }
    }

    synchronized void stop() { turn++; if (t != null) { try { t.release(); } catch (Exception ignored) { } t = null; } }
}
