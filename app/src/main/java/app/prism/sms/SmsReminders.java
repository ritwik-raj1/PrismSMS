package app.prism.sms;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import java.util.Map;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Local, private reminders attached to individual SMS. */
final class SmsReminders {
    private static final String FILE="sms_reminders";
    private static final String CHANNEL="sms_reminders";
    private static final String PREFIX="prism://reminder/";
    static final long HOUR=60L*60L*1000L;

    static final class Item {
        final String id,address,body;
        final long thread,messageId,at;
        final boolean fired;
        Item(String id,String address,String body,long thread,long messageId,long at,boolean fired) {
            this.id=id; this.address=address; this.body=body; this.thread=thread; this.messageId=messageId; this.at=at; this.fired=fired;
        }
    }
    static SharedPreferences preferences(Context c) { return c.getSharedPreferences(FILE,Context.MODE_PRIVATE); }
    private static SharedPreferences prefs(Context c) { return preferences(c); }
    static int count(Context c) { return prefs(c).getAll().size(); }

    // Migrate pre-1.1 preferences, even if access to the provider has been revoked.
    static synchronized void removeLegacyText(Context c) {
        SharedPreferences.Editor edit=null;
        for (Map.Entry<String,?> record:prefs(c).getAll().entrySet()) {
            if (!(record.getValue() instanceof String)) continue;
            String json=(String)record.getValue();
            if (!json.contains("\"body\"") && !json.contains("\"address\"")) continue;
            if (edit==null) edit=prefs(c).edit();
            Item item=read(json,record.getKey());
            if (item==null) edit.remove(record.getKey());
            else edit.putString(item.id,write(item));
        }
        if (edit!=null) edit.apply();
    }
    private static long date(Item item) {
        int split=item.id.indexOf(':');
        try { return split<0 ? -1 : Long.parseLong(item.id.substring(split+1)); }
        catch (NumberFormatException invalid) { return -1; }
    }
    private static Item resolve(Context c,Item item) {
        try {
            Row row=NotificationActions.lookup(c,item.thread,item.messageId,date(item));
            if (row==null || !item.id.equals(row.key()) || Mailbox.bin(c).contains(item.id)) {
                cancel(c,item.id);
                return null;
            }
            if (NotificationActions.hidden(c,row)) return null;
            String body=row.body;
            if (body.length()>600 && body.codePointCount(0,body.length())>600)
                body=body.substring(0,body.offsetByCodePoints(0,600))+"…";
            return new Item(item.id,row.address,body,row.thread,row.messageId,item.at,item.fired);
        } catch (RuntimeException unavailable) {
            NotificationPrivacy.requestRefresh();
            return null;
        }
    }
    static synchronized List<Item> all(Context c) {
        List<Item> result=new ArrayList<>();
        if (!NotificationPrivacy.canRead(c)) return result;
        for (String id:prefs(c).getAll().keySet()) {
            Item item=get(c,id);
            Item live=item==null ? null : resolve(c,item);
            if (live!=null) result.add(live);
        }
        Collections.sort(result,Comparator.comparingLong(item -> item.at));
        return result;
    }
    static Item get(Context c,String id) { return read(prefs(c).getString(id,null),id); }
    static boolean has(Context c,String id) { return get(c,id)!=null; }

