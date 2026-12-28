package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AssignedTestsTest {

    @Test
    void theLongestNameOfTheListDecides() {
        AssignedTests tests = new AssignedTests(false, Set.of("a.B", "a.With$Dollar"), Set.of("a.B$Other", "a.With"),
                false);
        assertTrue(tests.includes("a/B.class"));
        assertTrue(tests.includes("a/B$Inner$Deep.class"));
        assertFalse(tests.includes("a/B$Other.class"));
        assertFalse(tests.includes("a/B$Other$Inner.class"));
        assertFalse(tests.includes("a/With.class"));
        assertFalse(tests.includes("a/With$Inner.class"));
        assertTrue(tests.includes("a/With$Dollar$Inner.class"));
        assertFalse(tests.nothingToRun());
    }

    /** If a test engine finds a test in one of them, the part has a result that it was not given. */
    @Test
    void whatIsInNoListRunsInEveryPart() {
        AssignedTests tests = new AssignedTests(false, Set.of("a.B"), Set.of("a.C"), false);
        assertTrue(tests.includes("a/Bc.class"));
        assertTrue(tests.includes("C.class"));
        assertTrue(tests.includes("a/Helper$Inner.class"));
        assertTrue(tests.includes("a/notes.txt"));
    }

    /** The plan says which classes a change can affect. Any other class would be a result that nobody asked for. */
    @Test
    void nothingElseRunsInAPartOfAScopedRun() {
        AssignedTests tests = new AssignedTests(false, Set.of("a.B"), Set.of("a.C"), true);
        assertTrue(tests.includes("a/B$Inner.class"));
        assertFalse(tests.includes("a/Bc.class"));
        assertFalse(tests.includes("a/Helper$Inner.class"));
        assertTrue(tests.includes("a/notes.txt"));
    }

    @Test
    void aTaskCanBeWholeOrLeftOut() {
        AssignedTests whole = new AssignedTests(true, Set.of(), Set.of(), false);
        assertTrue(whole.includes("a/B.class"));
        assertFalse(whole.nothingToRun());
        assertTrue(new AssignedTests(false, Set.of(), Set.of("a.B"), false).nothingToRun());
    }
}
