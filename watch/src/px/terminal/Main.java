package px.terminal;

import android.app.Activity;
import android.app.Dialog;
import android.app.NotificationManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Vibrator;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class Main extends Activity {
    private Screen screen;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Store st = Store.get(this);
        screen = new Screen(this, st);
        setContentView(screen);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);      // 开着指令终端时屏幕不自己熄，锁屏和充电画面就不会盖上来；退出应用后照旧
        Link.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        Link.front = true;
        Link.changed = () -> runOnUiThread(this::refresh);
        refresh();
    }

    @Override protected void onPause() {
        Link.front = !getSystemService(android.os.PowerManager.class).isInteractive();      // 是熄屏，还是他自己退出去的
        Link.changed = () -> { }; screen.pause(); super.onPause();
    }
    @Override public void onBackPressed() { if (!screen.home() && !screen.locked()) super.onBackPressed(); }

    private void refresh() {
        screen.refresh();
        getSystemService(NotificationManager.class).cancel(2);
    }

    private final java.util.Map<String, String> drafts = new java.util.HashMap<>();      // 写到一半退出来的话，下次打开同一个地方接着写

    /** 打开输入框，用手表自己的输入法写。ask 是 LLM 的提问，新写一件事时是空的；写好后交给 done */
    void write(String ask, java.util.function.Consumer<String> done) { write(ask, ask, ask.isEmpty() ? "纺织" : "答", "_", done); }

    /** 微调编号是 id 的任务：说要怎么改 */
    void tune(String id, java.util.function.Consumer<String> done) { write("微调" + id, "微调", "改", "_", done); }

    /** 用滚轮选几点；was 是原来的时间，从 0 点起的分钟数 */
    void clock(int was, java.util.function.IntConsumer done) {
        Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Wheel w = new Wheel(this, was, c -> { d.dismiss(); done.accept(c); }, d::dismiss);
        d.setContentView(w);
        d.show();
        w.requestFocus();
    }

    /** key：写到一半的话按它存 */
    private void write(String key, String ask, String say, String hint, java.util.function.Consumer<String> done) {
        float u = getResources().getDisplayMetrics().widthPixels / 466f;
        Typeface pixel = Typeface.createFromAsset(getAssets(), "pixel.otf");
        Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        LinearLayout l = new LinearLayout(this) {              // 向右滑：退出，写了一半的话留着
            private float x, y;
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent m) {
                if (m.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) { x = m.getX(); y = m.getY(); }
                return m.getActionMasked() == android.view.MotionEvent.ACTION_MOVE && m.getX() - x > 40 * u && m.getX() - x > 1.5f * Math.abs(m.getY() - y);
            }
            @Override public boolean onTouchEvent(android.view.MotionEvent m) {
                if (m.getActionMasked() == android.view.MotionEvent.ACTION_UP && m.getX() - x > getWidth() * .2f && m.getX() - x > 1.5f * Math.abs(m.getY() - y)) d.dismiss();
                return true;
            }
        };
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setBackgroundColor(Color.BLACK);
        l.setPadding(Math.round(70 * u), Math.round(80 * u), Math.round(70 * u), Math.round(40 * u));
        TextView q = new TextView(this);
        q.setText(ask);
        q.setVisibility(ask.isEmpty() ? View.GONE : View.VISIBLE);
        EditText e = new EditText(this);
        e.setMaxLines(4);
        e.setHint(hint);
        boolean[] sent = {false};
        d.setOnDismissListener(x -> drafts.put(key, sent[0] ? "" : e.getText().toString()));
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(ask.isEmpty() ? 600 : 200)});
        e.setText(drafts.getOrDefault(key, ""));
        e.setSelection(e.length());
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setHorizontallyScrolling(false);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        TextView ok = new TextView(this);
        ok.setText(say);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(Math.round(30 * u), Math.round(20 * u), Math.round(30 * u), Math.round(20 * u));
        TextView back = new TextView(this);
        back.setText("返回");
        back.setPadding(Math.round(30 * u), Math.round(20 * u), Math.round(30 * u), Math.round(20 * u));
        back.setOnClickListener(v -> d.dismiss());
        for (TextView t : new TextView[]{q, e, ok, back}) { t.setTypeface(pixel); t.setTextSize(TypedValue.COMPLEX_UNIT_PX, 36 * u); t.setTextColor(t == q ? 0xFF7DF0F5 : t == back ? 0xFF4FA9B6 : 0xFFD6FFFF); t.setHintTextColor(0xFF4FA9B6); }
        Runnable go = () -> {
            String x = e.getText().toString().trim();
            if (x.isEmpty()) return;
            sent[0] = true;
            d.dismiss();
            done.accept(x);
        };
        ok.setOnClickListener(v -> go.run());
        e.setOnEditorActionListener((v, a, k) -> { go.run(); return true; });
        l.addView(q);
        l.addView(e, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout keys = new LinearLayout(this);
        keys.setGravity(Gravity.CENTER);
        keys.addView(back);
        keys.addView(ok);
        l.addView(keys);
        d.setContentView(l);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        d.show();
        e.requestFocus();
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
