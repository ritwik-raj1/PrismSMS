package app.prism.sms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serialize part results so two callbacks cannot overwrite each other's progress. */
public class Sent extends BroadcastReceiver {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context context,Intent intent) {
        Uri data=intent.getData();
        if (data==null) return;
        boolean success=getResultCode()==Activity.RESULT_OK;
        PendingResult pending=goAsync();
        worker.execute(() -> {
            try {
                if (NotificationPrivacy.canRead(context)) record(context,intent,data,success);
            } catch (RuntimeException unavailable) {
                // Lost provider access must never trigger another transmission.
                android.util.Log.w("PrismSMS","SMS result could not be recorded");
            } finally { pending.finish(); }
        });
    }

    private static SharedPreferences state(Context c) {
        return c.getSharedPreferences("multipart",Context.MODE_PRIVATE);
    }

    private static void record(Context c,Intent intent,Uri data,boolean success) {
        Uri message=data.buildUpon().clearQuery().build();
        long id=ContentUris.parseId(message);
        int total=intent.getIntExtra("parts",1);
        String part=data.getQueryParameter("part");
        if (part==null || Integer.parseInt(part)<0 || Integer.parseInt(part)>=total) return;
        String created=data.getQueryParameter("date");
        // Preserve v1.0 callbacks already in transit across the upgrade.
        String key=created==null ? message.toString() : created+":"+id;
        SharedPreferences state=state(c);
        long date;
        Uri item=ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI,id);
        try (Cursor cursor=c.getContentResolver().query(item,new String[]{"type","date"},null,null,null)) {
            if (cursor==null) return;
            if (!cursor.moveToFirst() || cursor.getInt(0)!=Telephony.Sms.MESSAGE_TYPE_OUTBOX
                    || (created!=null && cursor.getLong(1)!=Long.parseLong(created))) {
                state.edit().remove(key).apply();
                return;
            }
            date=cursor.getLong(1);
        }
        if (success && total>1) {
            Set<String> seen=new HashSet<>(state.getStringSet(key,Collections.emptySet()));
            seen.add(part);
            if (seen.size()<total) {
                if (!state.edit().putStringSet(key,seen).commit())
                    android.util.Log.w("PrismSMS","Could not persist multipart progress");
                return;
            }
        }
        int result=success ? Telephony.Sms.MESSAGE_TYPE_SENT : Telephony.Sms.MESSAGE_TYPE_FAILED;
        boolean updated=Messages.setType(c,id,date,result);
        if (total>1) state.edit().remove(key).apply();
        String scheduled=intent.getStringExtra("schedule");
        if (updated && scheduled!=null) ScheduledMessages.complete(c,scheduled,id,date,success);
    }

    static void prune(Context c) {
        worker.execute(() -> {
            SharedPreferences state=state(c);
            SharedPreferences.Editor edit=state.edit();
            long limit=System.currentTimeMillis()-7L*24*60*60*1000;
            for (String key:state.getAll().keySet()) {
                try {
                    if (key.startsWith("content://")) {
                        Uri item=ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI,ContentUris.parseId(Uri.parse(key)));
                        try (Cursor cursor=c.getContentResolver().query(item,new String[]{"type","date"},null,null,null)) {
                            if (cursor!=null && (!cursor.moveToFirst() || cursor.getInt(0)!=Telephony.Sms.MESSAGE_TYPE_OUTBOX
                                    || cursor.getLong(1)<limit)) edit.remove(key);
                        }
                    } else if (Long.parseLong(key.substring(0,key.indexOf(':')))<limit) edit.remove(key);
                } catch (RuntimeException unavailable) { /* Retry after access is restored. */ }
            }
            edit.apply();
        });
    }
}
