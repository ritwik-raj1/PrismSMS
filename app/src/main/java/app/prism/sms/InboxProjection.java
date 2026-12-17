package app.prism.sms;

import android.content.Context;
import java.util.*;

/** Input is newest first. Every unread SMS counts, including those behind the preview. */
final class InboxProjection {
    private final Map<Long,Row> grouped;
    private final List<Row> rows;
    private final Set<Long> pins;

    InboxProjection(List<Row> result,boolean conversations,Set<Long> pinned) {
        rows=result;
        grouped=conversations ? new HashMap<>() : null;
        pins=pinned;
    }
    void add(Row row) {
        if (grouped==null) { rows.add(row); return; }
        Row head=grouped.get(row.thread);
        if (head==null) {
            head=new Row(row);
            grouped.put(row.thread,head);
            rows.add(head);
        } else if (row.unread) { head.unread=true; head.unreadCount++; }
    }

    void loadPreviewBodies(Context c) {
        Map<String,Row> heads=new HashMap<>();
        for (Row head:rows) heads.put(head.key(),head);
        Map<String,Row> live=new HashMap<>();
        Mailbox.readExact(c,heads.keySet(),row -> {
            Row header=heads.get(row.key());
            if (header.thread==row.thread) {
                row.unread=header.unread;
                row.unreadCount=header.unreadCount;
                live.put(row.key(),row);
            }
        });
        rows.replaceAll(header -> live.get(header.key()));
        rows.removeAll(Collections.singleton(null));
    }

    void finish() {
        if (grouped==null || pins.isEmpty()) return;
        // Stable sort keeps the provider's date and ID order within both sections.
        rows.sort(Comparator.comparing(row -> !pins.contains(row.thread)));
    }
}
