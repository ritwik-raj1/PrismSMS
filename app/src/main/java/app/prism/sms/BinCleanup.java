package app.prism.sms;
import android.app.job.*;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;

public class BinCleanup extends JobService {
    private final Handler main=new Handler(Looper.getMainLooper());
    private CancellationSignal active;

    @Override public boolean onStartJob(JobParameters params) {
        if (active!=null) active.cancel();
        CancellationSignal signal=new CancellationSignal();
        active=signal;
        new Thread(() -> {
            boolean retry = false;
            try { Mailbox.purge(this,signal); }
            catch (RuntimeException e) { retry = true; }
            try { if (!signal.isCanceled()) OtpCleanup.run(this,signal); }
            catch (RuntimeException e) { retry = true; }
            boolean reschedule=retry;
            main.post(() -> {
                if (active!=signal || signal.isCanceled()) return;
                active=null;
                jobFinished(params,reschedule);
            });
        },"prism-bin-cleanup").start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        if (active!=null) active.cancel();
        active=null;
        return true;
    }
}
