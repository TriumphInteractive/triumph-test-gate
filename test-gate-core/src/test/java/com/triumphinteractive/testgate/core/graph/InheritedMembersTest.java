package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.verify.ProjectClasses;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifiers;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** An added test must not meet anything that its class inherits or passes on. The graphs come from real compilers. */
class InheritedMembersTest {

    private static final String TEST = "@Test public void added() { }";
    private static final String NESTED = "@Nested class Added { @Test void more() { } }";
    private static final String IMPORTS = "package p;\nimport org.junit.jupiter.api.*;\n";
    private static final String BASE = "abstract class Base { void helper() { } }";

    @TempDir
    Path root;

    /**
     * @param child  declaration with {@code %s} at the place of the addition
     * @param others sources of the other classes; a second one with the same type name replaces it in the working tree
     * @param reason part of the expected reason, {@code null} if the edit is append-only
     */
    record Case(String name, String child, String addition, List<String> others, String reason) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static Case test(String name, String header, String reason, String... others) {
        return new Case(name, header + " { @Test void old() { } %s }", TEST, List.of(others), reason);
    }

    private static Case nested(String name, String header, String reason, String... others) {
        return new Case(name, header + " { @Test void old() { } %s }", NESTED, List.of(others), reason);
    }

    static List<Case> cases() {
        String child = "class ChildTest extends Base";
        String supertype = "supertype of 'ChildTest'";
        String subclass = "subclass of 'ChildTest'";
        String methodOrder = "changes the fixed test order";
        String classOrder = "changes the fixed class order";
        String ordered = "@TestMethodOrder(MethodOrderer.MethodName.class) ";
        String orderedClasses = "@TestClassOrder(ClassOrderer.ClassName.class) ";
        String meta = "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Sorted { }";
        return List.of(
                test("project base class", child, null, BASE),
                test("generic project base class", "class ChildTest extends Base<String>", null, "abstract class Base<T> { T value; }"),
                test("chain of project types", "class ChildTest extends Middle implements Cleanup", null, BASE,
                        "abstract class Middle extends Base { }", "interface Cleanup extends Marker { default void clean() { } }",
                        "interface Marker { }"),
                test("field with the name", child, null, "abstract class Base { int added; }"),
                test("body of the base class changed", child, null, "abstract class Base { int a() { return 1; } }",
                        "abstract class Base { int a() { return 2; } }"),
                new Case("test of a nested class with a base class",
                        "class ChildTest { @Nested class Inner extends Base { @Test void old() { } %s } }", TEST, List.of(BASE), null),
                test("method of the base class", child, supertype, "abstract class Base { void added() { } }"),
                test("overload of a method of the base class", child, supertype, "abstract class Base { void added(int a) { } }"),
                test("private method of the base class", child, supertype, "abstract class Base { private void added(int a) { } }"),
                test("static method of the base class", child, supertype, "abstract class Base { static void added(Object a) { } }"),
                test("method of the base class of the base class", "class ChildTest extends Middle", supertype,
                        "abstract class Middle extends Base { }", "abstract class Base { void added() { } }"),
                test("default method of an interface", "class ChildTest implements Base", supertype,
                        "interface Base { default void added() { } }"),
                test("default method of an interface of the base class", child, supertype,
                        "abstract class Base implements Checks { }", "interface Checks { default void added() { } }"),
                test("method that only the old base class has", child, supertype, "abstract class Base { void added() { } }",
                        "abstract class Base { }"),
                test("method that only the new base class has", child, supertype, "abstract class Base { }",
                        "abstract class Base { void added(int a) { } }"),
                test("abstract method that the edit introduces", child, supertype, "abstract class Base { }",
                        "abstract class Base { abstract void added(); }"),
                test("library base class", "class ChildTest extends lib.Library", supertype),
                test("library type behind a project class", child, supertype, "abstract class Base extends lib.Library { }"),
                test("JDK interface", "class ChildTest implements java.io.Serializable", supertype),
                test("subclass without a base class", "class ChildTest", subclass, "class More extends ChildTest { }"),
                test("subclass", child, subclass, BASE, "class More extends ChildTest { }"),
                test("subclass whose interface has a default method of that name", "class ChildTest", subclass,
                        "interface Checks { default void added() { } }", "class More extends ChildTest implements Checks { }"),
                test("abstract class", "abstract class ChildTest extends Base", subclass, BASE),
                test("inherited method order", child, methodOrder, ordered + "abstract class Base { }"),
                test("method order of an interface", "class ChildTest implements Base", methodOrder, ordered + "interface Base { }"),
                test("method order in an annotation of the project", "@Sorted class ChildTest", methodOrder, ordered + meta),
                test("inherited method order in an annotation of the project", child, methodOrder, ordered + meta,
                        "@Sorted abstract class Base { }"),
                new Case("method order that the enclosing class inherits",
                        child + " { @Nested class Inner { @Test void old() { } %s } }", TEST,
                        List.of(ordered + "abstract class Base { }"), methodOrder),
                nested("nested class next to a project base class", child, null, BASE),
                nested("nested class with an inherited class order", child, classOrder, orderedClasses + "abstract class Base { }"),
                nested("nested class with an inherited class of the same name", child, supertype, "abstract class Base { class Added { } }"),
                nested("nested class next to a subclass", "class ChildTest", subclass, "class More extends ChildTest { }"));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void checksWhatTheClassInherits(Case test) throws Exception {
        String before = IMPORTS + test.child().formatted("");
        String after = IMPORTS + test.child().formatted(test.addition());
        Map<String, String> baseOthers = new LinkedHashMap<>();
        Map<String, String> headOthers = new LinkedHashMap<>();
        for (String other : test.others()) {
            String type = other.replaceAll("(?s).*?\\b(?:class|interface) (\\w+)\\b[^.(]*\\{.*", "$1");
            baseOthers.putIfAbsent(type, other);
            headOthers.put(type, other);
        }
        DependencyGraph base = graph("base", before, baseOthers);
        DependencyGraph head = graph("head", after, headOthers);

        var verifier = TestSourceVerifiers.forFile("ChildTest.java", ProjectClasses.of(base, head)).orElseThrow();
        assertEquals("", verifier.verify("ChildTest.java", before, before).reason());
        String reason = verifier.verify("ChildTest.java", before, after).reason();
        if (test.reason() == null) {
            assertEquals("", reason);
        } else {
            assertTrue(reason.contains(test.reason()), () -> "unexpected reason: " + reason);
        }
    }

    @Test
    void classWithAGroovyBaseClassStaysStrict() throws Exception {
        String before = IMPORTS + "class ChildTest extends GroovyBase { @Test void old() { } }";
        String after = before.replace("old() { }", "old() { } " + TEST);
        DependencyGraph[] graphs = new DependencyGraph[2];
        for (int i = 0; i < 2; i++) {
            graphs[i] = new TestProject(root.resolve("project" + i))
                    .write("src/main/groovy/p/GroovyBase.groovy", "package p\nclass GroovyBase { }")
                    .write("src/test/java/p/ChildTest.java", i == 0 ? before : after).compile().graph();
        }
        var verifier = TestSourceVerifiers.forFile("ChildTest.java", ProjectClasses.of(graphs[0], graphs[1])).orElseThrow();
        assertTrue(verifier.verify("ChildTest.java", before, after).reason().contains("supertype of 'ChildTest'"));
    }

    /** A class that only one of the graphs knows proves nothing about the other side. */
    @Test
    void classMustBeInBothGraphs() throws Exception {
        String before = IMPORTS + "class ChildTest extends Base { @Test void old() { } }";
        String after = before.replace("old() { }", "old() { } " + TEST);
        DependencyGraph full = graph("full", after, Map.of("Base", BASE));
        DependencyGraph empty = new TestProject(root.resolve("empty")).compile().graph();
        for (ProjectClasses classes : List.of(ProjectClasses.of(full, empty), ProjectClasses.of(empty, full),
                ProjectClasses.of(List.of("p.ChildTest", "p.Base")))) {
            var verifier = TestSourceVerifiers.forFile("ChildTest.java", classes).orElseThrow();
            assertFalse(verifier.verify("ChildTest.java", before, after).appendOnly());
        }
    }

    @Test
    void groovyTestsStayStrict() throws Exception {
        String test = " { @org.junit.jupiter.api.Test void old() { }\n%s }";
        String addition = "@org.junit.jupiter.api.Test void added() { }";
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("class ChildTest", "");
        expected.put("class ChildTest extends Base", "supertype of 'ChildTest'");
        expected.put("class Parent", "subclass of 'Parent'");
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            String before = "package p\n" + entry.getKey() + test.formatted("");
            String after = "package p\n" + entry.getKey() + test.formatted(addition);
            DependencyGraph[] graphs = new DependencyGraph[2];
            for (int i = 0; i < 2; i++) {
                graphs[i] = new TestProject(root.resolve(expected.size() + entry.getKey().replace(' ', '_') + i))
                        .write("src/test/groovy/p/Edited.groovy", i == 0 ? before : after)
                        .write("src/test/groovy/p/Others.groovy", "package p\nclass Base { }\n"
                                + (entry.getKey().endsWith("Parent") ? "class More extends Parent { }" : ""))
                        .compile().graph();
            }
            var verifier = TestSourceVerifiers.forFile("Edited.groovy", ProjectClasses.of(graphs[0], graphs[1])).orElseThrow();
            String reason = verifier.verify("Edited.groovy", before, after).reason();
            assertTrue(entry.getValue().isEmpty() ? reason.isEmpty() : reason.contains(entry.getValue()), reason);
        }
    }

    private DependencyGraph graph(String directory, String child, Map<String, String> others) throws Exception {
        TestProject project = new TestProject(root.resolve(directory))
                .library("lib/Library.java", "package lib; public class Library { }")
                .write("src/test/java/p/ChildTest.java", child);
        for (Map.Entry<String, String> other : others.entrySet()) {
            project.write("src/test/java/p/" + other.getKey() + ".java", IMPORTS + other.getValue());
        }
        return project.compile("-proc:none").graph();
    }
}
