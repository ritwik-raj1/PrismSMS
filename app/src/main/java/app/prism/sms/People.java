package app.prism.sms;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.PhoneLookup;
import android.telephony.PhoneNumberUtils;
import java.util.*;

final class People {
    static class Entry {
        final String name, number;
        Entry(String name,String number) { this.name=name; this.number=number; }
        @Override public String toString() { return name + "  ·  " + number; }
    }
    final List<Entry> entries = new ArrayList<>();
    final Map<String,String> names = new HashMap<>();
    private String country = "";

    static boolean numeric(String value) { return value != null && value.matches("[+0-9(). #*-]+"); }
    static String initial(String sender,String name) {
        String text = name;
        if (text == null || text.trim().isEmpty()) {
            text = sender == null ? "" : sender.trim();
            if (numeric(text)) return "";
            String[] parts = text.split("-");
            if (parts.length >= 2 && parts[0].matches("(?i)[a-z]{2}") && !parts[1].isEmpty()) text = parts[1];
        }
        text = text.trim().toUpperCase(Locale.ROOT);
        return text.isEmpty() ? "?" : text.substring(0,text.offsetByCodePoints(0,1));
    }
    static People read(Context context) {
        People result = new People();
        android.telephony.TelephonyManager sim = context.getSystemService(android.telephony.TelephonyManager.class);
        String iso = sim == null ? null : sim.getNetworkCountryIso();
        result.country = iso == null || iso.isEmpty() ? Locale.getDefault().getCountry() : iso.toUpperCase(Locale.ROOT);
        Set<String> unique = new HashSet<>();
        try (Cursor c=context.getContentResolver().query(Phone.CONTENT_URI,
                new String[]{Phone.DISPLAY_NAME,Phone.NUMBER,Phone.NORMALIZED_NUMBER},null,null,Phone.DISPLAY_NAME+" COLLATE NOCASE")) {
            while (c!=null && c.moveToNext()) {
                String name=c.getString(0), number=c.getString(1), canonical=c.getString(2);
                if (name==null || number==null) continue;
                String key=PhoneNumberUtils.normalizeNumber(number);
                if (key.isEmpty() || !unique.add(name+"|"+key)) continue;
                result.entries.add(new Entry(name,number));
                result.names.putIfAbsent(key,name);
                if (canonical==null) canonical=PhoneNumberUtils.formatNumberToE164(number,result.country);
                if (canonical!=null) result.names.putIfAbsent(canonical,name);
            }
        } catch (SecurityException ignored) { return new People(); }
        return result;
    }
    String name(String number) {
        if (names.isEmpty() || !numeric(number)) return null;
        String direct=names.get(PhoneNumberUtils.normalizeNumber(number));
        return direct != null ? direct : names.get(PhoneNumberUtils.formatNumberToE164(number,country));
    }
    static String lookup(Context c,String number) {
        if (!numeric(number) || c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return number;
        Uri uri=Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI,Uri.encode(number));
        try (Cursor cursor=c.getContentResolver().query(uri,new String[]{PhoneLookup.DISPLAY_NAME},null,null,null)) {
            if (cursor!=null && cursor.moveToFirst() && cursor.getString(0)!=null) return cursor.getString(0);
        } catch (SecurityException ignored) { }
        return number;
    }
}
