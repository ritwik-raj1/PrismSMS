package app.prism.sms;

import android.content.Context;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/** A queue restored from another installation has no local approval to send. */
final class ScheduleBinding {
    private static String current;

    static synchronized String current(Context c) {
        if (current!=null) return current;
        AtomicFile file=new AtomicFile(new File(c.getNoBackupFilesDir(),"scheduled-installation"));
        try (DataInputStream stream=new DataInputStream(file.openRead())) {
            current=UUID.fromString(stream.readUTF()).toString();
            return current;
        } catch (IOException | IllegalArgumentException missing) {
            // A missing or corrupt binding must leave every older item in review.
        }
        FileOutputStream out=null;
        try {
            String value=UUID.randomUUID().toString();
            out=file.startWrite();
            new DataOutputStream(out).writeUTF(value);
            file.finishWrite(out);
            current=value;
            return current;
        } catch (IOException failure) {
            if (out!=null) file.failWrite(out);
            return "";
        }
    }
}
