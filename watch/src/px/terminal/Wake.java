package px.terminal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机时、每 10 分钟一次、以及到了提醒时间，叫醒接收服务。 */
public final class Wake extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { Link.act(c, "wake", ""); }
}
