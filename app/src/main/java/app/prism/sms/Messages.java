package app.prism.sms;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.provider.Telephony;
import android.telephony.*;
import android.widget.Toast;
import java.util.ArrayList;

final class Messages {
    static boolean isDefault(Context c) {
        return c.getSystemService(android.app.role.RoleManager.class).isRoleHeld(android.app.role.RoleManager.ROLE_SMS);
    }

    static ContentValues row(Context c, String address, String body, long date) {
        ContentValues values = new ContentValues();
        values.put("address", address);
        values.put("body", body);
        values.put("date", date);
        values.put("thread_id", Telephony.Threads.getOrCreateThreadId(c, address));
        return values;
    }

    static long send(Context c, String address, String body) {
        return submit(c,address,body,SmsLines.AUTO,null);
    }

    static long send(Context c, String address, String body, int sub) {
        return submit(c,address,body,sub,null);
    }

    static void sendScheduled(Context c,ScheduledMessages.Item item) {
        submit(c,item.address,item.body,item.sim,item);
    }

    private static long submit(Context c, String address, String body, int choice,ScheduledMessages.Item scheduled) {
        if (!isDefault(c)) throw new IllegalStateException("Choose Prism as the default SMS app.");
        if (!NotificationReply.canReply(address) || body==null || body.trim().isEmpty())
            throw new IllegalArgumentException("Check the SMS number and message.");
        int sub=SmsLines.resolve(c,SmsLines.active(c,false),choice);
        if (sub==SmsLines.AUTO)
            throw new IllegalStateException("Selected SIM unavailable. Choose a SIM before sending.");
        SmsManager sms = Build.VERSION.SDK_INT >= 31
            ? c.getSystemService(SmsManager.class).createForSubscriptionId(sub)
            : SmsManager.getSmsManagerForSubscriptionId(sub);
        ArrayList<String> parts = sms.divideMessage(body);
        long date=System.currentTimeMillis();
        ContentValues values = row(c, address, body, date);
        values.put("read", 1);
        values.put("seen", 1);
        values.put("sub_id", sub);
        Uri uri = c.getContentResolver().insert(Telephony.Sms.Outbox.CONTENT_URI, values);
        if (uri == null) throw new IllegalStateException("Could not save outgoing message.");
        try {
            ArrayList<PendingIntent> callbacks = new ArrayList<>();
            for (int part = 0; part < parts.size(); part++) {
                Intent i = new Intent(c, Sent.class).setData(uri.buildUpon()
                    .appendQueryParameter("part",String.valueOf(part))
                    .appendQueryParameter("date",Long.toString(date)).build());
                i.putExtra("parts", parts.size());
                if (scheduled!=null) i.putExtra("schedule",scheduled.id);
                callbacks.add(PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE));
            }
            if (scheduled!=null)
                ScheduledMessages.claim(c,scheduled,ContentUris.parseId(uri),date,parts.size());
            sms.sendMultipartTextMessage(address, null, parts, callbacks, null);
            return values.getAsLong("thread_id");
        } catch (RuntimeException e) {
            try { setType(c,ContentUris.parseId(uri),date,Telephony.Sms.MESSAGE_TYPE_FAILED); }
            catch (RuntimeException unavailable) { /* Preserve the original send error. */ }
            throw e;
        }
    }

    static boolean setType(Context c,long id,long date,int type) {
        ContentValues values = new ContentValues();
        values.put("type", type);
        return c.getContentResolver().update(Telephony.Sms.CONTENT_URI,values,
            "_id=? AND date=? AND type=?",new String[]{Long.toString(id),Long.toString(date),
            Integer.toString(Telephony.Sms.MESSAGE_TYPE_OUTBOX)})==1;
    }

    static void copyCode(Context c, String digits) {
        if (!NotificationPrivacy.canRead(c) || !NotificationPrivacy.unlocked(c)) return;
        ClipData clip = ClipData.newPlainText("Verification code",digits);
        PersistableBundle flags = new PersistableBundle();
        flags.putBoolean("android.content.extra.IS_SENSITIVE",true);
        clip.getDescription().setExtras(flags);
        c.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        if (Build.VERSION.SDK_INT < 33) new android.os.Handler(c.getMainLooper()).post(() ->
            Toast.makeText(c,"Code copied",Toast.LENGTH_SHORT).show());
    }

    static boolean markRead(Context c, long thread, long through) {
        if (thread < 0 || through < 0 || !isDefault(c)) return false;
        ContentValues values = new ContentValues();
        values.put("read",1);
        values.put("seen",1);
        try {
            // A later delivery from the same sender must remain unread.
            c.getContentResolver().update(Telephony.Sms.CONTENT_URI,values,
                "thread_id=? AND type=? AND read=0 AND _id<=?",
                new String[]{Long.toString(thread),Integer.toString(Telephony.Sms.MESSAGE_TYPE_INBOX),Long.toString(through)});
        } catch (RuntimeException unavailable) {
            return false;
        }
        NotificationActions.dismissRead(c,thread,through);
        return true;
    }

    // Only generic status text belongs here. Incoming SMS use the row-bound notification path.
    static void notify(Context c,String title,String detail,long thread,long messageId) {
        if (thread>=0 || messageId>=0 || !isDefault(c)) return;
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        String channel="messages";
        manager.createNotificationChannel(new NotificationChannel(channel,"Messages",NotificationManager.IMPORTANCE_HIGH));
        Intent open=new Intent(c,Main.class).setAction(Intent.ACTION_MAIN);
        Notification.Builder notice=new Notification.Builder(c,channel).setSmallIcon(R.drawable.prism)
            .setContentTitle(title).setContentText(detail).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(c,0,open,PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true);
        manager.notify("status",4,notice.build());
    }
}
