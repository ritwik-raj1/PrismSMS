package app.prism.sms;

import android.content.Context;
import android.database.Cursor;
import android.provider.Telephony;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Stream provider rows. A cold All tab only needs identities and read state for older SMS. */
final class SmsRepository {
    private static final String[] HEADERS={"thread_id","date","_id","type","read"};
    private static final int MAX_ROWS=12000, MAX_CHARS=2000000;
    private static final String NEWEST="date DESC, _id DESC";

    static final class Snapshot {
        List<Row> rows=new ArrayList<>();
        private long chars;
        void add(Row row) {
            if (rows==null) return;
            if (rows.size()>=MAX_ROWS || (chars+=row.body.length())>MAX_CHARS) rows=null;
            else rows.add(row);
        }
    }

    static Row read(Cursor cursor,boolean headerOnly) {
        if (!headerOnly) return new Row(cursor);
        int type=cursor.getInt(3);
        return new Row(cursor.getLong(0),cursor.getLong(2),cursor.getLong(1),null,"",
            type,SmsLines.AUTO,type==Telephony.Sms.MESSAGE_TYPE_INBOX && cursor.getInt(4)==0 ? 1 : 0);
    }
    static Cursor query(Context c,boolean headers,String where,String[] args,boolean oldestFirst) {
        if (!NotificationPrivacy.canRead(c)) throw new SecurityException();
        Cursor cursor=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,headers ? HEADERS : Row.COLUMNS,
            where,args,oldestFirst ? "date ASC, _id ASC" : NEWEST);
        if (cursor==null) throw new IllegalStateException("SMS unavailable");
        return cursor;
    }

    // Stop retaining bodies the moment either budget is reached. Very large inboxes
    // use a separate unread-only pass rather than materializing the full history.
    static List<Row> snapshot(Context c,BooleanSupplier cancelled) {
        Snapshot cache=new Snapshot();
        try (Cursor rows=query(c,false,null,null,false)) {
            if (rows.getCount()>MAX_ROWS) return null;
            while (rows.moveToNext()) {
                if (cancelled.getAsBoolean()) return null;
                cache.add(new Row(rows));
                if (cache.rows==null) return null;
            }
        }
        return cache.rows;
    }
    static void unread(Context c,BooleanSupplier cancelled,Consumer<Row> accept) {
        try (Cursor rows=query(c,false,"type=? AND read=0",
                new String[]{Integer.toString(Telephony.Sms.MESSAGE_TYPE_INBOX)},false)) {
            while (rows.moveToNext()) {
                if (cancelled.getAsBoolean()) return;
                accept.accept(new Row(rows));
            }
        }
    }
}
