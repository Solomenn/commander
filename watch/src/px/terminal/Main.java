package px.terminal;

import android.app.Activity;
import android.app.NotificationManager;
import android.os.Bundle;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.MotionEvent;

public final class Main extends Activity {
    private Screen screen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Store st = Store.get(this);
        screen = new Screen(this, st);
        setContentView(screen);
        Link.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        Link.changed = () -> runOnUiThread(this::refresh);
        refresh();
    }

    @Override protected void onPause() { Link.changed = () -> { }; screen.pause(); super.onPause(); }
    @Override public void onBackPressed() { if (!screen.locked()) super.onBackPressed(); }

    private void refresh() {
        screen.refresh();
        getSystemService(NotificationManager.class).cancel(2);
    }

    void quiet() {
        getSystemService(Vibrator.class).cancel();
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
