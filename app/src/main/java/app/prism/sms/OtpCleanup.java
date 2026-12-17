package app.prism.sms;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.CancellationSignal;
import android.provider.Telephony;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Optional, recoverable cleanup of received verification codes. */
final class OtpCleanup {
    static final String[] LABELS = {"Off","24 hours","3 days","7 days","30 days"};
    private static final int[] DAYS = {0,1,3,7,30};
    private static final long SCAN_INTERVAL = TimeUnit.HOURS.toMillis(1);
    private static final long FULL_INTERVAL = TimeUnit.DAYS.toMillis(1);
    private static final int BATCH = 256;
    private static final Object SCAN = new Object();
    private static int revision;

    private static SharedPreferences settings(Context c) {
        return c.getSharedPreferences("otp_cleanup",Context.MODE_PRIVATE);
    }
    static SharedPreferences kept(Context c) {
        return c.getSharedPreferences("kept_otps",Context.MODE_PRIVATE);
    }
    static int choice(Context c) {
        int index = settings(c).getInt("choice",0);
        return index > 0 && index < DAYS.length ? index : 0;
    }
    static synchronized void setChoice(Context c,int index) {
        if (index < 0 || index >= DAYS.length) throw new IllegalArgumentException("Unknown OTP interval");
        revision++;
        settings(c).edit().putInt("choice",index).remove("last_scan").remove("last_full").apply();
    }
    // Archive changes, revised classifications and restore may affect older rows.
    static synchronized void invalidate(Context c) {
        revision++;
        SharedPreferences prefs=settings(c);
        if (prefs.contains("last_full")) prefs.edit().remove("last_full").apply();
    }

    private static boolean allowed(Context c) {
        return Messages.isDefault(c) && c.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    // Called by the periodic job and by the activity's reader. Never block a
    // settings change or hold the mailbox lock while scanning the SMS provider.
    static int run(Context c) { return run(c,null); }
    static int run(Context c,CancellationSignal cancellation) {
        synchronized (SCAN) {
            checkCanceled(cancellation);
            int startedAt;
            synchronized (OtpCleanup.class) { startedAt=revision; }
            int index = choice(c);
            if (index == 0 || !allowed(c)) return 0;
            long now = System.currentTimeMillis();
            long previous = settings(c).getLong("last_scan",0);
            if (previous > 0 && now >= previous && now - previous < SCAN_INTERVAL) return 0;
            long age=TimeUnit.DAYS.toMillis(DAYS[index]);
            long cutoff = now-age;
            long full=settings(c).getLong("last_full",0);
            boolean reconcile=full<=0 || previous<=0 || now<previous || now-full>=FULL_INTERVAL;
            long lastId=reconcile ? -1 : settings(c).getLong("last_id",-1);
            SharedPreferences archived = c.getSharedPreferences("archived_threads",Context.MODE_PRIVATE);
            SharedPreferences filed = Mailbox.messageArchive(c);
            SharedPreferences hidden = Mailbox.bin(c);
            SharedPreferences saved = kept(c);
            List<Row> expired = new ArrayList<>(BATCH);
            int moved=0;
            String where="type=? AND date>0 AND date<=?";
            String[] args={String.valueOf(Telephony.Sms.MESSAGE_TYPE_INBOX),String.valueOf(cutoff)};
            if (!reconcile) {
                // Include newly inserted older messages, not just messages that have aged out.
                where+=" AND (date>? OR _id>?)";
                args=new String[]{args[0],args[1],Long.toString(previous-age),Long.toString(lastId)};
            }
            try (Cursor cursor = c.getContentResolver().query(Telephony.Sms.CONTENT_URI,Row.COLUMNS,
                    where,args,null,cancellation)) {
                if (cursor == null) throw new IllegalStateException("SMS provider unavailable");
                while (cursor.moveToNext()) {
                    checkCanceled(cancellation);
                    Row row = new Row(cursor);
                    if (row.type != Telephony.Sms.MESSAGE_TYPE_INBOX || row.date <= 0 || row.date > cutoff) continue;
                    lastId=Math.max(lastId,row.messageId);
                    String key = row.key();
                    if (hidden.contains(key) || saved.contains(key) || filed.contains(key)
                            || archived.contains(Long.toString(row.thread))) continue;
                    // Use only the recognizer that supplies a tappable code.
                    // The category filter also accepts less certain references.
                    if (Otp.matchCode(row.body) != null) expired.add(row);
                    if (expired.size()>=BATCH) {
                        moved+=moveEligible(c,index,expired,cancellation,archived,filed,hidden,saved);
                        expired.clear();
                    }
                }
            }
            if (!expired.isEmpty()) moved+=moveEligible(c,index,expired,cancellation,archived,filed,hidden,saved);
            checkCanceled(cancellation);
            synchronized (OtpCleanup.class) {
                if (startedAt==revision && choice(c)==index && allowed(c)) {
                    SharedPreferences.Editor edit=settings(c).edit().putLong("last_scan",now).putLong("last_id",lastId);
                    if (reconcile) edit.putLong("last_full",now);
                    edit.apply();
                }
            }
            return moved;
        }
    }
    private static void checkCanceled(CancellationSignal signal) {
        if (signal!=null) signal.throwIfCanceled();
        if (Thread.currentThread().isInterrupted()) throw new android.os.OperationCanceledException();
    }
    private static int moveEligible(Context c,int index,List<Row> expired,CancellationSignal signal,
            SharedPreferences archived,SharedPreferences filed,SharedPreferences hidden,SharedPreferences saved) {
        synchronized (Mailbox.class) {
            checkCanceled(signal);
            if (choice(c)!=index || !allowed(c)) throw new android.os.OperationCanceledException();
            SharedPreferences choices=CategoryRules.preferences(c);
            CategoryRules rules=new CategoryRules(choices);
            expired.removeIf(row -> hidden.contains(row.key()) || saved.contains(row.key())
                || filed.contains(row.key()) || archived.contains(Long.toString(row.thread))
                || CategoryRules.starred(choices,row.key()) || correctedNonCode(rules,row));
            checkCanceled(signal);
            if (!expired.isEmpty() && !Mailbox.move(c,expired,false))
                throw new IllegalStateException("Could not save OTPs in Bin");
            return expired.size();
        }
    }

    private static boolean correctedNonCode(CategoryRules rules,Row row) {
        Category correction=rules.correction(row);
        return correction!=null && correction!=Category.OTP;
    }

    // Called under the mailbox lock before showing a restored SMS. This also
    // protects codes from older versions or manually deleted conversations.
    static void protectRestored(Context c,Set<String> keys) {
        SharedPreferences.Editor save = kept(c).edit();
        Mailbox.readExact(c,keys,row -> {
            if (row.type==Telephony.Sms.MESSAGE_TYPE_INBOX && Otp.matchCode(row.body)!=null)
                save.putBoolean(row.key(),true);
        });
        save.apply();
    }
}
