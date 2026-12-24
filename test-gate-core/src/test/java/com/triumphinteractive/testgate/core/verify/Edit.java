package com.triumphinteractive.testgate.core.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One edit of a source file and the reason that is expected for it, {@code null} if it is append-only. */
record Edit(String name, String base, String head, String reason) {

    static Edit allowed(String name, String base, String head) {
        return new Edit(name, base, head, null);
    }

    static Edit rejected(String name, String base, String head, String reason) {
        return new Edit(name, base, head, reason);
    }

    /** Replaces the only occurrence of {@code from}. */
    static String with(String source, String from, String to) {
        int index = source.indexOf(from);
        assertTrue(index >= 0 && source.indexOf(from, index + 1) < 0, () -> "must occur exactly once: " + from);
        return source.replace(from, to);
    }

    void check(TestSourceVerifier verifier) {
        var unchanged = verifier.verify("Sample", base, base);
        assertTrue(unchanged.appendOnly(), () -> "base must be valid: " + unchanged.reason());
        var verdict = verifier.verify("Sample", base, head);
        if (reason == null) {
            assertTrue(verdict.appendOnly(), verdict::reason);
            assertEquals("", verdict.reason());
        } else {
            assertFalse(verdict.appendOnly(), "must be rejected");
            assertTrue(verdict.reason().contains(reason), () -> "unexpected reason: " + verdict.reason());
        }
    }

    @Override
    public String toString() {
        return name;
    }
}
