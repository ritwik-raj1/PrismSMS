package app.prism.sms;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Set;

/** Private per-conversation pin and notification preferences. */
final class ConversationPrefs {
    private static final String FILE="conversation_preferences";
    private static final String PIN="pin:";
    private static final String MUTE="mute:";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE,Context.MODE_PRIVATE);
    }
    static boolean pinned(Context c,long thread) {
        return prefs(c).getBoolean(PIN+thread,false);
    }
    static boolean muted(Context c,long thread) {
        return prefs(c).getBoolean(MUTE+thread,false);
    }
    static void setPinned(Context c,long thread,boolean value) {
        prefs(c).edit().putBoolean(PIN+thread,value).apply();
    }
    static void setMuted(Context c,long thread,boolean value) {
        prefs(c).edit().putBoolean(MUTE+thread,value).apply();
    }
    static Set<Long> pinnedThreads(Context c) { return threads(c,PIN); }
    private static Set<Long> threads(Context c,String prefix) {
        Set<Long> result=new HashSet<>();
        for (String key:prefs(c).getAll().keySet()) {
            if (!key.startsWith(prefix)) continue;
            try { if (prefs(c).getBoolean(key,false)) result.add(Long.parseLong(key.substring(prefix.length()))); }
            catch (RuntimeException ignored) { }
        }
        return result;
    }
}
