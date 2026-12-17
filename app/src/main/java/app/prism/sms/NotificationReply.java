package app.prism.sms;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.telephony.PhoneNumberUtils;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class NotificationReply extends BroadcastReceiver {
    private static final String ACTION = "app.prism.sms.REPLY";
    private static final String INPUT = "reply_text";
    private static final ExecutorService sender = Executors.newSingleThreadExecutor();

    static boolean canReply(String address) {
        return People.numeric(address) && PhoneNumberUtils.isWellFormedSmsAddress(
            PhoneNumberUtils.stripSeparators(address));
    }

    static Notification.Action action(Context context,Bundle identity,Uri data) {
        Intent intent=new Intent(context,NotificationReply.class).setAction(ACTION)
            .setData(data).putExtras(identity);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT>=31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent reply=PendingIntent.getBroadcast(context,0,intent,flags);
        RemoteInput input=new RemoteInput.Builder(INPUT).setLabel("Reply by SMS").build();
        Notification.Action.Builder action=new Notification.Action.Builder(
            Icon.createWithResource(context,R.drawable.ic_send),"Reply",reply)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).addRemoteInput(input);
        if (Build.VERSION.SDK_INT>=31) action.setAuthenticationRequired(true);
        return action.build();
    }

    @Override public void onReceive(Context c,Intent intent) {
        if (!ACTION.equals(intent.getAction())) return;
        Bundle results=RemoteInput.getResultsFromIntent(intent);
        CharSequence input=results==null ? null : results.getCharSequence(INPUT);
        if (input==null || input.length()>60000) return;
        String body=input.toString();
        if (body.trim().isEmpty()) return;
        PendingResult pending=goAsync();
        sender.execute(() -> {
            try {
                Row row=NotificationActions.activeRow(c,intent);
                if (row==null || !NotificationPrivacy.showSender(c) || !canReply(row.address)
                        || Mailbox.blocked(c).contains(Mailbox.senderKey(c,row.address))) return;
                boolean submitted=false;
                try {
                    int choice=SmsLines.preferred(c,row.thread);
                    if (choice==SmsLines.AUTO) Messages.send(c,row.address,body);
                    else Messages.send(c,row.address,body,choice);
                    submitted=true;
                } catch (RuntimeException failure) {
                    android.util.Log.w("PrismSMS","Inline reply could not be submitted");
                }
                NotificationActions.update(c,row,submitted ? "Reply submitted" : "Reply failed",submitted ? body : null);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("PrismSMS","Notification no longer available");
            } finally { pending.finish(); }
        });
    }
}
