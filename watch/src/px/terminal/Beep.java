package px.terminal;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.Random;

/** 现场合成终端的声音。 */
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

    private void make(int head, int done, int me) { play(wave(head, done), me); }

    /** 和网页上一样的声音：字在乱码时机器一直响，哔声先疏后密，字全定住时连着四声。done 不到 600 是设置里试听，只哔哔两声 */
    static short[] wave(int head, int done) {
        float[] s = new float[(done + 640) * SR / 1000];
        if (done < 600) { beep(s, 0); beep(s, 106); }
        else {
            machine(s, done + 60);
            for (int at : new int[]{0, head / 2, head, head + (done - head) / 2}) beep(s, at);
            for (int k = 0; k < 4; k++) beep(s, done + 40 + k * 120);
        }
        short[] o = new short[s.length];
        for (int i = 0; i < s.length; i++) o[i] = (short) (Math.max(-1, Math.min(1, s[i])) * 30000);
        return o;
    }

    /** 一声哔：四个很尖的高音叠在一起，95 毫秒，由弱变强 */
    private static void beep(float[] s, int at) {
        int a = at * SR / 1000, n = 95 * SR / 1000;
        for (int i = 0; i < n && a + i < s.length; i++) {
            float t = i / (float) n, v = t < .03f ? t * 10 : t < .45f ? .3f + (t - .03f) * 1.667f : t < .72f ? 1 : (1 - t) / .28f;
            for (int f : new int[]{7300, 8200, 9200, 9750}) s[a + i] += .16f * v * (float) Math.sin(2 * Math.PI * f * i / SR);
        }
    }

    /** 机器声：两道窄的沙沙声，加上每 68 毫秒嗒一下 */
    private static void machine(float[] s, int ms) {
        Random r = new Random();
        int n = Math.min(s.length, ms * SR / 1000);
        for (int f : new int[]{2770, 5150}) {
            double w = 2 * Math.PI * f / SR, q = .985, y1 = 0, y2 = 0;     // 只让这个音高附近的杂音通过
            for (int i = 0; i < n; i++) {
                double y = (r.nextFloat() * 2 - 1) * .012 + 2 * q * Math.cos(w) * y1 - q * q * y2;
                y2 = y1; y1 = y;
                s[i] += (float) y * Math.min(1, (n - i) / (.05f * SR));
            }
        }
        for (int at = 20; at < ms - 30; at += 68) for (int i = 0, a = at * SR / 1000; i < 22 * SR / 1000 && a + i < n; i++)
            s[a + i] += .11f * (float) (Math.exp(-i / (.005 * SR)) * Math.sin(2 * Math.PI * 840 * i / SR));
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
