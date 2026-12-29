package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import com.triumphinteractive.testgate.core.graph.ClassInfo;

class TestTaskSetupTest {

    private static final Map<String, ClassInfo> CLASSES = classes(type("a/OrderTest", List.of(), List.of("works()V")),
            type("a/b/PriceTest", List.of(), List.of()), type("a/PriceTestHelper", List.of(), List.of()));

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

    /** Gradle takes the pattern of a class for the name of a method as well. */
    @Test
    void anIncludedClassNameCanBeTheEndOfAMethod() {
        ClassInfo price = type("a/PriceTest", List.of(), List.of());
        String includes = "[\"*PriceTest\"]";
        for (ClassInfo order : List.of(type("a/OrderTest", List.of(), List.of("discountPriceTest()V")),
                type("a/OrderTest", List.of("the PriceTest"), List.of()))) {
            assertFalse(leavesOut("a.OrderTest", includes, "[]", classes(price, order)));
        }
        // A nested class inherits the method, and the pattern names the nested class too.
        assertFalse(leavesOut("a.OrderTest", "[\"*Cases.*PriceTest\"]", "[]", classes(price,
                type("a/OrderTest", List.of(), List.of()), type("a/OrderTest$Cases", List.of(), List.of()),
                type("a/OrderTestBase", List.of(), List.of("discountPriceTest()V")))));
        // Nothing is known about the class.
        assertFalse(leavesOut("a.OrderTest", includes, "[]", classes(price)));
        assertFalse(leavesOut("a.OrderTest", includes, "[]", classes(price, type("a/OrderTest", List.of(), List.of()),
                type("a/OrderTest$PriceTest", List.of(), List.of()))));
        assertTrue(leavesOut("a.OrderTest", includes, "[]", classes(price, type("a/OrderTest", List.of(), List.of()))));
    }

    @Test
    void anExcludedClassNameSaysNothingAboutItsNestedTests() {
        ClassInfo nested = new ClassInfo("a/OrderTest$Inner", null, "", new TreeMap<>(), new TreeSet<>(),
                new TreeSet<>(Set.of("org/junit/jupiter/api/Nested")), false, true, false, new TreeSet<>(), null,
                new TreeSet<>());
        assertFalse(leavesOut("a.OrderTest", "[]", "[\"*OrderTest\"]",
                classes(type("a/OrderTest", List.of(), List.of()), nested)));
    }

    private static Map<String, ClassInfo> classes(ClassInfo... types) {
        return Stream.of(types).collect(Collectors.toMap(ClassInfo::name, type -> type));
    }

    private static ClassInfo type(String name, List<String> features, List<String> methods) {
        TreeMap<String, String> digests = new TreeMap<>();
        methods.forEach(method -> digests.put(method, ""));
        return new ClassInfo(name, null, "", digests, new TreeSet<>(), new TreeSet<>(), false, true, false,
                new TreeSet<>(features), null, new TreeSet<>());
    }

    private static boolean leavesOut(String test, String includes, String excludes) {
        return leavesOut(test, includes, excludes, CLASSES);
    }

    private static boolean leavesOut(String test, String includes, String excludes, Map<String, ClassInfo> classes) {
        TreeMap<String, String> discovery = new TreeMap<>();
        if (includes != null) {
            discovery.putAll(Map.of("filter.includePatterns", includes, "filter.excludePatterns", excludes));
        }
        return new TestTaskSetup(discovery, new TreeSet<>(), List.of()).filterLeavesOut(test, classes.keySet(),
                () -> classes.values().stream().filter(info -> info.name().startsWith("a/OrderTest")).toList());
    }
}
