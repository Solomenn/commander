package px.timer;

import android.content.*;

/** 手表重新开机：没走完的接着走，重新设好到点的闹钟 */
public final class Wake extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { Ring.act(c, "check"); }
}