    static synchronized void set(Context c,Row row,long at) {
        if (row==null || row.messageId<0 || at<=System.currentTimeMillis())
            throw new IllegalArgumentException("Choose a future reminder time.");
        if (!NotificationPrivacy.canRead(c) || NotificationActions.hidden(c,row))
            throw new IllegalStateException("This SMS is no longer available.");
        save(c,new Item(row.key(),null,null,row.thread,row.messageId,at,false));
    }
    private static void save(Context c,Item item) {
        Item old=get(c,item.id);
        if (!prefs(c).edit().putString(item.id,write(item)).commit()) throw new IllegalStateException("Could not save reminder.");
        try {
            setAlarm(c,item);
            c.getSystemService(NotificationManager.class).cancel("reminder:"+item.id,3);
        } catch (RuntimeException failure) {
            SharedPreferences.Editor restore=prefs(c).edit();
            if (old==null) restore.remove(item.id); else restore.putString(item.id,write(old));
            restore.commit();
            if (old!=null && !old.fired) try { setAlarm(c,old); } catch (RuntimeException ignored) { }
            throw failure;
        }
    }
    static synchronized boolean cancel(Context c,String id) {
        if (get(c,id)==null) return false;
        if (!prefs(c).edit().remove(id).commit()) return false;
        cancelAlarm(c,id);
        c.getSystemService(NotificationManager.class).cancel("reminder:"+id,3);
        return true;
    }
    static synchronized void cancelForMessage(Context c,String messageKey) { cancel(c,messageKey); }
    static synchronized void handleAction(Context c,String id,long at,String action) {
        if (!NotificationPrivacy.canRead(c) || !NotificationPrivacy.unlocked(c)) return;
        Item current=get(c,id);
        if (current==null || !current.fired || current.at!=at) return;
        if (ReminderReceiver.DONE.equals(action)) cancel(c,id);
        else if (ReminderReceiver.SNOOZE.equals(action)) snooze(c,id);
    }
    static synchronized boolean snooze(Context c,String id) {
        Item old=get(c,id);
        if (old==null || !NotificationPrivacy.unlocked(c) || resolve(c,old)==null) return false;
        try {
            save(c,new Item(old.id,null,null,old.thread,old.messageId,System.currentTimeMillis()+HOUR,false));
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }
    static synchronized void rescheduleAll(Context c) {
        removeLegacyText(c);
        if (!NotificationPrivacy.canRead(c)) { NotificationPrivacy.accessLost(c); return; }
        for (String id:prefs(c).getAll().keySet()) {
            Item item=get(c,id);
            if (item==null) continue;
            if (!item.fired) { setAlarm(c,item); continue; }
            Item current=resolve(c,item);
            if (current!=null) post(c,current);
            else c.getSystemService(NotificationManager.class).cancel("reminder:"+id,3);
        }
    }
    static synchronized void fire(Context c,String id) {
        Item item=get(c,id);
        if (item==null || item.fired) return;
        if (item.at>System.currentTimeMillis()) { setAlarm(c,item); return; }
        Item live=resolve(c,item);
        if (live==null) {
            c.getSystemService(NotificationManager.class).cancel("reminder:"+id,3);
            return;
        }
        Item due=new Item(id,live.address,live.body,live.thread,live.messageId,live.at,true);
        if (!prefs(c).edit().putString(id,write(due)).commit()) return;
        cancelAlarm(c,id); post(c,due);
    }
    private static void setAlarm(Context c,Item item) {
        AlarmManager manager=c.getSystemService(AlarmManager.class);
        PendingIntent pending=alarmIntent(c,item.id,PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (Build.VERSION.SDK_INT>=31 && manager.canScheduleExactAlarms()) {
            try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,item.at,pending); return; }
            catch (SecurityException denied) { }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,item.at,pending);
    }
    private static void cancelAlarm(Context c,String id) {
        AlarmManager manager=c.getSystemService(AlarmManager.class);
        PendingIntent pending=alarmIntent(c,id,PendingIntent.FLAG_NO_CREATE);
        if (pending!=null) { manager.cancel(pending); pending.cancel(); }
    }
    private static PendingIntent alarmIntent(Context c,String id,int flags) {
        Intent fire=new Intent(c,ReminderReceiver.class).setAction(ReminderReceiver.FIRE)
            .setData(Uri.parse(PREFIX+Uri.encode(id))).putExtra("id",id);
        return PendingIntent.getBroadcast(c,id.hashCode(),fire,flags|PendingIntent.FLAG_IMMUTABLE);
    }
    private static PendingIntent actionIntent(Context c,Item item,String action) {
        String id=item.id;
        Intent intent=new Intent(c,ReminderReceiver.class).setAction(action)
            .setData(Uri.parse(PREFIX+action+"/"+Uri.encode(id)+"/"+item.at))
            .putExtra("id",id).putExtra("at",item.at);
        return PendingIntent.getBroadcast(c,id.hashCode() ^ action.hashCode(),intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    private static void post(Context c,Item item) {
        synchronized (NotificationActions.class) {
            if (!NotificationPrivacy.canRead(c) || Mailbox.bin(c).contains(item.id)) return;
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Message reminders",NotificationManager.IMPORTANCE_HIGH));
            String title=NotificationPrivacy.showSender(c) ? "Reminder · "+People.lookup(c,item.address) : "Message reminder";
            String body=NotificationPrivacy.showBody(c) ? item.body : "Open Prism to read this SMS";
            Notification.Builder notice=new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.prism)
                .setContentTitle(title).setContentText(body)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_REMINDER)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(NotificationActions.chat(c,item.address,item.thread,item.messageId,date(item),true))
                .setAutoCancel(false).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(reminderAction(c,item,R.drawable.ic_clock,"Snooze 1 hour",ReminderReceiver.SNOOZE))
                .addAction(reminderAction(c,item,R.drawable.ic_checked_round,"Done",ReminderReceiver.DONE));
            manager.notify("reminder:"+item.id,3,notice.build());
        }
    }
    private static Notification.Action reminderAction(Context c,Item item,int icon,String name,String action) {
        Notification.Action.Builder builder=new Notification.Action.Builder(Icon.createWithResource(c,icon),name,
            actionIntent(c,item,action));
        if (Build.VERSION.SDK_INT>=31) builder.setAuthenticationRequired(true);
        return builder.build();
    }
    private static String write(Item item) {
        JSONObject value=new JSONObject();
        try {
            value.put("thread",item.thread);
            value.put("messageId",item.messageId); value.put("at",item.at); value.put("fired",item.fired);
            return value.toString();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }
    private static Item read(String json,String id) {
        if (json==null) return null;
        try {
            JSONObject value=new JSONObject(json);
            return new Item(id,null,null,value.getLong("thread"),
                value.getLong("messageId"),value.getLong("at"),value.optBoolean("fired",false));
        } catch (JSONException invalid) { return null; }
    }
}
