package app.prism.sms;

import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ScheduledSendReceiver extends BroadcastReceiver {
    static final String FIRE="app.prism.sms.SCHEDULED_FIRE";
    static final String SEND_NOW="app.prism.sms.SCHEDULED_SEND_NOW";
    static final String CANCEL="app.prism.sms.SCHEDULED_CANCEL";
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();

    private static PendingIntent alarmIntent(Context c,String id,int flags) {
        Intent fire=new Intent(c,ScheduledSendReceiver.class).setAction(FIRE)
            .setData(Uri.parse("prism://scheduled/"+Uri.encode(id))).putExtra("id",id);
        return PendingIntent.getBroadcast(c,id.hashCode(),fire,flags|PendingIntent.FLAG_IMMUTABLE);
    }

    static void schedule(Context c,String id,long at) {
        AlarmManager manager=c.getSystemService(AlarmManager.class);
        PendingIntent pending=alarmIntent(c,id,PendingIntent.FLAG_UPDATE_CURRENT);
        if (Build.VERSION.SDK_INT>=31 && manager.canScheduleExactAlarms()) {
            try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending); return; }
            catch (SecurityException denied) { /* Use the inexact alarm below. */ }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending);
    }

    static void disarm(Context c,String id) {
        try {
            PendingIntent pending=alarmIntent(c,id,PendingIntent.FLAG_NO_CREATE);
            if (pending!=null) { c.getSystemService(AlarmManager.class).cancel(pending); pending.cancel(); }
        } catch (RuntimeException unavailable) {
            // A stale alarm cannot send without the matching pending revision in storage.
            android.util.Log.w("PrismSMS","Scheduled alarm cleanup deferred");
        }
    }

    @Override public void onReceive(Context context,Intent intent) {
        String action=intent.getAction(),id=intent.getStringExtra("id");
        boolean reconcile=Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (!reconcile && (id==null || id.isEmpty())) return;
        PendingResult pending=goAsync();
        worker.execute(() -> {
            try {
                if (reconcile) ScheduledMessages.rescheduleAll(context);
                else if (FIRE.equals(action)) ScheduledMessages.fire(context,id);
                else if (Build.VERSION.SDK_INT>=31 && id.equals(intent.getStringExtra("revision"))
                        && !context.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                    ScheduledMessages.manualAction(context,id,action);
                }
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PrismSMS","Scheduled action unavailable");
            } finally { pending.finish(); }
        });
    }
}
