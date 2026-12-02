package org.magnetscope.app;

import java.util.HashMap;
import java.util.Map;

/** Circuit breaker for sources that repeatedly fail in all-on aggregate searches. */
public final class SourceHealth {
    public static final int FAIL_THRESHOLD = 3;
    public static final long COOLDOWN_MS = 10L * 60L * 1000L;
    private static final Map<String,Integer> FAILURES = new HashMap<String,Integer>();
    private static final Map<String,Long> COOL_UNTIL = new HashMap<String,Long>();

    private SourceHealth() {}

    public static synchronized void restore(String id, int failures, long coolUntil) {
        if (id == null) return;
        FAILURES.put(id, Math.max(0, failures));
        long maxValid = System.currentTimeMillis() + COOLDOWN_MS;
        COOL_UNTIL.put(id, Math.max(0L, Math.min(coolUntil, maxValid)));
    }

    public static synchronized boolean cooling(String id, long now) {
        if (id == null) return false;
        Long until = COOL_UNTIL.get(id);
        return until != null && until > now;
    }

    public static synchronized void record(String id, boolean useful, long now) {
        if (id == null) return;
        if (useful) {
            FAILURES.put(id, 0);
            COOL_UNTIL.put(id, 0L);
            return;
        }
        Long prevUntil = COOL_UNTIL.get(id);
        int base = (prevUntil != null && prevUntil > 0L && prevUntil <= now)
            ? 0
            : (FAILURES.get(id) == null ? 0 : FAILURES.get(id));
        int next = base >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (base + 1);
        FAILURES.put(id, next);
        if (next >= FAIL_THRESHOLD) COOL_UNTIL.put(id, now + COOLDOWN_MS);
        else COOL_UNTIL.put(id, 0L);
    }

    public static synchronized int failures(String id) {
        Integer value = FAILURES.get(id);
        return value == null ? 0 : value;
    }

    /** Active failure count for timeout budgeting: returns 0 once a cooldown window has elapsed so recovery probes get a fair timeout. */
    public static synchronized int activeFailures(String id, long now) {
        if (id == null) return 0;
        Long prevUntil = COOL_UNTIL.get(id);
        if (prevUntil != null && prevUntil > 0L && prevUntil <= now) return 0;
        Integer value = FAILURES.get(id);
        return value == null ? 0 : value;
    }

    public static synchronized long cooldownUntil(String id) {
        Long value = COOL_UNTIL.get(id);
        return value == null ? 0L : value;
    }

    /** Release cooldown and reset strike counter for one source (e.g. after network/VPN recovery). */
    public static synchronized void clearCooldown(String id) {
        if (id == null) return;
        FAILURES.put(id, 0);
        COOL_UNTIL.put(id, 0L);
    }

    public static synchronized void clear() {
        FAILURES.clear();
        COOL_UNTIL.clear();
    }
}
