package app.prism.sms;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.Telephony;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/**
 * One consistent snapshot per inbox pass. An exact correction wins over a learned pattern,
 * then a sender default, then classification. Stars are independent of all four.
 */
final class CategoryRules {
    private static final String ONE="one:", STAR="star:", RULE="rule:", SENDER="sender:";
    private final Map<String,?> values;
    private final Map<String,List<Rule>> patterns=new HashMap<>();
    private final Map<String,String> senderHashes=new HashMap<>();

    static SharedPreferences preferences(Context c) {
        return c.getSharedPreferences("message_categories",Context.MODE_PRIVATE);
    }
    private static final class Rule {
        final String key, signature;
        final Category category;
        Rule(String key,String signature,Category category) {
            this.key=key; this.signature=signature; this.category=category;
        }
    }
    CategoryRules(SharedPreferences prefs) {
        values=prefs.getAll();
        for (Map.Entry<String,?> e:values.entrySet()) {
            String key=e.getKey();
            if (!key.startsWith(RULE) || !(e.getValue() instanceof String)) continue;
            String value=(String)e.getValue();
            int divider=value.indexOf('|'), end=key.lastIndexOf(':');
            if (end<=RULE.length() || divider<=0) continue;
            Category category=parse(value.substring(0,divider));
            if (category!=null) patterns.computeIfAbsent(key.substring(0,end),k -> new ArrayList<>())
                .add(new Rule(key,value.substring(divider+1),category));
        }
    }
    private static Category parse(Object name) {
        if (name==null || "AUTO".equals(name) || "IMPORTANT".equals(name)) return null;
        for (Category c:Category.values()) if (c.name().equals(name)) return c;
        return null;
    }
    private static String hash(String s) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    // Don't collapse sender aliases or group all messages with the same company prefix.
    // Separate replies and received SMS, and prevent ordinary rules from swallowing OTPs.
    private String bucket(Row row) {
        if (row.address==null || row.address.trim().isEmpty() || "Unknown".equalsIgnoreCase(row.address)) return null;
        String sender=senderHashes.computeIfAbsent(row.address,a -> hash(a.trim().toUpperCase(Locale.ROOT)));
        return RULE+sender+(row.type==Telephony.Sms.MESSAGE_TYPE_INBOX ? ":in" : ":out");
    }
    private String template(Row row) {
        String signature=SmsPattern.signature(row.body);
        return signature.isEmpty() ? "" : (Category.isOtp(row.body) ? "1" : "0")+signature;
    }
    private Rule match(String bucket,String signature) {
        List<Rule> rules=patterns.get(bucket);
        if (rules==null || signature.isEmpty()) return null;
        Rule best=null;
        int score=0;
        boolean ambiguous=false;
        for (Rule rule:rules) {
            if (rule.signature.isEmpty() || signature.charAt(0)!=rule.signature.charAt(0)) continue;
            int candidate=SmsPattern.score(rule.signature.substring(1),signature.substring(1));
            if (candidate>score) {
                best=rule; score=candidate; ambiguous=false;
            } else if (candidate==score && best!=null && best.category!=rule.category) ambiguous=true;
        }
        return ambiguous ? null : best;
    }

    Category exact(Row row) {
        Object individual=values.get(ONE+row.key());
        return parse(individual!=null ? individual : values.get(row.key()));
    }
    Category correction(Row row) {
        Category one=exact(row);
        if (one!=null || patterns.isEmpty()) return one;
        String bucket=bucket(row);
        if (!patterns.containsKey(bucket)) return null;
        Rule best=match(bucket,template(row));
        return best==null ? null : best.category;
    }
    Category sender(Row row) { return parse(values.get(SENDER+row.thread)); }
    Category resolved(Row row,Category automatic,Category correction) {
        return Category.resolve(automatic,correction,sender(row),Category.personalNumber(row.address));
    }
    boolean personal(Row row,Category correction) {
        return resolved(row,Category.GENERAL,correction)==Category.PERSONAL;
    }

    boolean starred(Row row) { return Boolean.TRUE.equals(values.get(STAR+row.key())); }

    // The signature is computed once for the correction dialog, even if the user switches scope.
    final class Choice {
        final Row row;
        final String bucket, signature;
        final Rule previous;
        Choice(Row row) {
            this.row=row;
            bucket=bucket(row);
            signature=bucket==null ? "" : template(row);
            previous=match(bucket,signature);
        }
        boolean canLearn() { return !signature.isEmpty(); }
        Category learned() { return previous==null ? null : previous.category; }
        void save(SharedPreferences prefs,boolean similar,Category category) {
            if (category==Category.IMPORTANT || (similar && !canLearn())) throw new IllegalArgumentException();
            SharedPreferences.Editor edit=prefs.edit();
            String key=row.key();
            if (!similar || category!=null) edit.remove(ONE+key).remove(key);
            if (similar) {
                if (previous!=null) edit.remove(previous.key);
                if (category!=null) {
                    String ruleKey=bucket+":"+hash(signature);
                    edit.putString(ruleKey,category.name()+"|"+signature);
                }
            } else if (category!=null) edit.putString(ONE+key,category.name());
            edit.apply();
        }
    }

    static boolean starred(SharedPreferences prefs,String key) { return prefs.getBoolean(STAR+key,false); }
    static void star(SharedPreferences prefs,String key,boolean enabled) {
        SharedPreferences.Editor edit=prefs.edit();
        if (enabled) edit.putBoolean(STAR+key,true); else edit.remove(STAR+key);
        edit.apply();
    }
    static void eraseMessage(SharedPreferences.Editor edit,String key) {
        edit.remove(key).remove(ONE+key).remove(STAR+key);
    }
    static int count(SharedPreferences prefs) {
        int n=0;
        for (String key:prefs.getAll().keySet()) if (key.startsWith(RULE)) n++;
        return n;
    }
    static void forget(SharedPreferences prefs) {
        SharedPreferences.Editor edit=prefs.edit();
        for (String key:prefs.getAll().keySet()) if (key.startsWith(RULE)) edit.remove(key);
        edit.apply();
    }

    // Only old explicit Important choices become stars. Never star future SMS by inference.
    static void upgrade(Context c) {
        SharedPreferences prefs=preferences(c);
        Map<String,?> old=prefs.getAll();
        if (old.isEmpty()) return;
        Set<String> senders=new HashSet<>();
        SharedPreferences.Editor edit=prefs.edit();
        boolean changed=false;
        for (Map.Entry<String,?> entry:old.entrySet()) {
            String key=entry.getKey();
            if (key.startsWith(SENDER) && "IMPORTANT".equals(entry.getValue())) {
                senders.add(key.substring(SENDER.length()));
            } else if (!key.isEmpty() && Character.isDigit(key.charAt(0)) && key.matches("[0-9]+:[0-9]+")) {
                if ("IMPORTANT".equals(entry.getValue())) edit.putBoolean(STAR+key,true);
                else if (parse(entry.getValue())!=null && !old.containsKey(ONE+key))
                    edit.putString(ONE+key,(String)entry.getValue());
            } else continue;
            edit.remove(key);
            changed=true;
        }
        if (!changed) return;
        if (!senders.isEmpty()) {
            try (Cursor cursor=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                    new String[]{"thread_id","_id","date","body"},null,null,null)) {
                if (cursor==null) return;
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted()) return;
                    if (!senders.contains(cursor.getString(0))) continue;
                    if (cursor.isNull(3) || !Category.isOtp(cursor.getString(3)))
                        edit.putBoolean(STAR+cursor.getLong(1)+":"+cursor.getLong(2),true);
                }
            }
        }
        edit.apply();
    }
}
