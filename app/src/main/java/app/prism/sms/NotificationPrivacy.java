package app.prism.sms;

import android.Manifest;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import java.util.concurrent.atomic.AtomicBoolean;

/** The notification policy applies independently of previews inside the inbox. */
final class NotificationPrivacy {
    static final String[] LABELS={"Private","Sender only","Full message"};
    private static final String SETTING="notificationPreview";
    private static final AtomicBoolean refresh=new AtomicBoolean(true);

    private NotificationPrivacy() {}

    static int mode(Context c) {
        int value=c.getSharedPreferences("Main",Context.MODE_PRIVATE).getInt(SETTING,2);
        return value>=0 && value<LABELS.length ? value : 0;
    }
    static boolean showSender(Context c) { return mode(c)>0; }
    static boolean showBody(Context c) { return mode(c)==2; }
    static boolean canRead(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_SMS)==PackageManager.PERMISSION_GRANTED
            && Messages.isDefault(c);
    }
    static boolean unlocked(Context c) {
        KeyguardManager keyguard=c.getSystemService(KeyguardManager.class);
        return keyguard!=null && !keyguard.isDeviceLocked();
    }
    static boolean needsRefresh() { return refresh.getAndSet(false); }
    static void requestRefresh() { refresh.set(true); }

    static void setMode(Context c,int choice) {
        if (choice<0 || choice>=LABELS.length) throw new IllegalArgumentException();
        synchronized (NotificationActions.class) {
            int old=mode(c);
            if (choice==old) return;
            c.getSharedPreferences("Main",Context.MODE_PRIVATE).edit().putInt(SETTING,choice).apply();
            // Older notifications (including RemoteInput history) cannot be redacted in place.
            if (choice<old) {
                c.getSystemService(NotificationManager.class).cancelAll();
                refresh.set(true);
            }
        }
    }

    static void accessLost(Context c) {
        synchronized (NotificationActions.class) {
            refresh.set(true);
            c.getSystemService(NotificationManager.class).cancelAll();
        }
        SmsReminders.removeLegacyText(c);
    }
}
