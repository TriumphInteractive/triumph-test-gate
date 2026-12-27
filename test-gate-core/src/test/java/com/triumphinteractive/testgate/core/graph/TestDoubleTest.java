package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TestDoubleTest {

    @TempDir
    Path directory;

    @Test
    void dispatchNeedsAnImplementationInEitherGraph() throws IOException {
        TestProject sources = project().compile();
        DependencyGraph before = sources.graph();
        ImpactGraph alone = new ImpactGraph(List.of(before), null);
        assertFalse(alone.dependenciesOf("test:p.OtherTest").contains("dispatch:p/Service"));
        sources.write("src/main/java/p/Extra.java", "package p; class Extra extends Service { }")
                .write("src/main/java/p/Caller.java", "package p; class Caller { }").compile();
        DependencyGraph after = sources.graph();
        for (var graphs : List.of(List.of(before, after), List.of(after, before))) {
            ImpactGraph impact = new ImpactGraph(graphs, null);
            assertTrue(impact.withOwners(Set.of("class:p/Extra")).contains("test:p.OtherTest"));
        }
    }

    @Test
    void sharedAndTopLevelDoublesReachEveryUserWithoutCoverage() throws IOException {
        DependencyGraph graph = project()
                .write("src/test/java/p/Shared.java", """
                        package p;
                        class Shared extends Service { int value() { return Helper.read(); } }
                        """)
                .write("src/test/java/p/FirstTest.java", """
                        package p;
                        class FirstTest { @org.junit.jupiter.api.Test void test() { new Shared().value(); } }
                        """)
                .write("src/test/java/p/SecondTest.java", """
                        package p;
                        class SecondTest { @org.junit.jupiter.api.Test void test() { new Shared().value(); } }
                        """).compile().graph();
        var reached = new ImpactGraph(List.of(graph), null).withOwners(Set.of("class:p/Helper"));
        assertTrue(reached.nodes().containsAll(Set.of("test:p.FirstTest", "test:p.SecondTest", "test:p.OtherTest")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "static", "named", "annotation", "configuration", "override", "factory", "stored", "register", "constructor"
    })
    void potentiallySharedDoublesKeepDispatch(String reason) throws IOException {
        TestProject sources = project();
        String owner = """
                package p;
                final class LocalTest {
                    private final class Fake extends Service {
                        int value() { return Helper.read(); }
                    }
                    @org.junit.jupiter.api.Test void test() { new Fake().value(); }
                }
                """;
        switch (reason) {
            case "static" -> owner = owner.replace("private final", "private static final");
            case "named" -> sources.write("src/test/java/p/Lookup.java",
                    "package p; class Lookup { String name = \"p.LocalTest$Fake\"; }");
            case "annotation" -> owner = owner.replace("private final",
                    "@org.springframework.stereotype.Component private final");
            case "configuration" -> owner = owner.replace("private final",
                    "@org.springframework.boot.test.context.TestConfiguration private final");
            case "override" -> owner = owner.replace("private final",
                    "@interface OverrideBean {} @OverrideBean Service bean; private final");
            case "factory" -> owner = owner.replace("private final",
                    "Service doWithSpring() { return new Fake(); } private final");
            case "stored" -> owner = owner.replace("new Fake().value();", "Registry.service = new Fake();");
            case "register" -> owner = owner.replace("return Helper", "Registry.service = this; return Helper");
            case "constructor" -> sources.write("src/main/java/p/Service.java",
                    "package p; class Service { Service() { Registry.service = this; } }");
            default -> throw new AssertionError(reason);
        }
        sources.write("src/main/java/p/Registry.java", "package p; class Registry { static Service service; }");
        DependencyGraph graph = sources.write("src/test/java/p/LocalTest.java", owner).compile().graph();
        var walk = new ImpactGraph(List.of(graph), null).withOwners(Set.of("class:p/Helper"));
        assertTrue(walk.contains("test:p.LocalTest"));
        assertTrue(walk.contains("test:p.OtherTest"));
    }

    @Test
    void testLambdaAndNestedInterfaceImplementationCanBeInstalledElsewhere() throws IOException {
        DependencyGraph graph = project()
                .write("src/main/java/p/Api.java", "package p; interface Api { int run(); }")
                .write("src/test/java/p/SampleTest.java", """
                        package p;
                        final class SampleTest {
                            static class Fake implements Api { public int run() { return Helper.read(); } }
                            Api factory() { return () -> Helper.read(); }
                            @org.junit.jupiter.api.Test void test() { new Fake().run(); }
                        }
                        """).compile().graph();
        assertTrue(graph.edges().contains(new Edge("dispatch:p/Api", "class:p/SampleTest", EdgeKinds.LAMBDA)));
        assertTrue(graph.edges().contains(new Edge("dispatch:p/Api", "class:p/SampleTest$Fake", EdgeKinds.SUBTYPE)));
    }

    @Test
    void privateInnerDoubleUsedOnlyByItsTestDoesNotReachOtherCallers() throws IOException {
        DependencyGraph graph = project().write("src/test/java/p/LocalTest.java", """
                package p;
                final class LocalTest {
                    private final class Fake extends Service {
                        int value() { return Helper.read(); }
                    }
                    @org.junit.jupiter.api.Test void test() { new Fake().value(); }
                }
                """).compile().graph();
        ImpactGraph impact = new ImpactGraph(List.of(graph), null);
        var changed = impact.withOwners(Set.of("class:p/Helper"));
        assertTrue(changed.contains("test:p.LocalTest"));
        assertFalse(changed.contains("test:p.OtherTest"), changed.path("test:p.LocalTest").toString());
        var parent = impact.withOwners(Set.of("class:p/Service"));
        assertTrue(parent.contains("test:p.LocalTest"));
        assertTrue(parent.contains("test:p.OtherTest"));
    }

    private TestProject project() throws IOException {
        return new TestProject(directory)
                .write("src/main/java/p/Service.java", "package p; class Service { int value() { return 1; } }")
                .write("src/main/java/p/Helper.java", "package p; class Helper { static int read() { return 2; } }")
                .write("src/main/java/p/Caller.java", "package p; class Caller { Service service; }")
                .write("src/test/java/p/OtherTest.java", """
                        package p;
                        class OtherTest { @org.junit.jupiter.api.Test void test() { new Caller(); } }
                        """);
    }
}
