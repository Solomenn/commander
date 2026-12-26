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
        Link.start(this);
    }

    @Override protected void onResume() {
        super.onResume();
        Link.changed = () -> runOnUiThread(this::refresh);
        refresh();
    }

    @Override protected void onPause() { Link.changed = () -> { }; screen.pause(); super.onPause(); }
    @Override public void onBackPressed() { if (!screen.home() && !screen.locked()) super.onBackPressed(); }

    private void refresh() {
        screen.refresh();
        getSystemService(NotificationManager.class).cancel(2);
    }

    private String draft = "";                               // 写到一半退出来的那件事，下次打开接着写

    /** 打开输入框，用手表自己的输入法写。ask 是 LLM 的提问，新写一件事时是空的；写好后交给 done */
    void write(String ask, java.util.function.Consumer<String> done) {
        float u = getResources().getDisplayMetrics().widthPixels / 466f;
        Typeface pixel = Typeface.createFromAsset(getAssets(), "pixel.otf");
        Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setBackgroundColor(Color.BLACK);
        l.setPadding(Math.round(70 * u), Math.round(80 * u), Math.round(70 * u), Math.round(40 * u));
        TextView q = new TextView(this);
        q.setText(ask);
        q.setVisibility(ask.isEmpty() ? View.GONE : View.VISIBLE);
        EditText e = new EditText(this);
        e.setMaxLines(4);
        e.setHint("_");
        boolean[] sent = {false};
        if (ask.isEmpty()) { e.setText(draft); e.setSelection(e.length()); }
        d.setOnDismissListener(x -> { if (ask.isEmpty()) draft = sent[0] ? "" : e.getText().toString(); });
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(ask.isEmpty() ? 600 : 200)});
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setHorizontallyScrolling(false);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        TextView ok = new TextView(this);
        ok.setText(ask.isEmpty() ? "纺织" : "答");
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(Math.round(50 * u), Math.round(20 * u), Math.round(50 * u), Math.round(20 * u));
        for (TextView t : new TextView[]{q, e, ok}) { t.setTypeface(pixel); t.setTextSize(TypedValue.COMPLEX_UNIT_PX, 36 * u); t.setTextColor(t == q ? 0xFF7DF0F5 : 0xFFD6FFFF); t.setHintTextColor(0xFF4FA9B6); }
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
        l.addView(ok);
        d.setContentView(l);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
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
