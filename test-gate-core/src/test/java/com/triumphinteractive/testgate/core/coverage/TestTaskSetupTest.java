package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class TestTaskSetupTest {

    private static final Set<String> CLASSES = Set.of("a/OrderTest", "a/b/PriceTest", "a/PriceTestHelper");

    @Test
    void filterLeavesOutAClassOnlyIfItsNameSaysSo() {
        assertFalse(leavesOut("a.OrderTest", null, null));
        assertFalse(leavesOut("a.OrderTest", "[]", "[]"));
        assertTrue(leavesOut("a.OrderTest", "[]", "[\"*OrderTest\"]"));
        assertTrue(leavesOut("a.OrderTest", "[]", "[\"*x\",\"*a*OrderTest\"]"));
        assertFalse(leavesOut("a.OrderTest", "[]", "[\"*PriceTest\"]"));
        assertFalse(leavesOut("a.PriceTestHelper", "[]", "[\"*PriceTest\"]"));
        assertTrue(leavesOut("a.OrderTest", "[\"*PriceTest\"]", "[]"));
        assertFalse(leavesOut("a.OrderTest", "[\"*PriceTest\",\"*OrderTest\"]", "[]"));
    }

    /** These patterns can mean a method, a package, or a name that Gradle compares in another way. */
    @Test
    void otherPatternsSayNothing() {
        for (String pattern : List.of("*", "OrderTest", "a.OrderTest", "*.works", "*PriceTest.works", "*PriceTest*",
                "*works", "a*PriceTest")) {
            assertFalse(leavesOut("a.OrderTest", "[\"*PriceTest\",\"" + pattern + "\"]", "[\"" + pattern + "\"]"),
                    pattern);
        }
        assertFalse(leavesOut("a.OrderTest", "no list", "no list"));
    }

    private static boolean leavesOut(String test, String includes, String excludes) {
        TreeMap<String, String> discovery = new TreeMap<>();
        if (includes != null) {
            discovery.putAll(Map.of("filter.includePatterns", includes, "filter.excludePatterns", excludes));
        }
        return new TestTaskSetup(discovery, new TreeSet<>(), List.of()).filterLeavesOut(test, CLASSES);
    }
}
