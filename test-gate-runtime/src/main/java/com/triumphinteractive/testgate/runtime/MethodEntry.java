package com.triumphinteractive.testgate.runtime;

import java.lang.ref.Reference;

/** Called at the entry of every instrumented method. Public only because the caller is the instrumented class. */
public final class MethodEntry {

    // Volatile: otherwise a compiled hot loop could keep writing to the array of a finished segment.
    static volatile Hits current = new Hits(0);

    private MethodEntry() {
    }

    public static void hit(int id) {
        Hits hits = current;
        boolean[] entered = hits.entered;
        if (!entered[id]) {
            entered[id] = true;
        }
        // HitStore drops an array only after its Hits is unreachable, which must not happen before the write above.
        Reference.reachabilityFence(hits);
    }
}
