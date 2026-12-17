package app.prism.sms;

import android.Manifest;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class SmsPermissions {
    static final class Grant {
        final String name, id, permissions;
        final boolean system;

        Grant(String name, String id, String permissions, boolean system) {
            this.name = name;
            this.id = id;
            this.permissions = permissions;
            this.system = system;
        }
    }

    // Android limits results to packages visible in the current profile.
    static List<Grant> grants(Context context) {
        PackageManager manager = context.getPackageManager();
        List<Grant> grants = new ArrayList<>();
        String[] permissions = {Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS};
        String[] names = {"Read", "Receive", "Send"};
        int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        for (PackageInfo app : manager.getPackagesHoldingPermissions(permissions, 0)) {
            if (app.packageName.equals(context.getPackageName()) || app.applicationInfo == null) continue;
            List<String> granted = new ArrayList<>();
            for (int i = 0; i < permissions.length; i++) {
                if (manager.checkPermission(permissions[i], app.packageName) == PackageManager.PERMISSION_GRANTED) {
                    granted.add(names[i]);
                }
            }
            if (granted.isEmpty()) continue;
            String name = manager.getApplicationLabel(app.applicationInfo).toString();
            boolean system = (app.applicationInfo.flags & systemFlags) != 0;
            grants.add(new Grant(name, app.packageName, String.join(" · ", granted), system));
        }
        grants.sort(Comparator.comparing((Grant app) -> app.name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(app -> app.id));
        return grants;
    }
}
