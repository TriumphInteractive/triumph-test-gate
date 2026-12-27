package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
                "package p; class J { void run() { compiled(); } private void compiled() { \"\".trim(); } }").compile();
        Set<String> expected = new TreeSet<>(Set.of("delegated", "dynamic", "each", "inherited", "nested", "onlyOther", "pointer",
                "safe", "spread", "typed"));
        if (!classicCallSites) {
            // The code shows only that the receiver is some class. Too many names are safe.
            expected.add("helped");
        }
        assertEquals(expected, project.graph().calledNames());
    }
}
