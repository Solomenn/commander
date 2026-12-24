package px.terminal;

import android.app.Activity;
import android.app.NotificationManager;
import android.os.Bundle;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.WindowManager;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Main extends Activity {
    private Screen screen;
    private final ExecutorService out = Executors.newSingleThreadExecutor();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Store st = Store.get(this);
        screen = new Screen(this, st, id -> {
            try { Link.post(this, out, new JSONObject().put("t", "st").put("id", id).put("s", "read")); } catch (Exception ignored) { }
        });
        setContentView(screen);
        Link.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        Link.changed = () -> runOnUiThread(this::refresh);
        refresh();
    }

    @Override protected void onPause() { Link.changed = () -> { }; screen.pause(); super.onPause(); }
    @Override protected void onDestroy() { out.shutdown(); super.onDestroy(); }

    private void refresh() {
        screen.refresh();
        if (screen.busy()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getSystemService(NotificationManager.class).cancel(2);
    }

    void quiet() {
        getSystemService(Vibrator.class).cancel();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** OPPO 手表的表冠报的是鼠标滚轮（AXIS_VSCROLL），其他手表报 AXIS_SCROLL，两种都接。 */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL) {
            float v = e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
                ? e.getAxisValue(MotionEvent.AXIS_SCROLL) : e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            screen.scroll(-v * 48);
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }
}
