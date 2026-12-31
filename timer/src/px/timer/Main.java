package px.timer;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

public final class Main extends Activity {
    private Face face;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        face = new Face(this);
        setContentView(face);
        lit();
    }
    /** 开着时屏幕自己熄不熄，看设置里的常亮 */
    void lit() {
        if (new Clock(this).set("lit") == 1) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    @Override protected void onResume() { super.onResume(); Ring.front = true; Ring.changed = () -> runOnUiThread(face::refresh); Ring.act(this, "check"); face.wake(); face.refresh(); }
    @Override protected void onPause() {
        Ring.front = !getSystemService(android.os.PowerManager.class).isInteractive();      // 是熄屏，还是他自己退出去的
        Ring.changed = () -> { }; face.cancel();
        if (!Ring.front) Ring.act(this, "check");             // 他退出去了：没有在走的，服务就停
        super.onPause();
    }

    @Override public void onBackPressed() { if (!face.back()) super.onBackPressed(); }

    /** 用手表自己的输入法写任务的名字，was 是已经写了的，写好交给 done；空着就是不要名字 */
    void name(String was, java.util.function.Consumer<String> done) {
        float u = getResources().getDisplayMetrics().widthPixels / 466f;
        Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setBackgroundColor(0xFF000000);
        l.setPadding(Math.round(80 * u), Math.round(90 * u), Math.round(80 * u), 0);
        EditText e = new EditText(this);
        e.setHint("_");
        e.setText(was);
        e.setSingleLine();
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(12)});
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        TextView ok = new TextView(this);
        ok.setText("确定");
        ok.setPadding(Math.round(40 * u), Math.round(24 * u), Math.round(40 * u), Math.round(24 * u));
        for (TextView t : new TextView[]{e, ok}) { t.setTypeface(Typeface.createFromAsset(getAssets(), "pixel.otf")); t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 36 * u); t.setGravity(Gravity.CENTER); t.setTextColor(0xFFD6FFFF); t.setHintTextColor(0xFF4FA9B6); }
        Runnable go = () -> { String x = e.getText().toString().trim(); d.dismiss(); done.accept(x); };
        ok.setOnClickListener(v -> go.run());
        e.setOnEditorActionListener((v, a, k) -> { go.run(); return true; });
        l.addView(e, new LinearLayout.LayoutParams(-1, -2));
        l.addView(ok);
        d.setContentView(l);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        d.show();
        e.setSelection(e.length());
        e.requestFocus();
    }

    /** OPPO 手表的表冠报的是鼠标滚轮（AXIS_VSCROLL），其他手表报 AXIS_SCROLL，两种都接 */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(e);
        face.crown(-e.getAxisValue(e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) ? MotionEvent.AXIS_SCROLL : MotionEvent.AXIS_VSCROLL));
        return true;
    }
}
