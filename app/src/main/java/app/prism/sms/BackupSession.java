package app.prism.sms;

import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import java.io.IOException;

/** Survives screen rotation without holding the old Activity or any message bodies. */
final class BackupSession {
    enum Action { SAVE, CHECK, IMPORT }
    Runnable changed;
    boolean busy, error, creating, locked;
    private boolean relockWhenReady, disposed;
    private BackupCipher access;
    String title, detail;
    SmsBackup.Preview preview;
    private Uri selected;
    private CancellationSignal current;
    private final Handler ui=new Handler(Looper.getMainLooper());

    void clear() {
        if (access!=null) { access.close(); access=null; }
        title=detail=null;
        preview=null;
        selected=null;
        error=creating=locked=false;
    }

    void background() {
        // Keep this flag across a quick return while password derivation is still running.
        relockWhenReady=busy;
        // A protected review must be unlocked again after leaving Prism.
        if (preview!=null && access!=null) {
            access.close(); access=null;
            preview=null; title=detail=null; locked=true;
        }
    }
    void dispose() {
        disposed=true; changed=null; cancel(); clear();
    }
    void cancel() {
        CancellationSignal job=current;
        if (job!=null && busy && !job.isCanceled()) job.cancel();
    }
    void prepareSave(char[] password) {
        clear(); access=new BackupCipher(password);
    }
    boolean hasProtection() { return access!=null; }
    void unlock(Context c,char[] password) {
        if (locked && selected!=null && !busy) {
            access=new BackupCipher(password);
            start(c,Action.CHECK,selected);
        } else java.util.Arrays.fill(password,'\0');
    }

    void start(Context context,Action action,Uri uri) {
        if (busy) return;
        Context app=context.getApplicationContext();
        SmsBackup.Preview approved=preview;
        Uri file=action==Action.IMPORT ? selected : uri;
        if (file==null || (action==Action.IMPORT && approved==null)) return;
        BackupCipher protection=access;
        access=null;
        clear();
        busy=true;
        CancellationSignal signal=new CancellationSignal();
        current=signal;
        title=action==Action.SAVE ? "Saving SMS…" : action==Action.CHECK ? "Checking backup…" : "Restoring SMS…";
        detail="Keep Prism open until this finishes.";
        if (changed!=null) changed.run();
        new Thread(() -> {
            boolean reviewing=false;
            boolean removePartial=false;
            try {
                if (action==Action.SAVE) {
                    removePartial=SmsBackup.emptyDocument(app,file,signal);
                    int count=SmsBackup.exportUsing(app,file,protection,signal);
                    finish("Backup verified",count==0 ? "There were no eligible messages to save."
                        : count+(protection==null ? " SMS saved." : " SMS saved in a password-protected file.")
                            +" Keep a copy off this phone before resetting it.",false,null,null,null);
                } else if (action==Action.CHECK) {
                    if (protection==null && SmsBackup.isEncrypted(app,file,signal)) {
                        finish(null,null,false,file,null,null);
                        return;
                    }
                    SmsBackup.Preview result=SmsBackup.inspectUsing(app,file,protection,signal);
                    if (result.count==0) finish("Empty backup","This file contains no SMS to restore.",false,null,null,null);
                    else {
                        reviewing=true;
                        finish("Review backup",null,false,file,result,protection);
                    }
                } else {
                    SmsBackup.Result result=SmsBackup.restoreUsing(app,file,approved,protection,signal);
                    finish("Restore complete",result.added+" SMS restored · "+result.skipped+" already on this phone.",false,null,null,null);
                }
            } catch (IOException | RuntimeException failure) {
                boolean stopped=signal.isCanceled();
                String reason=failure instanceof SmsBackup.Limit ? failure.getMessage()
                    : failure instanceof SecurityException ? "Check the default SMS app and file permissions." : null;
                if (action==Action.SAVE) {
                    boolean removed=false;
                    if (removePartial) try { removed=DocumentsContract.deleteDocument(app.getContentResolver(),file); }
                    catch (IOException | RuntimeException unavailable) { /* Warn about retained data below. */ }
                    String detail=stopped ? "Your messages are still on this phone."
                        : reason!=null ? reason : "Choose a writable location with enough space and try again.";
                    if (!removed) detail+=" A partial file may remain at the selected location. Remove it before sharing.";
                    finish(stopped ? "Backup canceled" : "Couldn’t verify backup",detail,!stopped || !removed,null,null,null);
                } else if (stopped) finish("Restore canceled",action==Action.IMPORT
                        ? "Messages already restored will stay on this phone. You can resume by selecting the file again."
                        : "No messages were restored.",false,null,null,null);
                else if (reason!=null) finish("Restore interrupted",reason,true,null,null,null);
                else if (action==Action.CHECK && protection!=null)
                    finish(null,"Incorrect password or damaged file. Try again or choose another backup.",true,file,null,null);
                else if (action==Action.CHECK) finish("Couldn’t read backup",
                    "Choose an intact Prism SMS backup (.json or .prism).",true,null,null,null);
                else finish("Restore interrupted",
                    "Check the file, storage and default SMS app. You can retry safely. Messages already restored will be skipped.",true,null,null,null);
            } finally {
                if (!reviewing && protection!=null) protection.close();
            }
        },"prism-sms-backup").start();
    }

    private void finish(String heading,String text,boolean problem,Uri file,SmsBackup.Preview checked,BackupCipher reviewKey) {
        ui.post(() -> {
            if (disposed) {
                if (reviewKey!=null) reviewKey.close();
                return;
            }
            boolean canceledReview=file!=null && current!=null && current.isCanceled();
            current=null; busy=false;
            if (canceledReview) {
                if (reviewKey!=null) reviewKey.close();
                clear();
                title="Restore canceled";
                detail="No messages were restored.";
            } else {
                title=heading; detail=text; error=problem; selected=file; preview=checked;
                locked=file!=null && checked==null;
                access=reviewKey;
            }
            if (relockWhenReady) background();
            if (changed!=null) changed.run();
        });
    }
}
