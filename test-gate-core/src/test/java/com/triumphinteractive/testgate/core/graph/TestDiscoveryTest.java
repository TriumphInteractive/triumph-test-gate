package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestDiscoveryTest {

    @TempDir
    Path directory;
    TestProject project;

    @BeforeEach
    void createProject() {
        project = new TestProject(directory);
    }

    private void java(String name, String source) throws IOException {
        project.write("src/test/java/t/" + name + ".java",
                "package t; import org.junit.jupiter.api.*; import org.junit.jupiter.params.*;\n" + source);
    }

    private Set<String> tests() throws IOException {
        return project.compile().graph().tests().get(":test");
    }

    @Test
    void findsDirectInheritedAndComposedTests() throws IOException {
        java("Direct", "class Direct { @Test void t() { } }");
        java("Repeated", "class Repeated { @RepeatedTest(2) void t() { } }");
        java("Parameterized", "class Parameterized { @ParameterizedTest void t(int i) { } }");
        java("Factory", "class Factory { @TestFactory Object t() { return null; } }");
        java("Template", "@ParameterizedClass class Template { @TestTemplate void t() { } }");
        java("Base", "abstract class Base { @Test void t() { } }");
        java("Inherited", "class Inherited extends Base { }");
        java("Contract", "interface Contract { @Test default void t() { } }");
        java("Implements", "class Implements implements Contract { }");
        java("Fast", "@Test @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Fast { }");
        java("Faster", "@Fast @interface Faster { }");
        java("Composed", "class Composed { @Faster void t() { } }");
        java("Helper", "class Helper { @BeforeEach void t() { } }");
        java("Overridden", "class Overridden extends Base { void t() { } }");
        java("NotRunnable", "class NotRunnable { @Test private void a() { } @Test static void b() { } }");
        assertEquals(Set.of("t.Direct", "t.Repeated", "t.Parameterized", "t.Factory", "t.Template", "t.Inherited",
                "t.Implements", "t.Composed"), tests());
    }

    @Test
    void nestedClassesCountAsTheirTopLevelClass() throws IOException {
        java("Outer", "class Outer { @Nested class A { @Nested class B { @Test void t() { } } } }");
        java("Static", "class Static { static class A { @Test void t() { } } }");
        java("Base", "abstract class Base { @Nested class A { @Test void t() { } } }");
        java("Sub", "class Sub extends Base { }");
        java("Forgotten", "class Forgotten { class A { @Test void t() { } } }");
        assertEquals(Set.of("t.Outer", "t.Static", "t.Sub"), tests());
        assertTrue(TestProject.affectedBy(project.graph(), "t/Outer$A$B").contains("test:t.Outer"));
        assertTrue(project.graph().edges().contains(new Edge("test:t.Static", "class:t/Static$A", EdgeKinds.TEST)));
    }

    @Test
    void findsSpecifications() throws IOException {
        project.library("spock/lang/Specification.java", "package spock.lang; public abstract class Specification { }");
        project.write("src/test/groovy/t/BaseSpec.groovy", "package t\nabstract class BaseSpec extends spock.lang.Specification { }")
                .write("src/test/groovy/t/OrderSpec.groovy", "package t\nclass OrderSpec extends BaseSpec { def c = { 1 } }")
                .write("src/test/groovy/t/Helper.groovy", "package t\nclass Helper { def c = { 1 } }");
        assertEquals(Set.of("t.OrderSpec"), tests());
    }

    @Test
    void undecidableClassesCountAsTests() throws IOException {
        project.library("lib/Base.java", "package lib; public abstract class Base { }")
                .library("lib/Contract.java", "package lib; public interface Contract { }")
                .library("lib/Retry.java", """
                        package lib;
                        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                        public @interface Retry { }""");
        java("UnknownBase", "class UnknownBase extends lib.Base { }");
        java("UnknownAnnotation", "class UnknownAnnotation { @lib.Retry void t() { } }");
        java("UnknownContract", "class UnknownContract implements lib.Contract { }");
        java("Indirect", "class Indirect extends Middle { }");
        java("Middle", "abstract class Middle implements lib.Contract { }");
        java("Certain", "class Certain extends lib.Base implements lib.Contract { @lib.Retry void a() { } @Test void t() { } }");
        java("Inherits", "class Inherits extends Certain { }");
        java("Outer", "class Outer implements lib.Contract { @Nested class A { @Test void t() { } } }");
        java("Holder", "class Holder { static class A extends lib.Base { } static class B { @Test void t() { } } }");
        java("NestedUndecided", "class NestedUndecided { @Nested class A extends lib.Base { } }");
        java("KnownBase", "class KnownBase extends java.util.ArrayList<String> { }");
        project.write("src/test/groovy/t/Plain.groovy", "package t\nclass Plain { def c = { 1 } }\ntrait Mixin { int x }");
        Set<String> undecided = Set.of("t.UnknownBase", "t.UnknownAnnotation", "t.UnknownContract", "t.Indirect",
                "t.NestedUndecided");
        DependencyGraph graph = project.compile().graph();
        assertEquals(undecided, graph.undecidedTests());
        Set<String> all = new HashSet<>(undecided);
        all.addAll(Set.of("t.Certain", "t.Inherits", "t.Outer", "t.Holder"));
        assertEquals(all, graph.tests().get(":test"));
    }
}
