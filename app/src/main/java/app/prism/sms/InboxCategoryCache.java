package app.prism.sms;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.LinkedHashMap;
import java.util.Map;

/** Disposable unread totals and automatic classifications. Contains no message text or sender names. */
final class InboxCategoryCache {
    // Bump when Category's classification rules or category order change.
    private static final int FORMAT = 0x50534331;
    static final int LIMIT = 12_000;

    static final class Snapshot {
        final int[] totals;
        final Map<String, Category> predictions;

        Snapshot(int[] totals, Map<String, Category> predictions) {
            this.totals = totals;
            this.predictions = predictions;
        }
    }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getCacheDir(), "inbox-categories"));
    }

    static synchronized Snapshot read(Context context, boolean includePredictions) {
        Category[] categories = Category.values();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(file(context).openRead()))) {
            if (in.readInt() != FORMAT) return null;
            int[] totals = new int[categories.length + 1];
            for (int i = 0; i < totals.length; i++) {
                totals[i] = in.readInt();
                if (totals[i] < 0 || totals[i] > totals[0]) return null;
            }
            Map<String, Category> predictions = new LinkedHashMap<>();
            if (includePredictions) {
                int size = in.readInt();
                if (size < 0 || size > LIMIT) return null;
                for (int i = 0; i < size; i++) {
                    String key = in.readUTF();
                    int category = in.readUnsignedByte();
                    if (key.length() > 90 || category >= categories.length) return null;
                    predictions.put(key, categories[category]);
                }
            }
            return new Snapshot(totals, predictions);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    static synchronized boolean write(Context context, int[] totals, Map<String, Category> predictions) {
        AtomicFile target = file(context);
        FileOutputStream stream = null;
        try {
            stream = target.startWrite();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            out.writeInt(FORMAT);
            for (int total : totals) out.writeInt(total);
            out.writeInt(predictions.size());
            for (Map.Entry<String, Category> prediction : predictions.entrySet()) {
                out.writeUTF(prediction.getKey());
                out.writeByte(prediction.getValue().ordinal());
            }
            out.flush();
            target.finishWrite(stream);
            return true;
        } catch (IOException | RuntimeException unavailable) {
            if (stream != null) target.failWrite(stream);
            return false;
        }
    }

    static synchronized void clear(Context context) { file(context).delete(); }

    private InboxCategoryCache() {}
}
