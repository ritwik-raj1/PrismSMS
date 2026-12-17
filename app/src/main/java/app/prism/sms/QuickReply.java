package app.prism.sms;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.telephony.TelephonyManager;
import android.widget.Toast;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class QuickReply extends Service {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i,int flags,int id) {
        // Serial completion matters: stopSelf(id) must not stop an earlier reply in flight.
        worker.execute(() -> {
            try {
                Uri target=i==null ? null : i.getData();
                if (target==null || !TelephonyManager.ACTION_RESPOND_VIA_MESSAGE.equals(i.getAction())) return;
                String scheme=target.getScheme();
                if (!"sms".equals(scheme) && !"smsto".equals(scheme)
                        && !"mms".equals(scheme) && !"mmsto".equals(scheme)) return;
                String body=i.getStringExtra(Intent.EXTRA_TEXT);
                if (body!=null && !body.trim().isEmpty()) Messages.send(this,target.getSchemeSpecificPart(),body);
            } catch (RuntimeException e) {
                getMainExecutor().execute(() -> Toast.makeText(this,
                    "Quick reply failed. Check the default SMS SIM.",Toast.LENGTH_LONG).show());
            } finally { stopSelf(id); }
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}

