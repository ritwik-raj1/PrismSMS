package app.prism.sms;

import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.os.CancellationSignal;
import android.provider.Telephony;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import java.util.*;
import java.util.function.Consumer;

final class Mailbox {
    static final String[] PERIODS = {"7 days","30 days","3 months","6 months","1 year"};
    static SharedPreferences bin(Context c) { return c.getSharedPreferences("bin",0); }
    static SharedPreferences messageArchive(Context c) { return c.getSharedPreferences("archived_messages",0); }
    static SharedPreferences blocked(Context c) { return c.getSharedPreferences("blocked_senders",0); }
    private static SharedPreferences settings(Context c) { return c.getSharedPreferences("bin_settings",0); }

    static String senderKey(Context c,String sender) {
        if (sender == null) return "";
        String value = sender.trim();
        if (!value.matches("[+0-9() .-]+")) return value.toUpperCase(Locale.ROOT);
        String country = c.getSystemService(TelephonyManager.class).getNetworkCountryIso();
        if (country == null || country.isEmpty()) country = Locale.getDefault().getCountry();
        String canonical = PhoneNumberUtils.formatNumberToE164(value,country.toUpperCase(Locale.ROOT));
        return canonical != null ? canonical : PhoneNumberUtils.normalizeNumber(value);
    }
    static boolean matches(String address,String body,long date,int type,String needle,long since,int direction) {
        if (date < since || (direction == 1 && type != Telephony.Sms.MESSAGE_TYPE_INBOX)
            || (direction == 2 && type != Telephony.Sms.MESSAGE_TYPE_SENT)) return false;
        return body.toLowerCase(Locale.ROOT).contains(needle) ||
            (address != null && address.toLowerCase(Locale.ROOT).contains(needle));
    }
    static int period(Context c) { return settings(c).getInt("retention",1); }
    static long expires(long moved,int period) {
        Calendar time = Calendar.getInstance();
        time.setTimeInMillis(moved);
        switch (period) {
            case 0: time.add(Calendar.DAY_OF_MONTH,7); break;
            case 2: time.add(Calendar.MONTH,3); break;
            case 3: time.add(Calendar.MONTH,6); break;
            case 4: time.add(Calendar.YEAR,1); break;
            default: time.add(Calendar.DAY_OF_MONTH,30);
        }
        return time.getTimeInMillis();
    }
    static synchronized void setPeriod(Context c,int value) {
        settings(c).edit().putInt("retention",value).apply();
    }
    // Keep the provider ID + date as the key. Individual SMS (including older
    // versions' entries) have a timestamp, whole chats share a deletion token.
    static long movedAt(Object marker) {
        if (marker instanceof Long) return (Long)marker;
        String value = (String)marker;
        return Long.parseLong(value.substring(0,value.indexOf(':')));
    }
    static String token(String key,Object marker) {
        return marker instanceof String ? (String)marker : "sms:" + key + ":" + marker;
    }
    // An ID can be reused. Match its original date before returning any content.
    static void readExact(Context c,Set<String> keys,Consumer<Row> consume) {
        List<String> ids=new ArrayList<>(keys.size());
        for (String key:keys) {
            int colon=key.indexOf(':');
            if (colon>0) ids.add(key.substring(0,colon));
        }
        for (int i=0;i<ids.size();i+=400) {
            if (Thread.currentThread().isInterrupted()) throw new android.os.OperationCanceledException();
            if (!Messages.isDefault(c)) throw new SecurityException("Default SMS app required");
            String[] args=ids.subList(i,Math.min(i+400,ids.size())).toArray(new String[0]);
            String where="_id IN ("+String.join(",",Collections.nCopies(args.length,"?"))+")";
            try (Cursor rows=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,Row.COLUMNS,where,args,null)) {
                if (rows==null) throw new IllegalStateException("SMS provider unavailable");
                while (rows.moveToNext()) {
                    if (keys.contains(rows.getLong(6)+":"+rows.getLong(1))) consume.accept(new Row(rows));
                }
            }
        }
    }
    static synchronized boolean move(Context c,List<Row> rows,boolean conversations) {
        if (!Messages.isDefault(c)) return false;
        SharedPreferences hidden = bin(c);
        SharedPreferences.Editor edit = hidden.edit();
        long now = System.currentTimeMillis();
        String batch = conversations ? now + ":" + UUID.randomUUID() + ":" : null;
        for (Row row : rows) {
            String key = row.key();
            if (hidden.contains(key)) continue;
            if (conversations) edit.putString(key,batch + row.thread);
            else edit.putLong(key,now);
        }
        boolean moved=edit.commit();
        if (moved) {
            InboxPreview.clear(c);
            try { NotificationActions.dismissExpired(c,rows); }
            catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Could not dismiss hidden notifications"); }
            for (Row row:rows) cancelReminder(c,row.key());
        }
        return moved;
    }
    private static void cancelReminder(Context c,String key) {
        try { SmsReminders.cancelForMessage(c,key); }
        catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Could not remove hidden reminder"); }
    }

    // Return completed Bin items, counting all SMS in a conversation as one.
    static synchronized int restore(Context c,Set<String> targets) {
        if (targets.isEmpty() || !Messages.isDefault(c)) return 0;
        SharedPreferences hidden = bin(c);
        long now = System.currentTimeMillis();
        int retention = period(c);
        Set<String> restored = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (Map.Entry<String,?> entry : hidden.getAll().entrySet()) {
            String target = token(entry.getKey(),entry.getValue());
            if (!targets.contains(target)) continue;
            if (!restored.contains(target) && expires(movedAt(entry.getValue()),retention) <= now) continue;
            restored.add(target);
            keys.add(entry.getKey());
        }
        return !keys.isEmpty() && restoreKeys(c,keys) ? restored.size() : 0;
    }
    // A file may cover only part of a binned conversation. Leave all other SMS in place.
    static synchronized boolean restoreKeys(Context c,Set<String> keys) {
        OtpCleanup.protectRestored(c,keys);
        SharedPreferences.Editor edit = bin(c).edit();
        for (String key:keys) edit.remove(key);
        return edit.commit();
    }

    static synchronized int deletePermanently(Context c,Set<String> targets) {
        if (targets.isEmpty() || !Messages.isDefault(c)) return 0;
        return erase(c,bin(c).getAll(),targets,null);
    }

    static void purge(Context c) { purge(c,null); }
    static synchronized void purge(Context c,CancellationSignal cancellation) {
        if (cancellation!=null) cancellation.throwIfCanceled();
        if (!Messages.isDefault(c)) return;
        long now = System.currentTimeMillis();
        int retention = period(c);
        Map<String,?> hidden = bin(c).getAll();
        Set<String> targets = new HashSet<>();
        Map<Object,Boolean> expired = new HashMap<>();
        for (Map.Entry<String,?> entry : hidden.entrySet()) {
            if (expired.computeIfAbsent(entry.getValue(),marker -> expires(movedAt(marker),retention) <= now))
                targets.add(token(entry.getKey(),entry.getValue()));
        }
        if (!targets.isEmpty()) erase(c,hidden,targets,cancellation);
    }

    // Both callers hold the mailbox lock. Intersect the confirmed tokens with
    // current Bin membership so restoration or a later deletion wins a race.
    private static int erase(Context c,Map<String,?> hidden,Set<String> targets,CancellationSignal cancellation) {
        List<String> keys = new ArrayList<>();
        Set<String> completed = new HashSet<>();
        for (Map.Entry<String,?> entry : hidden.entrySet()) {
            String target = token(entry.getKey(),entry.getValue());
            if (!targets.contains(target)) continue;
            keys.add(entry.getKey());
            completed.add(target);
        }
        if (keys.isEmpty()) return 0;
        InboxPreview.clear(c);
        SharedPreferences.Editor removed = bin(c).edit();
        SharedPreferences.Editor filed = messageArchive(c).edit();
        SharedPreferences.Editor kept = OtpCleanup.kept(c).edit();
        SharedPreferences.Editor categories = CategoryRules.preferences(c).edit();
        try {
            for (int i=0; i<keys.size(); i+=100) {
                if (cancellation!=null) cancellation.throwIfCanceled();
                if (!Messages.isDefault(c)) throw new SecurityException("Default SMS app required");
                List<String> batch = keys.subList(i,Math.min(i+100,keys.size()));
                Set<String> remaining = deleteBatch(c,batch,cancellation);
                for (String key : batch) {
                    if (remaining.contains(key)) {
                        completed.remove(token(key,hidden.get(key)));
                        continue;
                    }
                    removed.remove(key);
                    filed.remove(key);
                    kept.remove(key);
                    CategoryRules.eraseMessage(categories,key);
                    cancelReminder(c,key);
                }
            }
        } finally {
            // Retain progress if the provider rejects a later batch.
            removed.apply(); filed.apply(); kept.apply(); categories.apply();
        }
        return completed.size();
    }

    private static Set<String> deleteBatch(Context context,List<String> keys,CancellationSignal cancellation) {
        ContentResolver resolver=context.getContentResolver();
        // Match exact pairs, never a sender or thread. IDs can be reused.
        String where = String.join(" OR ",Collections.nCopies(keys.size(),"(_id=? AND date=?)"));
        String[] args = new String[keys.size()*2];
        int i = 0;
        for (String key : keys) {
            int divider = key.indexOf(':');
            args[i++] = key.substring(0,divider);
            args[i++] = key.substring(divider+1);
        }
        android.util.LongSparseArray<Long> notices=new android.util.LongSparseArray<>();
        // An old app version may have left a notification in place when moving to Bin.
        try (Cursor rows=resolver.query(Telephony.Sms.CONTENT_URI,new String[]{"_id","thread_id"},where,args,null,cancellation)) {
            if (rows!=null) while (rows.moveToNext()) notices.put(rows.getLong(0),rows.getLong(1));
        }
        if (cancellation!=null) cancellation.throwIfCanceled();
        int deleted=resolver.delete(Telephony.Sms.CONTENT_URI,where,args);
        // A skipped SMS must remain in the Bin, even if its siblings were deleted.
        Set<String> remaining = new HashSet<>();
        if (deleted!=keys.size()) try (Cursor cursor = resolver.query(Telephony.Sms.CONTENT_URI,new String[]{"_id","date"},where,args,null)) {
            if (cursor == null) return new HashSet<>(keys);
            while (cursor.moveToNext()) {
                remaining.add(cursor.getLong(0)+":"+cursor.getLong(1));
                notices.remove(cursor.getLong(0));
            }
        }
        if (notices.size()>0) try { NotificationActions.dismissExact(context,notices); }
        catch (RuntimeException unavailable) { android.util.Log.w("PrismSMS","Could not dismiss removed notifications"); }
        return remaining;
    }
    static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(101) == null)
            scheduler.schedule(new JobInfo.Builder(101,new ComponentName(c,BinCleanup.class))
                .setPeriodic(12L*60*60*1000).setPersisted(true).build());
    }
}
