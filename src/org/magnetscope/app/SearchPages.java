package org.magnetscope.app;

import java.util.LinkedHashMap;
import java.util.Map;

/** Per-source cursors for a single aggregate query. */
final class SearchPages {
    enum Outcome { NEXT_PAGE, END, WAITING, FAILED }

    private final Map<String, Integer> next = new LinkedHashMap<>();
    private final Map<String, Integer> retry = new LinkedHashMap<>();
    private final Map<String, Outcome> outcomes = new LinkedHashMap<>();

    void reset() {
        next.clear();
        retry.clear();
        outcomes.clear();
    }

    Integer requestPage(String source, boolean retrying) {
        return (retrying ? retry : next).get(source);
    }

    void record(String source, int requestedPage, Outcome outcome) {
        outcomes.put(source, outcome);
        next.remove(source);
        retry.remove(source);
        switch (outcome) {
            case NEXT_PAGE:
                next.put(source, requestedPage + 1);
                break;
            case WAITING:
            case FAILED:
                retry.put(source, requestedPage);
                break;
            case END:
                break;
        }
    }

    void start(String source) { outcomes.remove(source); }

    /** True while at least one source has an unconsumed next-page cursor. */
    boolean hasNext() { return !next.isEmpty(); }

    int count(Outcome outcome) {
        int count=0;
        for(Outcome value:outcomes.values())if(value==outcome)count++;
        return count;
    }

    static final class Snapshot {
        final Map<String, Integer> next;
        final Map<String, Integer> retry;
        final Map<String, Outcome> outcomes;
        Snapshot(Map<String, Integer> next, Map<String, Integer> retry, Map<String, Outcome> outcomes) {
            this.next = new LinkedHashMap<>(next);
            this.retry = new LinkedHashMap<>(retry);
            this.outcomes = new LinkedHashMap<>(outcomes);
        }
    }

    Snapshot snapshot() { return new Snapshot(next, retry, outcomes); }

    void restore(Snapshot snap) {
        reset();
        if (snap == null) return;
        next.putAll(snap.next);
        retry.putAll(snap.retry);
        outcomes.putAll(snap.outcomes);
    }
}
