package px.timer;

import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 计时的记录，存在手表上，一天一个文件 log/20261228.json，里面一次计时一行：
 * t 叫什么，at 几点结束，ms 走了多少毫秒（合上双目的不算），g 走着的一段一段 [从几点, 到几点]，x 有就是没走完、被终止的。
 */
final class Log {
    static final int LEAST = 10000;                   // 走了不到 10 秒的不记，多半是点错了
    static volatile int stamp;                                // 记过几次；画面看它变没变，决定要不要重新读
    private final File dir;
    Log(android.content.Context c) { dir = new File(c.getFilesDir(), "log"); }

    static String day(long t) { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(t)); }

    JSONArray read(String day) {
        try { return new JSONArray(new String(Files.readAllBytes(new File(dir, day + ".json").toPath()), StandardCharsets.UTF_8)); } catch (Exception e) { return new JSONArray(); }
    }
    /** 有记录的日子，新的在前 */
    List<String> days() {
        List<String> l = new ArrayList<>();
        String[] f = dir.list();
        if (f != null) for (String x : f) if (x.matches("\\d{8}\\.json")) l.add(x.substring(0, 8));
        l.sort(Collections.reverseOrder());
        return l;
    }
    /** 记一次，返回记了多少毫秒；太短没记就是 0 */
    long add(String name, JSONArray g, long at, boolean cut) {
        long ms = 0;
        for (int k = 0; k < g.length(); k++) ms += g.optJSONArray(k).optLong(1) - g.optJSONArray(k).optLong(0);
        if (ms < LEAST) return 0;
        try {
            JSONObject o = new JSONObject().put("t", name).put("at", at).put("ms", ms).put("g", g);
            if (cut) o.put("x", 1);
            dir.mkdirs();
            File f = new File(dir, day(at) + ".json"), n = new File(dir, "new");      // 先写到旁边再换过去，写一半没电也不坏
            Files.write(n.toPath(), read(day(at)).put(o).toString().getBytes(StandardCharsets.UTF_8));
            n.renameTo(f);
            stamp++;
        } catch (Exception ignored) { }
        return ms;
    }

    /** 25分、1小时5分、40秒 */
    static String span(long ms) {
        long m = Math.round(ms / 60000.0);
        return ms < 60000 ? ms / 1000 + "秒" : m < 60 ? m + "分" : m / 60 + "小时" + (m % 60 > 0 ? m % 60 + "分" : "");
    }
    /** t 是 day 那天的第几个小时，9.5 是 9 点半；前一天的算 0 */
    static float hour(long t, String day) {
        if (!day(t).equals(day)) return 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f + c.get(Calendar.SECOND) / 3600f;
    }
}
