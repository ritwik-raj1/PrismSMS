package app.prism.sms;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import java.util.Date;

/** Notification failures are independent of the send state. */
final class ScheduledNotices {
    private static final String CHANNEL="scheduled_sms";

    private static PendingIntent openIntent(Context c,String id) {
        Intent open=new Intent("app.prism.sms.OPEN_SCHEDULED")
            .setClassName(c,c.getPackageName()+".ChatEntry")
            .setData(Uri.parse("prism://scheduled/open/"+Uri.encode(id))).putExtra("openScheduled",true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c,id.hashCode(),open,PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static Notification.Action action(Context c,String id,String action,String label,int icon) {
        Intent intent=new Intent(c,ScheduledSendReceiver.class).setAction(action)
            .setData(Uri.parse("prism://scheduled/"+action+"/"+Uri.encode(id))).putExtra("id",id)
            .putExtra("revision",id);
        PendingIntent tap=PendingIntent.getBroadcast(c,id.hashCode() ^ action.hashCode(),intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action.Builder builder=new Notification.Action.Builder(Icon.createWithResource(c,icon),label,tap);
        if (Build.VERSION.SDK_INT>=31) builder.setAuthenticationRequired(true);
        return builder.build();
    }

    static void dismiss(Context c,String id) {
        try { c.getSystemService(NotificationManager.class).cancel("scheduled:"+id,2); }
        catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Scheduled notice dismissal deferred"); }
    }

    static boolean canAct(Context c,String id) {
        if (!NotificationPrivacy.showSender(c) || !NotificationPrivacy.unlocked(c)) return false;
        String tag="scheduled:"+id;
        for (android.service.notification.StatusBarNotification posted:
                c.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (posted.getId()==2 && tag.equals(posted.getTag())) return true;
        }
        return false;
    }

    static void post(Context c,ScheduledMessages.Item item,boolean sent) {
        try {
            if (!NotificationPrivacy.canRead(c)) { dismiss(c,item.id); return; }
            int mode=NotificationPrivacy.mode(c);
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Scheduled messages",NotificationManager.IMPORTANCE_DEFAULT));
            String title=sent ? "Scheduled SMS sent" : item.submitted ? "Scheduled SMS submitted"
                : item.failed ? "Scheduled message needs attention" : "Message scheduled";
            String detail;
            if (sent) detail="Sent";
            else if (item.submitted) detail="Waiting for send confirmation";
            else if (item.review) detail="Review this message before sending again.";
            else if (item.failed) detail="Could not send. Check your SIM and retry.";
            else {
                Date date=new Date(item.at);
                detail=android.text.format.DateFormat.getMediumDateFormat(c).format(date)
                    +" · "+android.text.format.DateFormat.getTimeFormat(c).format(date);
            }
            if (mode>0) {
                String who=People.lookup(c,item.address);
                detail=sent ? "To "+who : who+" · "+detail;
            }
            PendingIntent open=openIntent(c,item.id);
            Notification.Builder notice=new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.prism)
                .setContentTitle(title).setContentText(detail)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(open).setAutoCancel(sent).setOnlyAlertOnce(true);
            if (!sent && !item.submitted) {
                if (mode==2)
                    notice.setStyle(new Notification.BigTextStyle().bigText(item.body));
                // On Android 10/11, opening the private screen lets the user confirm
                // after unlocking. Never put a direct send/cancel action on that lock screen.
                if (mode==0 || item.review || Build.VERSION.SDK_INT<31) {
                    notice.addAction(new Notification.Action.Builder(Icon.createWithResource(c,R.drawable.ic_clock),"Review",open).build());
                } else {
                    notice.addAction(action(c,item.id,ScheduledSendReceiver.SEND_NOW,item.failed ? "Retry now" : "Send now",R.drawable.ic_send));
                    notice.addAction(action(c,item.id,ScheduledSendReceiver.CANCEL,"Cancel",R.drawable.ic_delete));
                }
            }
            synchronized (NotificationActions.class) {
                if (NotificationPrivacy.canRead(c) && NotificationPrivacy.mode(c)==mode)
                    manager.notify("scheduled:"+item.id,2,notice.build());
            }
        } catch (RuntimeException unavailable) {
            android.util.Log.w("PrismSMS","Scheduled notice unavailable");
        }
    }
}
