package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Verifies completion-order live delivery and input-order sink contracts. */
public final class ParallelFetchTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        List<Integer> live = Collections.synchronizedList(new ArrayList<>());
        List<Integer> ordered = Collections.synchronizedList(new ArrayList<>());
        List<ParallelFetch.Attempt<Integer>> attempts = ParallelFetch.map(3, 3, index -> {
            if (index == 0) {
                try { Thread.sleep(450); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("cancelled"); }
            } else if (index == 1) {
                try { Thread.sleep(150); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("cancelled"); }
            }
            return index;
        }, ordered::add, live::add);
        check(live.equals(Arrays.asList(2, 1, 0)), "finished items are published immediately (" + live + ")");
        check(ordered.equals(Arrays.asList(0, 1, 2)), "the source contract keeps input order (" + ordered + ")");
        check(attempts.size() == 3 && attempts.get(0).value == 0 && attempts.get(1).value == 1 && attempts.get(2).value == 2,
            "returned attempts stay in input order");
        List<Integer> liveWithFailure = Collections.synchronizedList(new ArrayList<>());
        List<Integer> orderedWithFailure = Collections.synchronizedList(new ArrayList<>());
        List<ParallelFetch.Attempt<Integer>> mixed = ParallelFetch.map(3, 3, index -> {
            if (index == 1) throw new IOException("one item failed");
            return index;
        }, orderedWithFailure::add, liveWithFailure::add);
        check(liveWithFailure.size() == 2 && new java.util.HashSet<Integer>(liveWithFailure).equals(new java.util.HashSet<Integer>(Arrays.asList(0, 2))),
            "a failing item does not block later successful items (" + liveWithFailure + ")");
        check(orderedWithFailure.equals(Arrays.asList(0, 2)), "failures are absent from both ordered and live delivery");
        check(mixed.get(1).failure != null && mixed.get(0).value == 0 && mixed.get(2).value == 2,
            "failure is recorded at its original index");
    }
}
