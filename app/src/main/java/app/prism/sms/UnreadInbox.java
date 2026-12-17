package app.prism.sms;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;
import android.util.LongSparseArray;
import java.util.*;

/** Only message identity is retained while the confirmation is visible. */
final class UnreadInbox {
    private static final String[] COLUMNS={"_id","thread_id","date"};
    private static final String UNREAD="type="+Telephony.Sms.MESSAGE_TYPE_INBOX+" AND read=0";
    private static final int BATCH=100;

    private static final class Entry {
        final long id,thread,date;
        Entry(Cursor c) { id=c.getLong(0); thread=c.getLong(1); date=c.getLong(2); }
        Entry(Row row) { id=row.messageId; thread=row.thread; date=row.date; }
    }

    private static final class Visibility {
        final SharedPreferences bin,archived,individual;
        Visibility(Context c) {
            bin=Mailbox.bin(c);
            archived=c.getSharedPreferences("archived_threads",Context.MODE_PRIVATE);
            individual=Mailbox.messageArchive(c);
        }
        boolean includes(Entry entry) {
            String key=entry.id+":"+entry.date;
            return !bin.contains(key) && !individual.contains(key) && !archived.contains(Long.toString(entry.thread));
        }
    }
    private final List<Entry> items=new ArrayList<>();
    int size() { return items.size(); }

    private static void requireAccess(Context c) {
        if (!Messages.isDefault(c) || c.checkSelfPermission(Manifest.permission.READ_SMS)!=PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Default SMS app and SMS access required");
    }

    static UnreadInbox capture(Context c,java.util.function.Predicate<Row> matches) {
        requireAccess(c);
        UnreadInbox inbox=new UnreadInbox();
        Visibility visible=new Visibility(c);
        // All only needs IDs. For one category apply exactly the same rules as its chip.
        String[] columns=matches==null ? COLUMNS : Row.COLUMNS;
        try (Cursor rows=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,columns,UNREAD,null,"_id DESC")) {
            if (rows==null) throw new IllegalStateException("SMS provider unavailable");
            while (rows.moveToNext()) {
                Row row=matches==null ? null : new Row(rows);
                Entry entry=row==null ? new Entry(rows) : new Entry(row);
                if (visible.includes(entry) && (row==null || matches.test(row))) inbox.items.add(entry);
            }
        }
        return inbox;
    }

    // Bounded batches avoid SQL bind and expression limits. Guard the ID with date and
    // thread so neither later deliveries nor a reused SMS ID can be marked by this action.
    int markRead(Context c) {
        LongSparseArray<Long> completed=new LongSparseArray<>(items.size());
        ContentValues flags=new ContentValues();
        flags.put("read",1); flags.put("seen",1);
        Visibility visible=new Visibility(c);
        try {
            for (int start=0;start<items.size();start+=BATCH) {
                synchronized (Mailbox.class) {
                    requireAccess(c);
                    List<Entry> batch=new ArrayList<>();
                    for (int i=start;i<Math.min(start+BATCH,items.size());i++) {
                        Entry entry=items.get(i);
                        if (visible.includes(entry)) batch.add(entry);
                    }
                    if (batch.isEmpty()) continue;
                    String match="("+String.join(" OR ",Collections.nCopies(batch.size(),
                        "(_id=? AND thread_id=? AND date=?)"))+")";
                    String[] args=new String[batch.size()*3];
                    int i=0;
                    for (Entry e:batch) {
                        args[i++]=Long.toString(e.id);
                        args[i++]=Long.toString(e.thread);
                        args[i++]=Long.toString(e.date);
                    }
                    ContentResolver resolver=c.getContentResolver();
                    int changed=resolver.update(Telephony.Sms.CONTENT_URI,flags,UNREAD+" AND "+match,args);
                    if (changed==batch.size()) {
                        for (Entry e:batch) completed.put(e.id,e.thread);
                    } else {
                        // A chat or notification action may have marked some entries meanwhile.
                        try (Cursor rows=resolver.query(Telephony.Sms.CONTENT_URI,new String[]{"_id","thread_id","date","read","seen"},
                                "type="+Telephony.Sms.MESSAGE_TYPE_INBOX+" AND "+match,args,null)) {
                            if (rows==null) throw new IllegalStateException("SMS provider unavailable");
                            boolean refused=false;
                            while (rows.moveToNext()) {
                                if (rows.getInt(3)==0 || rows.getInt(4)==0) { refused=true; continue; }
                                Entry e=new Entry(rows);
                                completed.put(e.id,e.thread);
                            }
                            if (refused) throw new IllegalStateException("Could not mark every SMS");
                        }
                    }
                }
            }
            return completed.size();
        } finally {
            if (completed.size()>0) NotificationActions.dismissExact(c,completed);
        }
    }
}
