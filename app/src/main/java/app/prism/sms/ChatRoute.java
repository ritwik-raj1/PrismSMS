package app.prism.sms;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;
import java.util.Arrays;

/** A public compose request never chooses an existing thread. Notification
 * identities are hints until the provider confirms the exact message. */
final class ChatRoute {
    final String address,body;
    final long thread,id,date;
    final boolean scheduled,reminder;

    private ChatRoute(String to,String text,long chat,long message,long timestamp,boolean queue,boolean jump) {
        address=to; body=text; thread=chat; id=message; date=timestamp;
        scheduled=queue; reminder=jump;
    }
    static ChatRoute parse(Context c,Intent intent) {
        if (intent==null) return null;
        try {
            if (new ComponentName(c,c.getPackageName()+".ChatEntry").equals(intent.getComponent())) {
                if (intent.getBooleanExtra("openScheduled",false))
                    return new ChatRoute("",null,-1,-1,-1,true,false);
                long thread=intent.getLongExtra("thread",-1);
                long id=intent.getLongExtra("messageId",-1);
                long date=intent.getLongExtra("date",-1);
                String address=intent.getStringExtra("address");
                if (thread<0 || id<0 || date<0 || address==null) return null;
                return new ChatRoute(address,null,thread,id,date,false,intent.getBooleanExtra("openReminder",false));
            }
            if (!Intent.ACTION_SENDTO.equals(intent.getAction())) return null;
            Uri uri=intent.getData();
            if (uri==null || !Arrays.asList("sms","smsto","mms","mmsto").contains(uri.getScheme())) return null;
            String encoded=uri.getEncodedSchemeSpecificPart();
            if (encoded==null || encoded.length()>200000) return null;
            int split=encoded.indexOf('?');
            String address=Uri.decode(split<0 ? encoded : encoded.substring(0,split)).trim();
            if (address.length()>128 || (!address.isEmpty() && !NotificationReply.canReply(address))) return null;
            String body=intent.getStringExtra("sms_body");
            if (body==null && split>=0) {
                for (String part:encoded.substring(split+1).split("&")) {
                    if (part.startsWith("body=")) { body=Uri.decode(part.substring(5)); break; }
                }
            }
            if (body!=null && body.length()>60000) return null;
            return new ChatRoute(address,body,-1,-1,-1,false,false);
        } catch (RuntimeException invalid) { return null; }
    }

    Row resolve(Context c) {
        try {
            Row row=NotificationActions.lookup(c,thread,id,date);
            if (row==null || NotificationActions.hidden(c,row) || !same(c,address,row.address)) return null;
            return row;
        } catch (RuntimeException unavailable) { return null; }
    }

    static boolean same(Context c,String a,String b) {
        if (a==null || b==null || a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        if (!People.numeric(a) || !People.numeric(b)) return false;
        String first=Mailbox.senderKey(c,a);
        return !first.isEmpty() && first.equals(Mailbox.senderKey(c,b));
    }

    static boolean verified(Context c,long thread,String address) {
        if (!NotificationPrivacy.canRead(c) || !NotificationReply.canReply(address)) return false;
        if (thread<0) return true;
        try (Cursor rows=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                new String[]{"thread_id","address"},"thread_id=?",new String[]{Long.toString(thread)},"date DESC, _id DESC")) {
            return rows!=null && rows.moveToFirst() && rows.getLong(0)==thread && same(c,address,rows.getString(1));
        } catch (RuntimeException unavailable) { return false; }
    }
}
