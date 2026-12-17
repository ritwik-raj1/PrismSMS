package app.prism.sms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ReminderReceiver extends BroadcastReceiver {
    static final String FIRE="app.prism.sms.REMINDER_FIRE";
    static final String SNOOZE="app.prism.sms.REMINDER_SNOOZE";
    static final String DONE="app.prism.sms.REMINDER_DONE";
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context context,Intent intent) {
        String action=intent.getAction(), id=intent.getStringExtra("id");
        boolean boot=Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        if (!boot && (id==null || id.isEmpty())) return;
        PendingResult pending=goAsync();
        worker.execute(() -> {
            try {
                if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) InboxPreview.clear(context);
                if (!NotificationPrivacy.canRead(context)) { NotificationPrivacy.accessLost(context); return; }
                if (boot) SmsReminders.rescheduleAll(context);
                else if (FIRE.equals(action)) SmsReminders.fire(context,id);
                else SmsReminders.handleAction(context,id,intent.getLongExtra("at",-1),action);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PrismSMS","Reminder unavailable");
            } finally { pending.finish(); }
        });
    }
}
