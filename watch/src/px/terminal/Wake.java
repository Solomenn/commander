package px.terminal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机时、以及每 10 分钟一次，确认接收服务还在跑。 */
public final class Wake extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { Link.start(c); }
}
