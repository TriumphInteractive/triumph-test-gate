package com.triumphinteractive.testgate.core.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SealTest {

    private static final Map<String, Object> DOCUMENT = Map.of("type", "BASELINE", "commitSha", "abc");
    private static final Seal PLAIN = Seal.fromEnvironment(Map.of());
    private static final Seal KEYED = Seal.fromEnvironment(Map.of(Seal.KEY_VARIABLE, "secret"));

    @Test
    void acceptsItsOwnSeal() {
        assertTrue(PLAIN.check(PLAIN.seal(DOCUMENT)).isEmpty());
        assertTrue(KEYED.check(KEYED.seal(DOCUMENT)).isEmpty());
        assertEquals(PLAIN.seal(DOCUMENT), Seal.fromEnvironment(Map.of(Seal.KEY_VARIABLE, "")).seal(DOCUMENT));
        assertNotEquals(PLAIN.seal(DOCUMENT).get("seal"), KEYED.seal(DOCUMENT).get("seal"));
    }

    @Test
    void detectsChangedAddedAndRemovedMembers() {
        for (Seal seal : new Seal[] {PLAIN, KEYED}) {
            Map<String, Object> changed = seal.seal(DOCUMENT);
            changed.put("commitSha", "def");
            assertTrue(seal.check(changed).orElseThrow().damaged());
            Map<String, Object> added = seal.seal(DOCUMENT);
            added.put("extra", "x");
            assertTrue(seal.check(added).orElseThrow().damaged());
            Map<String, Object> removed = seal.seal(DOCUMENT);
            removed.remove("type");
            assertTrue(seal.check(removed).orElseThrow().damaged());
            assertFalse(seal.check(DOCUMENT).orElseThrow().damaged());
        }
    }

    @Test
    void keyedAndPlainSealsAreNotInterchangeable() {
        assertFalse(PLAIN.check(KEYED.seal(DOCUMENT)).orElseThrow().damaged());
        assertFalse(KEYED.check(PLAIN.seal(DOCUMENT)).orElseThrow().damaged());
        Seal other = Seal.fromEnvironment(Map.of(Seal.KEY_VARIABLE, "other"));
        assertTrue(other.check(KEYED.seal(DOCUMENT)).orElseThrow().damaged());
    }

    @Test
    void relabelingAPlainSealAsKeyedDoesNotHelp() {
        Map<String, Object> forged = new TreeMap<>(PLAIN.seal(DOCUMENT));
        forged.put("sealAlgorithm", "hmac-sha256");
        assertTrue(KEYED.check(forged).isPresent());
        assertTrue(PLAIN.check(forged).isPresent());
    }
}
