package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestDefinitionsTest {

    @TempDir
    Path root;
    private static final String SOURCE = "src/test/java/p/Sample.java";
    private static final String NAME = "p/Sample";

    private Path compile(String body, String output, String... options) throws IOException {
        TestProject project = new TestProject(root);
        project.write("src/main/java/p/Types.java", "package p; interface A {} interface B {}")
                .write(SOURCE, "package p; " + body).compile(options);
        Path file = root.resolve(output + "/p/Sample.class");
        Files.createDirectories(file.getParent());
        Files.copy(project.classes("java", "test").resolve("p/Sample.class"), file,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    private DependencyGraph graph(List<Path> dirs, GraphContributor... contributors) throws IOException {
        ProjectLayout original = new TestProject(root).layout();
        return GraphBuilder.build(new ProjectLayout(root, root, original.mainClassDirs(),
                new TreeMap<>(Map.of(":test", dirs)), original.mainSourceDirs(), original.testSourceDirs(),
                List.of(), List.of(), new TreeSet<>(Set.of("example"))), null, List.of(contributors));
    }

    @Test
    void bothDefinitionsContributeAndOrderDoesNotMatter() throws IOException {
        Path a = compile("abstract class Sample implements A { int left; String text() { return \"A.md\"; } }", "a");
        Path b = compile("@Deprecated class Sample implements B { int right; @org.junit.jupiter.api.Test void t() {}"
                + " String text() { return \"B.md\"; } }", "b");
        Files.writeString(root.resolve("A.md"), "first");
        Files.writeString(root.resolve("B.md"), "second");
        Set<String> seen = new HashSet<>();
        GraphContributor contributor = new GraphContributor() {
            public String adapter() {
                return "example";
            }

            public void contribute(GraphContext context, GraphSink sink) {
                seen.add(Digests.sha256(context.classBytes(NAME)));
            }
        };
        DependencyGraph graph = graph(List.of(root.resolve("a"), root.resolve("b")), contributor);
        assertEquals(Set.of(Digests.sha256(a), Digests.sha256(b)), seen);
        assertEquals(GraphJson.write(graph), GraphJson.write(graph(List.of(root.resolve("b"), root.resolve("a")))));
        ClassInfo info = graph.classes().get(NAME);
        assertEquals(Set.of("left", "right"), info.fields());
        assertEquals(Set.of("p/A", "p/B", "java/lang/Object"), info.supertypes());
        assertTrue(info.annotations().contains("java/lang/Deprecated"));
        assertFalse(info.abstractType());
        assertEquals(Set.of("p.Sample"), graph.tests().get(":test"));
        for (String type : List.of("A", "B")) {
            assertTrue(graph.edges().contains(new Edge("class:p/Sample", "file:" + type + ".md", EdgeKinds.READS)));
            assertTrue(graph.edges().contains(new Edge("class:p/Sample", "class:p/" + type, EdgeKinds.SUPERTYPE)));
        }
    }

    @Test
    void aBodyChangeInEitherDirectoryOrASwapChangesOnlyItsMethod() throws IOException {
        String body = "class Sample { int n() { return %d; } }";
        Path a = compile(body.formatted(1), "a");
        Path b = compile(body.formatted(2), "b");
        List<Path> dirs = List.of(root.resolve("a"), root.resolve("b"));
        ClassInfo original = graph(dirs).classes().get(NAME);
        byte[] first = Files.readAllBytes(a);
        Files.write(a, Files.readAllBytes(b));
        assertEquals(graph(List.of(root.resolve("b"))).classes().get(NAME), graph(dirs).classes().get(NAME));
        Files.write(b, first);
        ClassInfo swapped = graph(dirs).classes().get(NAME);
        assertNotEquals(original.methodDigests().get("n()I"), swapped.methodDigests().get("n()I"));
        assertEquals(original.shapeDigest(), swapped.shapeDigest());
        assertEquals(original.methodDigests().get("<init>()V"), swapped.methodDigests().get("<init>()V"));
        compile(body.formatted(3), "b");
        assertNotEquals(swapped.methodDigests(), graph(dirs).classes().get(NAME).methodDigests());
    }

    @Test
    void differingDebugInformationDoesNotChangeTheNode() throws IOException {
        String source = "class Sample { int n() { return 1; } }";
        Path a = compile(source, "a");
        Path b = compile(source, "b", "-g:source");
        assertNotEquals(-1L, Files.mismatch(a, b));
        assertEquals(graph(List.of(root.resolve("a"))).classes(),
                graph(List.of(root.resolve("a"), root.resolve("b"))).classes());
    }

    @Test
    void abstractShapesAndSpockNamesOfBothOutputsArePreserved() throws IOException {
        new TestProject(root).library("org/spockframework/runtime/model/FeatureMetadata.java", """
                package org.spockframework.runtime.model;
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                public @interface FeatureMetadata { String name(); }
                """);
        String sample = "%s class Sample { @org.spockframework.runtime.model.FeatureMetadata(name=\"%s\") void t() {} }";
        List<Path> dirs = List.of(root.resolve("a"), root.resolve("b"));
        compile(sample.formatted("abstract", "first"), "a");
        compile(sample.formatted("abstract", "second"), "b");
        ClassInfo both = graph(dirs).classes().get(NAME);
        assertTrue(both.abstractType());
        assertEquals(Set.of("first", "second"), both.spockFeatures());
        compile(sample.formatted("", "first"), "a");
        compile(sample.formatted("", "second"), "b");
        assertEquals(graph(dirs).classes().get(NAME).shapeDigest(), both.concreteShapeDigest());
    }

    @Test
    void undecidedOrCertainInOnlyOneCompilationStillCounts() throws IOException {
        new TestProject(root).library("lib/Marker.java", "package lib; public @interface Marker {}");
        List<Path> dirs = List.of(root.resolve("a"), root.resolve("b"));
        compile("class Sample {}", "a");
        compile("@lib.Marker class Sample {}", "b");
        DependencyGraph possible = graph(dirs);
        assertEquals(Set.of("p.Sample"), possible.tests().get(":test"));
        assertEquals(Set.of("p.Sample"), possible.undecidedTests());
        compile("class Sample { @org.junit.jupiter.api.Test void t() {} }", "a");
        assertEquals(Set.of("p.Sample"), graph(dirs).tests().get(":test"));
        assertEquals(Set.of(), graph(dirs).undecidedTests());
    }

    /** The superclass has a test in one compilation only, and only the other one has the subclass. */
    @Test
    void definitionsOfOneTaskSayNothingAboutTheTestsOfAnother() throws IOException {
        compile("abstract class Sample { @org.junit.jupiter.api.Test void t() {} }", "a");
        compile("abstract class Sample { void t() {} }", "b");
        new TestProject(root).write("src/test/java/p/Helper.java", "package p; class Helper extends Sample {}").compile();
        Path helper = new TestProject(root).classes("java", "test").resolve("p/Helper.class");
        Files.copy(helper, root.resolve("b/p/Helper.class"));
        ProjectLayout original = new TestProject(root).layout();
        DependencyGraph graph = GraphBuilder.build(new ProjectLayout(root, root, original.mainClassDirs(),
                new TreeMap<>(Map.of(":a", List.of(root.resolve("a")), ":b", List.of(root.resolve("b")))),
                original.mainSourceDirs(), original.testSourceDirs(), List.of(), List.of(), new TreeSet<>()), null, List.of());
        assertEquals(Set.of(), graph.tests().get(":b"));
    }

    @Test
    void productionCopiesAndMixedOutputsStillConflict() throws IOException {
        compile("class Sample { int a; }", "a");
        compile("class Sample { int b; }", "b");
        List<Path> outputs = List.of(root.resolve("a"), root.resolve("b"));
        List<Path> sources = List.of(root.resolve("src/test/java"));
        for (int production : List.of(1, 2)) {
            ProjectLayout layout = new ProjectLayout(root, root, outputs.subList(0, production),
                    new TreeMap<>(Map.of(":test", outputs.subList(production, 2))), sources, sources, List.of(),
                    List.of(), new TreeSet<>());
            assertThrows(IOException.class, () -> GraphBuilder.build(layout, null, List.of()));
        }
    }

    @Test
    void localDispatchNeedsProofForEveryDefinition() throws IOException {
        String test = """
                final class Sample {
                    private final class Fake extends Service { int value() { return %d; } }
                    @org.junit.jupiter.api.Test void t() { new Fake().value(); }
                }
                """;
        TestProject project = new TestProject(root);
        project.write("src/main/java/p/Service.java", "package p; class Service { int value() { return 0; } }");
        compile(test.formatted(1), "a");
        Path fake = project.classes("java", "test").resolve("p/Sample$Fake.class");
        Files.copy(fake, root.resolve("a/p/Sample$Fake.class"));
        compile(test.formatted(2), "b");
        Files.copy(fake, root.resolve("b/p/Sample$Fake.class"));
        Edge dispatch = new Edge("dispatch:p/Service", "class:p/Sample$Fake", EdgeKinds.SUBTYPE);
        assertFalse(graph(List.of(root.resolve("a"))).edges().contains(dispatch));
        assertTrue(graph(List.of(root.resolve("a"), root.resolve("b"))).edges().contains(dispatch));
    }

    @Test
    void unresolvedSourcesDoNotPermitDifferentDefinitions() throws IOException {
        compile("class Sample { int a; }", "a", "-g:none");
        compile("class Sample { int b; }", "b", "-g:none");
        assertThrows(IOException.class, () -> graph(List.of(root.resolve("a"), root.resolve("b"))));
    }
}
