package app.prism.sms;

import android.database.Cursor;
import android.provider.Telephony;
import java.util.Base64;

final class Row {
    static final String[] COLUMNS={"thread_id","date","address","body","type","read","_id","sub_id"};
    final long thread,date; final String address,body; final int type,simId;
    final long messageId;
    final ScheduledMessages.Item scheduled;
    boolean unread;
    int unreadCount;
    // Cached only on the inbox reader. New corrections invalidate this decision.
    int decisionVersion=-1;
    Category correction;
    private String predictionKey;
    Row identity() { return new Row(thread,messageId,date,null,"",type,simId,unreadCount); }
    String key() { return messageId + ":" + date; }
    String predictionKey() {
        if (predictionKey == null) {
            try {
                java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
                String sender = address == null ? "" : address;
                digest.update((sender.length() + ":" + sender).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                byte[] hash = digest.digest(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                predictionKey = key() + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }
        return predictionKey;
    }
    // An unread preview must never change the read state of the actual latest SMS.
    Row(Row latest) {
        thread=latest.thread; date=latest.date; address=latest.address; body=latest.body;
        type=latest.type; simId=latest.simId; messageId=latest.messageId; unread=latest.unread;
        unreadCount=latest.unreadCount; scheduled=latest.scheduled;
    }
    Row(long thread, long id, long date, String address, String body, int type, int simId, int unreadCount) {
        this.thread = thread;
        this.messageId = id;
        this.date = date;
        this.address = address;
        this.body = body;
        this.type = type;
        this.simId = simId;
        this.unreadCount = unreadCount;
        unread = unreadCount > 0;
        scheduled = null;
    }
    Row(long thread,ScheduledMessages.Item item) {
        this.thread=thread; date=item.at; address=item.address; body=item.body;
        type=Telephony.Sms.MESSAGE_TYPE_OUTBOX; simId=item.sim;
        java.util.UUID stable=java.util.UUID.nameUUIDFromBytes(item.id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        messageId=Long.MIN_VALUE | (stable.getLeastSignificantBits() & Long.MAX_VALUE);
        unread=false; unreadCount=0; scheduled=item;
    }
    Row(Cursor c) {
        thread=c.getLong(0); date=c.getLong(1); address=c.getString(2); body=c.isNull(3) ? "" : c.getString(3);
        type=c.getInt(4); messageId=c.getLong(6);
        int simColumn = c.getColumnIndex("sub_id");
        simId = simColumn < 0 || c.isNull(simColumn) ? SmsLines.AUTO : c.getInt(simColumn);
        unread=type==Telephony.Sms.MESSAGE_TYPE_INBOX && c.getInt(5)==0;
        unreadCount=unread ? 1 : 0; scheduled=null;
    }
}

