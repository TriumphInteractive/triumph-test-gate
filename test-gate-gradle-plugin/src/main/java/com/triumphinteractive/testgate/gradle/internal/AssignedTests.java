package com.triumphinteractive.testgate.gradle.internal;

import java.util.Set;

/**
 * What one part of a split recording or of a gate run in parts has of one test task.
 *
 * @param full   the part has the whole task
 * @param given  top-level test classes that the part has
 * @param others the other ones of the list of the tests, which other parts have
 * @param exact  whether the part runs nothing else, because the plan only selected some classes
 */
record AssignedTests(boolean full, Set<String> given, Set<String> others, boolean exact) implements ChosenTests {

    @Override
    public boolean nothingToRun() {
        return !full && given.isEmpty();
    }

    /**
     * If everything runs, also every class that is not in the list, nor nested in one that is: as far as the gate knows
     * it has no test, and if a test engine finds one, the part gets a result that it was not given, and nobody misses
     * the test in silence.
     */
    @Override
    public boolean includes(String classFile) {
        if (full || !classFile.endsWith(".class")) {
            return true;
        }
        // The longest name first: a class with a dollar sign in its name can be in the list next to a shorter one.
        for (String name : PlannedTests.enclosing(classFile)) {
            if (given.contains(name)) {
                return true;
            }
            if (others.contains(name)) {
                return false;
            }
        }
        return !exact;
    }
}
