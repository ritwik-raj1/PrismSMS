package app.prism.sms;

import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Incoming extends BroadcastReceiver {
    private static final ExecutorService deliveries=Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context c,Intent intent) {
        boolean role=Telephony.Sms.Intents.ACTION_DEFAULT_SMS_PACKAGE_CHANGED.equals(intent.getAction());
        if (!role && !Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(intent.getAction())) return;
        PendingResult pending=goAsync();
        deliveries.execute(() -> {
            try {
                if (role) {
                    if (!NotificationPrivacy.canRead(c)) {
                        NotificationPrivacy.accessLost(c);
                        InboxPreview.clear(c);
                        InboxCategoryCache.clear(c);
                    } else {
                        SmsReminders.rescheduleAll(c);
                        ScheduledMessages.rescheduleAll(c);
                    }
                } else if (Messages.isDefault(c)) {
                    deliver(c,intent);
                }
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PrismSMS","Message processing unavailable");
            } finally { pending.finish(); }
        });
    }

    private static void deliver(Context c,Intent intent) {
        SmsMessage[] parts=Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts==null || parts.length==0 || parts[0]==null) return;
        String address=parts[0].getDisplayOriginatingAddress();
        if (address==null || address.isEmpty()) address="Unknown";
        if (Mailbox.blocked(c).contains(Mailbox.senderKey(c,address))) return;
        StringBuilder body=new StringBuilder();
        for (SmsMessage part:parts) {
            if (part!=null && part.getDisplayMessageBody()!=null) body.append(part.getDisplayMessageBody());
        }
        long date=System.currentTimeMillis();
        ContentValues values;
        Uri saved;
        try {
            values=Messages.row(c,address,body.toString(),date);
            values.put("date_sent",parts[0].getTimestampMillis());
            values.put("sub_id",intent.getIntExtra("subscription",-1));
            values.put("read",0);
            values.put("seen",0);
            saved=c.getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI,values);
            if (saved==null) throw new IllegalStateException("Inbox unavailable");
        } catch (RuntimeException unavailable) {
            Messages.notify(c,"SMS could not be saved","Check SMS access and available storage.",-1,-1);
            return;
        }
        if (!NotificationPrivacy.canRead(c)) return;
        Row row=NotificationActions.lookup(c,values.getAsLong("thread_id"),ContentUris.parseId(saved),date);
        if (row!=null) NotificationActions.postMessage(c,row);
    }
}
