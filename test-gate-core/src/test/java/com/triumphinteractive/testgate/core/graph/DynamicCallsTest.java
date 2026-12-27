package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DynamicCallsTest {

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void namesOfCallsThatCanGetToAnotherClass(boolean classicCallSites) throws Exception {
        TestProject project = new TestProject(directory);
        project.classicCallSites = classicCallSites;
        project.write("src/main/groovy/p/A.groovy", """
                package p
                class A extends ArrayList {
                    def other
                    java.text.DateFormat format
                    def run(x) {
                        helper(x)
                        this.helper(x)
                        [1].each { helper(it); delegated(it) }
                        inherited()
                        other.dynamic(x.nested(1), helper(2))
                        other?.safe()
                        other*.spread()
                        format.typed(x)
                        other.property
                        def pointer = other.&pointer
                        new Date(1)
                    }
                    private helper(x) { x }
                    private static fixed() { helped() }
                    private static helped() { 1 }
                }
                class B { def run() { onlyOther() } }
                """).write("src/main/java/p/J.java",
                "package p; class J { void run() { compiled(); } private void compiled() { \"\".trim(); } }")
                .write("src/main/resources/beans.xml", "<beans default-init-method=\"start, open\" default-destroy-method = 'stop'/>")
                .compile();
        Set<String> expected = new TreeSet<>(Set.of("p/A#helper", "start", "open", "stop", "delegated", "dynamic", "each", "inherited", "nested", "onlyOther", "pointer",
                "safe", "spread", "typed"));
        if (!classicCallSites) {
            // The code shows only that the receiver is some class. Too many names are safe.
            expected.add("helped");
        }
        DependencyGraph graph = project.graph();
        assertEquals(expected, graph.calledNames());
        assertTrue(graph.isCalledByName("p/B", "helper"), "the delegate of a closure in A can be a B");
        assertFalse(graph.isCalledByName("p/A", "helper"));
        assertFalse(graph.isCalledByName("p/A$Nested", "helper"));
        assertTrue(graph.isCalledByName("p/A", "typed"));
        assertFalse(graph.isCalledByName("p/B", "trim"));
    }
}
