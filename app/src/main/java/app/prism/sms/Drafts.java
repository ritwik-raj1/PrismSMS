package app.prism.sms;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Set;

/** Unsent text stays in Prism's private storage, separate from the SMS provider. */
final class Drafts {
    static final String NEW = "new";
    private final SharedPreferences saved;
    private final Set<String> replies = new HashSet<>();

    Drafts(Context context) {
        saved = context.getSharedPreferences("drafts",Context.MODE_PRIVATE);
    }

    static String key(Context context,long thread,String address) {
        if (address == null) address = "";
        if (thread < 0 && address.isEmpty()) return NEW;
        // Include the recipient so a recycled thread ID can't expose someone else's draft.
        return (thread >= 0 ? "chat:" + thread : "to") + ":" + Mailbox.senderKey(context,address);
    }

    String text(String key) { return saved.getString(key,""); }

    // Index just the thread prefixes on inbox entry. Scrolling past a number
    // without a draft shouldn't need a telephony lookup for its country code.
    void indexReplies() {
        replies.clear();
        for (String key : saved.getAll().keySet()) {
            if (!key.startsWith("chat:")) continue;
            int end = key.indexOf(':',5);
            if (end > 5) replies.add(key.substring(5,end));
        }
    }
    String preview(Context context,long thread,String address) {
        return replies.contains(Long.toString(thread)) ? text(key(context,thread,address)) : "";
    }
    String recipient(String key) { return saved.getString("recipient:" + key,""); }
    int sim(String key) { return saved.getInt("sim:" + key,SmsLines.AUTO); }

    void save(String key,String body,String recipient,int sim) {
        if (body.isEmpty()) {
            clear(key);
            return;
        }
        SharedPreferences.Editor edit = saved.edit().putString(key,body);
        if (recipient != null) {
            edit.putString("recipient:" + key,recipient);
            edit.putInt("sim:" + key,sim);
        }
        edit.apply();
    }

    void clear(String key) {
        saved.edit().remove(key).remove("recipient:" + key).remove("sim:" + key).apply();
    }
}
