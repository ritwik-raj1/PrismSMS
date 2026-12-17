package app.prism.sms;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Each sendable revision has its own immutable ID, including retries. */
final class ScheduledMessages {
    private static final long RESULT_TIMEOUT=15*60_000L;
    private enum Phase { QUEUED, SUBMITTED, FAILED, REVIEW }

    static final class Item {
        final String id,address,body;
        final long at,outboxId,outboxDate;
        final int sim,parts;
        final boolean failed,review,submitted;
        private final Phase phase;

        Item(String id,String address,String body,long at,int sim,Phase phase,long row,long date,int parts) {
            this.id=id; this.address=address; this.body=body; this.at=at; this.sim=sim;
            this.phase=phase; this.outboxId=row; this.outboxDate=date; this.parts=parts;
            this.review=phase==Phase.REVIEW;
            this.failed=review || phase==Phase.FAILED;
            this.submitted=phase==Phase.SUBMITTED;
        }

        Item revise(Phase next) {
            return new Item(UUID.randomUUID().toString(),address,body,at,sim,next,outboxId,outboxDate,parts);
        }
    }

    static SharedPreferences preferences(Context c) { return c.getSharedPreferences("scheduled_messages",Context.MODE_PRIVATE); }

    private static List<Item> items(Context c,boolean includeSubmitted) {
        List<Item> result=new ArrayList<>();
        for (Map.Entry<String,?> entry:preferences(c).getAll().entrySet()) {
            if (!(entry.getValue() instanceof String)) continue;
            Item item=read(c,(String)entry.getValue(),entry.getKey());
            if (item!=null && (includeSubmitted || !item.submitted)) result.add(item);
        }
        return result;
    }

    static List<Item> all(Context c) {
        List<Item> result=items(c,false);
        result.sort(Comparator.comparingLong(item -> item.at));
        return result;
    }

    static int count(Context c) { return items(c,false).size(); }

    private static Item get(Context c,String id) {
        return read(c,preferences(c).getString(id,null),id);
    }

    private static boolean allowed(Context c) {
        return NotificationPrivacy.canRead(c)
            && c.checkSelfPermission(Manifest.permission.SEND_SMS)==PackageManager.PERMISSION_GRANTED;
    }

    // Commit before any radio call. A rejected commit can still have changed the
    // in-memory preferences, so roll back that copy as well.
    private static boolean replace(Context c,Item old,Item next) {
        SharedPreferences prefs=preferences(c);
        String before=old==null ? null : prefs.getString(old.id,null);
        SharedPreferences.Editor edit=prefs.edit();
        if (old!=null) edit.remove(old.id);
        if (next!=null) edit.putString(next.id,write(c,next));
        if (edit.commit()) return true;
        SharedPreferences.Editor restore=prefs.edit();
        if (next!=null) restore.remove(next.id);
        if (before!=null) restore.putString(old.id,before);
        restore.commit();
        return false;
    }

    static synchronized String add(Context c,String address,String body,long at,int sim) {
        if (!NotificationReply.canReply(address) || body==null || body.trim().isEmpty() || at<=System.currentTimeMillis())
            throw new IllegalArgumentException("Choose a future time and enter a message.");
        if (body.length()>60000) throw new IllegalArgumentException("This message is too long to schedule.");
        Item item=new Item(UUID.randomUUID().toString(),address,body,at,sim,Phase.QUEUED,-1,0,0);
        if (!enqueue(c,null,item)) throw new IllegalStateException("Could not schedule. Check the selected SIM and SMS access.");
        return item.id;
    }

    static synchronized boolean reschedule(Context c,String id,long at) {
        Item old=get(c,id);
        if (old==null || old.submitted || at<=System.currentTimeMillis()) return false;
        Item item=new Item(UUID.randomUUID().toString(),old.address,old.body,at,old.sim,Phase.QUEUED,-1,0,0);
        return enqueue(c,old,item);
    }

    private static boolean enqueue(Context c,Item old,Item item) {
        if (!allowed(c) || ScheduleBinding.current(c).isEmpty() || item.sim<0
                || SmsLines.resolve(c,SmsLines.active(c,false),item.sim)!=item.sim) return false;
        try {
            ScheduledSendReceiver.schedule(c,item.id,item.at);
            if (!replace(c,old,item)) { ScheduledSendReceiver.disarm(c,item.id); return false; }
        } catch (RuntimeException unavailable) {
            ScheduledSendReceiver.disarm(c,item.id); return false;
        }
        if (old!=null) clearNotice(c,old.id);
        ScheduledNotices.post(c,item,false);
        return true;
    }

    private static void clearNotice(Context c,String id) {
        ScheduledSendReceiver.disarm(c,id);
        ScheduledNotices.dismiss(c,id);
    }

    static synchronized boolean cancel(Context c,String id) {
        Item item=get(c,id);
        if (item==null || item.submitted || !replace(c,item,null)) return false;
        clearNotice(c,id);
        return true;
    }

    static synchronized void manualAction(Context c,String id,String action) {
        Item item=get(c,id);
        if (!allowed(c) || item==null || item.review || item.submitted
                || !ScheduledNotices.canAct(c,id)) return;
        if (ScheduledSendReceiver.CANCEL.equals(action)) cancel(c,id);
        else if (ScheduledSendReceiver.SEND_NOW.equals(action)) dispatch(c,id);
    }

    static synchronized void fire(Context c,String id) {
        Item item=get(c,id);
        if (item==null || item.failed) return;
        if (!allowed(c)) { pause(c,item); return; }
        if (item.submitted) { reconcile(c,item); return; }
        if (item.at>System.currentTimeMillis()) {
            ScheduledSendReceiver.schedule(c,id,item.at);
            return;
        }
        dispatch(c,id);
    }

