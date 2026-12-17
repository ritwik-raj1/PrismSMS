package app.prism.sms;

import java.util.*;

/** Owned by the serial inbox reader. The previous generation remains intact during a scan. */
final class PredictionCache {
    private final int limit;
    private Map<String,Category> previous=Collections.emptyMap();
    private Map<String,Category> pending=new LinkedHashMap<>();
    private boolean changed;

    PredictionCache(int capacity) { limit=capacity; }
    void restore(Map<String,Category> saved) {
        previous=saved; pending.clear(); changed=false;
    }
    Category lookup(Row row,int position) {
        String key=row.predictionKey();
        Category value=pending.get(key);
        if (value==null) value=previous.get(key);
        if (value==null) {
            value=Category.detect(row.address,row.body);
            if (position<limit) changed=true;
        }
        if (position<limit && pending.size()<limit) pending.put(key,value);
        return value;
    }
    void publish() {
        // Keep known predictions for messages outside a partial or unread-only pass.
        for (Map.Entry<String,Category> old:previous.entrySet()) {
            if (pending.size()>=limit) break;
            pending.putIfAbsent(old.getKey(),old.getValue());
        }
        previous=pending;
        pending=new LinkedHashMap<>();
    }
    Map<String,Category> snapshot() { return previous; }
    boolean dirty() { return changed; }
    void saved() { changed=false; }
}
