package app.prism.sms;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Telephony;
import android.service.notification.StatusBarNotification;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;

public final class NotificationActions extends BroadcastReceiver {
    private static final String COPY = "app.prism.sms.COPY_OTP";
    private static final String READ = "app.prism.sms.MARK_READ";
    static final String THREAD = "app.prism.sms.thread";
    static final String MESSAGE = "app.prism.sms.message";
    static final String DATE = "app.prism.sms.date";
    private static final String PREVIEW = "app.prism.sms.preview";
    private static final long COPY_WINDOW = 30L*60*1000;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private static String tag(long thread) { return "sms:"+thread; }

    static Bundle identity(long thread,long id,long date) {
        Bundle identity=new Bundle();
        identity.putLong(THREAD,thread);
        identity.putLong(MESSAGE,id);
        identity.putLong(DATE,date);
        return identity;
    }
    static Uri data(long thread,long id,long date) {
        return Uri.parse("prism://sms/"+thread+"/"+id+"/"+date);
    }
    static PendingIntent chat(Context c,String address,long thread,long id,long date,boolean reminder) {
        Intent open=new Intent().setClassName(c,c.getPackageName()+".ChatEntry")
            .setAction(reminder ? "app.prism.sms.OPEN_REMINDER" : "app.prism.sms.OPEN_MESSAGE")
            .setData(data(thread,id,date)).putExtra("openReminder",reminder)
            .putExtra("address",address).putExtra("thread",thread)
            .putExtra("messageId",id).putExtra("date",date)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c,0,open,PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static synchronized void postMessage(Context c,Row row) {
        if (!NotificationPrivacy.canRead(c) || !row.unread || hidden(c,row)
                || ConversationPrefs.muted(c,row.thread)) return;
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        String channel="messages";
        manager.createNotificationChannel(new NotificationChannel(channel,"Messages",NotificationManager.IMPORTANCE_HIGH));
        int mode=NotificationPrivacy.mode(c);
        String title=mode==0 ? "New message" : People.lookup(c,row.address);
        String detail=mode==2 ? row.body : "Open Prism to read this SMS";
        Bundle identity=identity(row.thread,row.messageId,row.date);
        identity.putInt(PREVIEW,mode);
        Notification.Builder notice=new Notification.Builder(c,channel).setSmallIcon(R.drawable.prism)
            .setContentTitle(title).setContentText(detail).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_MESSAGE).addExtras(identity)
            .setContentIntent(chat(c,row.address,row.thread,row.messageId,row.date,false)).setAutoCancel(true);
        if (mode==2) notice.setStyle(new Notification.BigTextStyle().bigText(detail));
        Intent target=new Intent(c,NotificationActions.class).putExtras(identity)
            .setData(data(row.thread,row.messageId,row.date));
        // Never include code digits in a PendingIntent. A private notice also hides the kind of SMS.
        if (mode>0) {
            if (Otp.matchCode(row.body)!=null) {
                notice.addAction(action(c,new Intent(target).setAction(COPY),"Copy OTP",R.drawable.ic_copy,
                    Notification.Action.SEMANTIC_ACTION_NONE));
            } else if (NotificationReply.canReply(row.address)) {
                notice.addAction(NotificationReply.action(c,identity,target.getData()));
            }
        }
        Intent choose=new Intent(c,ReminderPicker.class).putExtras(identity).setData(target.getData());
        PendingIntent open=PendingIntent.getActivity(c,0,choose,PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action.Builder reminder=new Notification.Action.Builder(
            Icon.createWithResource(c,R.drawable.ic_reminder),"⏰ Remind me",open);
        if (Build.VERSION.SDK_INT>=31) reminder.setAuthenticationRequired(true);
        notice.addAction(reminder.build());
        notice.addAction(action(c,target.setAction(READ),"Mark as read",R.drawable.ic_checked_round,
            Notification.Action.SEMANTIC_ACTION_MARK_AS_READ));
        if (NotificationPrivacy.canRead(c) && !hidden(c,row))
            manager.notify(tag(row.thread),1,notice.build());
    }

    private static Notification.Action action(Context c,Intent intent,String title,int icon,int semantic) {
        PendingIntent tap=PendingIntent.getBroadcast(c,0,intent,PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action.Builder button=new Notification.Action.Builder(Icon.createWithResource(c,icon),title,tap)
            .setSemanticAction(semantic);
        if (Build.VERSION.SDK_INT>=31) button.setAuthenticationRequired(true);
        return button.build();
    }

    private static void feedback(Context c,String status) {
        new Handler(c.getMainLooper()).post(() -> Toast.makeText(c,status,Toast.LENGTH_SHORT).show());
    }

    @Override public void onReceive(Context c,Intent intent) {
        if (!COPY.equals(intent.getAction()) && !READ.equals(intent.getAction())) return;
        PendingResult pending=goAsync();
        worker.execute(() -> {
            try {
                String status=handleTap(c,intent);
                if (status!=null) feedback(c,status);
            } catch (RuntimeException unavailable) {
                feedback(c,"Open Prism to view this message");
            } finally { pending.finish(); }
        });
    }

    static String handleTap(Context c,Intent intent) {
        Row row=activeRow(c,intent);
        if (row==null) return "Open Prism to view this message";
        if (COPY.equals(intent.getAction())) {
            long age=System.currentTimeMillis()-row.date;
            Matcher code=Otp.matchCode(row.body);
            if (age<0 || age>COPY_WINDOW || code==null || !NotificationPrivacy.showSender(c))
                return "Open the conversation to check this code";
            Messages.copyCode(c,Otp.digits(code.group(1)));
        } else if (READ.equals(intent.getAction()) && !Messages.markRead(c,row.thread,row.messageId)) {
            return "Could not mark messages as read";
        }
        return null;
    }

    static boolean hidden(Context c,Row row) {
        return Mailbox.bin(c).contains(row.key()) || Mailbox.messageArchive(c).contains(row.key())
            || c.getSharedPreferences("archived_threads",Context.MODE_PRIVATE).contains(Long.toString(row.thread));
    }

    // A null result confirms deletion or an identity mismatch. Provider errors are transient.
    static Row lookup(Context c,long thread,long id,long date) {
        if (!NotificationPrivacy.canRead(c)) throw new SecurityException();
        if (thread<0 || id<0 || date<=0) return null;
        Uri uri=ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI,id);
        try (Cursor cursor=c.getContentResolver().query(uri,Row.COLUMNS,null,null,null)) {
            if (cursor==null) throw new IllegalStateException("SMS unavailable");
            if (!cursor.moveToFirst()) return null;
            Row row=new Row(cursor);
            if (row.thread!=thread || row.messageId!=id || row.date!=date || row.address==null) return null;
            return row;
        }
    }

    static Row activeRow(Context c,Intent intent) {
        if (!NotificationPrivacy.canRead(c) || !NotificationPrivacy.unlocked(c)) return null;
        long thread=intent.getLongExtra(THREAD,-1),id=intent.getLongExtra(MESSAGE,-1),date=intent.getLongExtra(DATE,-1);
        if (!data(thread,id,date).equals(intent.getData())) return null;
        Row row=lookup(c,thread,id,date);
        if (row==null || !row.unread || hidden(c,row) || ConversationPrefs.muted(c,thread)) return null;
        synchronized (NotificationActions.class) {
            return current(c,row)==null ? null : row;
        }
    }

    private static Notification current(Context c,Row row) {
        if (!NotificationPrivacy.canRead(c) || hidden(c,row)) return null;
        for (StatusBarNotification posted:c.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (posted.getId()!=1 || !tag(row.thread).equals(posted.getTag())) continue;
            Bundle extras=posted.getNotification().extras;
            if (extras.getLong(MESSAGE,-1)==row.messageId && extras.getLong(THREAD,-1)==row.thread
                    && extras.getLong(DATE,-1)==row.date && extras.getInt(PREVIEW,2)<=NotificationPrivacy.mode(c))
                return posted.getNotification();
        }
        return null;
    }

    static void updateReminderNotice(Context c,Row row,String subtitle) {
        update(c,row,subtitle,null);
    }
    static synchronized void update(Context c,Row row,String subtitle,String reply) {
        Notification previous=current(c,row);
        if (previous==null) return;
        Notification.Builder updated=Notification.Builder.recoverBuilder(c,previous)
            .setOnlyAlertOnce(true).setSubText(subtitle);
        if (reply!=null && NotificationPrivacy.showBody(c) && previous.extras.getInt(PREVIEW,0)==2)
            updated.setRemoteInputHistory(new CharSequence[]{reply});
        c.getSystemService(NotificationManager.class).notify(tag(row.thread),1,updated.build());
    }

    static void dismissExpired(Context c,List<Row> expired) {
        android.util.LongSparseArray<Long> rows=new android.util.LongSparseArray<>(expired.size());
        for (Row row : expired) rows.put(row.messageId,row.thread);
        dismissExact(c,rows);
    }

    static synchronized void dismissExact(Context c,android.util.LongSparseArray<Long> threadsByMessage) {
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        for (StatusBarNotification posted : manager.getActiveNotifications()) {
            Bundle extras=posted.getNotification().extras;
            Long thread=threadsByMessage.get(extras.getLong(MESSAGE,-1));
            if (posted.getId()==1 && thread!=null && extras.getLong(THREAD,-1)==thread)
                manager.cancel(posted.getTag(),posted.getId());
        }
    }

    static synchronized void dismissRead(Context c,long thread,long through) {
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        for (StatusBarNotification posted : manager.getActiveNotifications()) {
            Bundle extras=posted.getNotification().extras;
            long id=extras.getLong(MESSAGE,-1);
            if (posted.getId()==1 && extras.getLong(THREAD,-1)==thread && id>=0 && id<=through)
                manager.cancel(posted.getTag(),posted.getId());
        }
    }

    static synchronized void dismissThread(Context c,long thread) {
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        for (StatusBarNotification posted:manager.getActiveNotifications()) {
            Bundle extras=posted.getNotification().extras;
            if (posted.getId()==1 && extras.getLong(THREAD,-1)==thread)
                manager.cancel(posted.getTag(),posted.getId());
        }
    }
}
