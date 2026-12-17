package app.prism.sms;

import android.content.*;
public class MmsNotice extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Messages.notify(c, "Multimedia message", "Prism currently supports SMS only.", -1, -1);
    }
}