    static synchronized void dispatch(Context c,String id) {
        Item item=get(c,id);
        if (item==null || item.submitted) return;
        if (!allowed(c)) { pause(c,item); return; }
        try {
            if (item.sim<0) throw new IllegalStateException("SIM required");
            Messages.sendScheduled(c,item);
        } catch (RuntimeException failed) {
            Item current=get(c,id);
            if (current!=null) transition(c,current,current.submitted || current.review ? Phase.REVIEW : Phase.FAILED);
            return;
        }
        // The provider row is now visible. Its sent callbacks own the outcome.
        Item submitted=get(c,id);
        if (submitted!=null && submitted.submitted) {
            awaitResult(c,submitted);
            ScheduledNotices.post(c,submitted,false);
        }
    }

    static synchronized void claim(Context c,Item original,long row,long date,int parts) {
        Item current=get(c,original.id);
        if (!allowed(c) || current==null || current.submitted || current.phase!=original.phase
                || ScheduleBinding.current(c).isEmpty())
            throw new IllegalStateException("Schedule changed");
        Item claimed=new Item(current.id,current.address,current.body,current.at,current.sim,Phase.SUBMITTED,row,date,parts);
        if (!replace(c,current,claimed)) throw new IllegalStateException("Could not save submission");
    }

    static synchronized void complete(Context c,String id,long row,long date,boolean success) {
        Item item=get(c,id);
        // A timeout rotates the revision to invalidate stale Send now taps.
        // A late part can still resolve that review by exact provider identity.
        if (item==null) {
            for (Item queued:items(c,true)) {
                if (queued.review && queued.outboxId==row && queued.outboxDate==date) {
                    item=queued; break;
                }
            }
        }
        if (item==null || (!item.submitted && !item.review) || item.outboxId!=row || item.outboxDate!=date) return;
        if (!success) {
            transition(c,item,item.parts>1 ? Phase.REVIEW : Phase.FAILED);
            return;
        }
        if (replace(c,item,null)) {
            ScheduledSendReceiver.disarm(c,item.id);
            ScheduledNotices.post(c,item,true);
        }
    }

    private static void transition(Context c,Item item,Phase next) {
        Item revised=item.revise(next);
        if (!replace(c,item,revised)) return;
        clearNotice(c,item.id);
        ScheduledNotices.post(c,revised,false);
    }

    private static void pause(Context c,Item item) {
        if (!item.submitted && !item.failed) replace(c,item,item.revise(Phase.REVIEW));
        clearNotice(c,item.id);
    }

    private static void awaitResult(Context c,Item item) {
        try { ScheduledSendReceiver.schedule(c,item.id,item.outboxDate+RESULT_TIMEOUT); }
        catch (RuntimeException unavailable) { /* Reconcile on boot or foreground. */ }
    }

    private static void reconcile(Context c,Item item) {
        try (Cursor row=c.getContentResolver().query(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI,item.outboxId),
                new String[]{"date","type"},null,null,null)) {
            if (row!=null && row.moveToFirst() && row.getLong(0)==item.outboxDate) {
                int type=row.getInt(1);
                if (type==Telephony.Sms.MESSAGE_TYPE_SENT || type==Telephony.Sms.MESSAGE_TYPE_FAILED) {
                    complete(c,item.id,item.outboxId,item.outboxDate,type==Telephony.Sms.MESSAGE_TYPE_SENT);
                    return;
                }
            }
        } catch (RuntimeException unavailable) { /* Never retry an uncertain submission automatically. */ }
        if (System.currentTimeMillis()>=item.outboxDate+RESULT_TIMEOUT) transition(c,item,Phase.REVIEW);
        else awaitResult(c,item);
    }

    static synchronized void rescheduleAll(Context c) {
        boolean ready=allowed(c);
        if (ready) Sent.prune(c);
        for (Item item:items(c,true)) {
            if (!ready) { pause(c,item); continue; }
            if (item.submitted) { reconcile(c,item); continue; }
            if (!item.failed) {
                try { ScheduledSendReceiver.schedule(c,item.id,item.at); }
                catch (RuntimeException unavailable) { transition(c,item,Phase.FAILED); continue; }
            } else ScheduledSendReceiver.disarm(c,item.id);
            ScheduledNotices.post(c,item,false);
        }
    }

    static synchronized void refreshNotifications(Context c) {
        for (Item item:items(c,true)) ScheduledNotices.post(c,item,false);
    }

    private static String write(Context c,Item item) {
        JSONObject value=new JSONObject();
        try {
            value.put("address",item.address); value.put("body",item.body); value.put("at",item.at);
            value.put("sim",item.sim); value.put("phase",item.phase.name());
            value.put("install",ScheduleBinding.current(c));
            value.put("row",item.outboxId); value.put("date",item.outboxDate); value.put("parts",item.parts);
            return value.toString();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Item read(Context c,String json,String id) {
        if (json==null) return null;
        try {
            JSONObject value=new JSONObject(json);
            String local=ScheduleBinding.current(c);
            boolean bound=!local.isEmpty() && local.equals(value.optString("install",""));
            Phase phase=bound ? Phase.valueOf(value.optString("phase","REVIEW")) : Phase.REVIEW;
            return new Item(id,value.getString("address"),value.getString("body"),value.getLong("at"),
                value.optInt("sim",SmsLines.AUTO),phase,bound ? value.optLong("row",-1) : -1,
                bound ? value.optLong("date",0) : 0,bound ? value.optInt("parts",0) : 0);
        } catch (JSONException | IllegalArgumentException invalid) { return null; }
    }
}
