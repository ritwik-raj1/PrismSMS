package app.prism.sms;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class SmsLines {
    static final int AUTO = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private static final String DEFAULT = "default";

    static final class Line {
        final int id;
        final String slot, name, number;

        Line(SubscriptionInfo info, String number) {
            id = info.getSubscriptionId();
            slot = info.getSimSlotIndex() < 0 ? "SIM" : "SIM " + (info.getSimSlotIndex() + 1);
            CharSequence display = info.getDisplayName();
            if (display == null || display.toString().trim().isEmpty()) display = info.getCarrierName();
            name = display == null ? "" : display.toString().trim();
            this.number = number == null ? "" : number.trim();
        }

        String title() {
            return name.isEmpty() || name.equalsIgnoreCase(slot) ? slot : slot + " · " + name;
        }

        String compactTitle() {
            return name.isEmpty() || name.equalsIgnoreCase(slot) ? slot :
                slot.startsWith("SIM ") ? slot.substring(4) + " · " + name : name;
        }
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    static int systemDefault() {
        int id = SubscriptionManager.getDefaultSmsSubscriptionId();
        return id >= 0 && id != SubscriptionManager.DEFAULT_SUBSCRIPTION_ID ? id : AUTO;
    }

    static List<Line> active(Context c, boolean includeNumbers) {
        if (!permitted(c)) return Collections.emptyList();
        SubscriptionManager manager = c.getSystemService(SubscriptionManager.class);
        if (manager == null) return Collections.emptyList();
        try {
            List<SubscriptionInfo> subscriptions = manager.getActiveSubscriptionInfoList();
            if (subscriptions == null) return Collections.emptyList();
            List<Line> lines = new ArrayList<>();
            for (SubscriptionInfo info : subscriptions) {
                if (info == null || info.getSubscriptionId() < 0) continue;
                String number = "";
                if (includeNumbers && c.checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS)
                        == PackageManager.PERMISSION_GRANTED) {
                    try {
                        number = Build.VERSION.SDK_INT >= 33 ? manager.getPhoneNumber(info.getSubscriptionId())
                            : info.getNumber();
                    } catch (RuntimeException unavailable) { /* Some carriers omit the number. */ }
                }
                lines.add(new Line(info,number));
            }
            return lines;
        } catch (SecurityException | IllegalStateException | UnsupportedOperationException unavailable) {
            return Collections.emptyList();
        }
    }

    static Line find(List<Line> lines, int id) {
        for (Line line : lines) if (line.id == id) return line;
        return null;
    }

    // A saved choice follows the subscription, never a slot that could hold a replacement SIM.
    static int appDefault(Context c) {
        return c.getSharedPreferences("chat_sims",0).getInt(DEFAULT,AUTO);
    }

    static void setAppDefault(Context c,int choice) {
        save(c,DEFAULT,choice);
    }

    static int preferred(Context c, long thread) {
        return thread < 0 ? AUTO : c.getSharedPreferences("chat_sims",0).getInt(Long.toString(thread),AUTO);
    }

    static void remember(Context c, long thread, int choice) {
        if (thread >= 0) save(c,Long.toString(thread),choice);
    }

    private static void save(Context c,String key,int choice) {
        SharedPreferences.Editor edit = c.getSharedPreferences("chat_sims",0).edit();
        if (choice == AUTO) edit.remove(key);
        else edit.putInt(key,choice);
        edit.apply();
    }

    static int resolve(Context c,List<Line> lines,int choice) {
        if (choice == AUTO) choice = appDefault(c);
        // With no permission to enumerate subscriptions, only the current Android
        // default can be verified. Never silently switch a captured subscription.
        if (!permitted(c)) {
            int active=systemDefault();
            return choice==AUTO || choice==active ? active : AUTO;
        }
        if (choice != AUTO) return find(lines,choice) != null ? choice : AUTO;
        Line system = find(lines,systemDefault());
        return system != null ? system.id : lines.size() == 1 ? lines.get(0).id : AUTO;
    }
}
