package app.prism.sms;

import android.content.Context;
import java.util.*;

/** A single SMS or the exact messages moved together from one conversation. */
final class BinItem {
    final String token;
    final boolean conversation;
    final long moved;
    final List<Row> rows = new ArrayList<>();

    private BinItem(String token,Object marker) {
        this.token = token;
        conversation = marker instanceof String;
        moved = Mailbox.movedAt(marker);
    }
    Row latest() { return rows.get(rows.size()-1); }

    static List<Row> loadArchived(Context context) {
        Set<String> keys=new HashSet<>(Mailbox.messageArchive(context).getAll().keySet());
        keys.removeAll(Mailbox.bin(context).getAll().keySet());
        List<Row> rows=new ArrayList<>();
        Mailbox.readExact(context,keys,rows::add);
        rows.sort(Comparator.comparingLong((Row row) -> row.date)
            .thenComparingLong(row -> row.messageId).reversed());
        return rows;
    }

    static List<BinItem> load(Context context,String target) {
        Mailbox.purge(context);
        Map<String,?> hidden = Mailbox.bin(context).getAll();
        Set<String> keys = new HashSet<>();
        for (Map.Entry<String,?> entry : hidden.entrySet()) {
            String key = entry.getKey();
            if (target == null || target.equals(Mailbox.token(key,entry.getValue())))
                keys.add(key);
        }
        Map<String,BinItem> items = new HashMap<>();
        Mailbox.readExact(context,keys,row -> {
            Object marker=hidden.get(row.key());
            String token=Mailbox.token(row.key(),marker);
            items.computeIfAbsent(token,k -> new BinItem(k,marker)).rows.add(row);
        });
        List<BinItem> sorted = new ArrayList<>(items.values());
        Comparator<Row> chronological = Comparator.comparingLong((Row r) -> r.date)
            .thenComparingLong(r -> r.messageId);
        for (BinItem item : sorted) item.rows.sort(chronological);
        sorted.sort(Comparator.comparingLong((BinItem item) -> item.moved)
            .thenComparing(BinItem::latest,chronological).reversed());
        return sorted;
    }
}
