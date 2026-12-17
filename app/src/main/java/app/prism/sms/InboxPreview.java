package app.prism.sms;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** Only identities and counts go to disk. Display text always comes from the live SMS provider. */
final class InboxPreview {
    private static final int MAGIC = 0x50534d32;
    private static final int MAX_PREVIEWS = 48;
    private static final int MAX_TEXT = 320;

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getCacheDir(), "inbox-preview"));
    }

    private static synchronized Map<String,long[]> identities(Context context) {
        Map<String,long[]> keys=new LinkedHashMap<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(file(context).openRead()))) {
            if (in.readInt() != MAGIC) {
                // The previous format retained raw text, including possible OTPs.
                throw new IOException("Obsolete preview format");
            }
            int size = in.readInt();
            if (size < 0 || size > MAX_PREVIEWS) return Collections.emptyMap();
            for (int i = 0; i < size; i++) {
                long thread = in.readLong();
                long id = in.readLong();
                long date = in.readLong();
                int unread = Math.max(0, in.readInt());
                keys.put(id+":"+date,new long[]{thread,unread});
            }
            return keys;
        } catch (IOException | RuntimeException unavailable) {
            clear(context);
            return Collections.emptyMap();
        }
    }

    static List<Row> read(Context context) {
        Map<String,long[]> keys=identities(context);
        if (keys.isEmpty()) return Collections.emptyList();
        Map<String,Row> live=new LinkedHashMap<>();
        List<Row> previews=new ArrayList<>(keys.size());
        try {
            Mailbox.readExact(context,keys.keySet(),row -> {
                String key=row.key();
                long[] saved=keys.get(key);
                if (row.thread==saved[0]) live.put(key,new Row(row.thread,row.messageId,row.date,
                    row.address,snippet(row.body),row.type,row.simId,(int)saved[1]));
            });
            for (String key:keys.keySet()) if (live.containsKey(key)) previews.add(live.get(key));
            return previews;
        } catch (RuntimeException unavailable) {
            return Collections.emptyList();
        }
    }

    static synchronized boolean write(Context context, List<Row> rows) {
        AtomicFile file = file(context);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            int count = Math.min(rows.size(), MAX_PREVIEWS);
            out.writeInt(MAGIC);
            out.writeInt(count);
            for (int i = 0; i < count; i++) {
                Row row = rows.get(i);
                out.writeLong(row.thread);
                out.writeLong(row.messageId);
                out.writeLong(row.date);
                out.writeInt(row.unreadCount);
            }
            out.flush();
            file.finishWrite(stream);
            return true;
        } catch (IOException | RuntimeException unavailable) {
            if (stream != null) file.failWrite(stream);
            return false;
        }
    }

    private static String snippet(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_TEXT) return text;
        int end = Character.isHighSurrogate(text.charAt(MAX_TEXT - 1)) ? MAX_TEXT - 1 : MAX_TEXT;
        return text.substring(0, end);
    }

    static synchronized void clear(Context context) { file(context).delete(); }

    private InboxPreview() {}
}
