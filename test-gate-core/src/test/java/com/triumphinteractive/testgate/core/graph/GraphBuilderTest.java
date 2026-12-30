package com.triumphinteractive.testgate.core.graph;

import static com.triumphinteractive.testgate.core.graph.TestProject.affectedBy;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

class GraphBuilderTest {

    @TempDir
    Path directory;
    TestProject project;

    @BeforeEach
    void createProject() {
        project = new TestProject(directory);
    }

    @Test
    void everyTypedReferenceIsAnEdge() throws IOException {
        for (String name : List.of("InSignature", "InField", "InParameter", "Thrown", "Caught", "Literal", "Created",
                "StaticOwner", "Cast", "InArray", "MethodReference", "InLambda", "AnnotationValue", "InRecord",
                "Bound", "LocalGeneric")) {
            project.write("src/main/java/p/" + name + ".java",
                    "package p; public class " + name + " extends RuntimeException { public static void call() {} }");
        }
        project.write("src/main/java/p/Color.java", "package p; public enum Color { RED }")
                .write("src/main/java/p/Marker.java",
                        "package p; public @interface Marker { Class<?>[] types(); Color color(); }")
                .write("src/main/java/p/User.java", """
                        package p;
                        import java.util.*;
                        @Marker(types = {AnnotationValue.class}, color = Color.RED)
                        class User<T extends Bound> {
                            List<InSignature> list;
                            InField field;
                            record Part(InRecord component) {}
                            void run(InParameter parameter, Object o) throws Thrown {
                                try { o.hashCode(); } catch (Caught e) { }
                                Object a = Literal.class;
                                new Created();
                                StaticOwner.call();
                                a = (Cast) o;
                                a = new InArray[0][0];
                                Runnable r = MethodReference::call;
                                Runnable s = () -> InLambda.call();
                                List<LocalGeneric> local = null;
                            }
                        }
                        """).compile();
        DependencyGraph graph = project.graph();
        for (String name : graph.classes().keySet()) {
            if (!name.startsWith("p/User")) {
                String source = name.equals("p/InRecord") ? "class:p/User$Part" : "class:p/User";
                assertTrue(graph.edges().contains(new Edge(source, "class:" + name, EdgeKinds.TYPE)), name);
                assertTrue(graph.edges().contains(new Edge(source, "dispatch:" + name, EdgeKinds.DISPATCH)), name);
            }
        }
        assertTrue(graph.edges().contains(new Edge("class:p/User", "class:p/User$Part", EdgeKinds.NEST)));
        assertTrue(graph.edges().stream().allMatch(edge -> graph.classes().containsKey(edge.target()
                .substring(edge.target().indexOf(':') + 1))));
    }

    /** The application and a project that it depends on, both with a class p.Twin. */
    @Test
    void twoProjectsWithOneClassNameAreRefusedUnlessTheClassesAreEqual() throws IOException {
        Path root = directory.toRealPath();
        TestProject app = new TestProject(root).write("src/main/java/p/Twin.java", "package p; class Twin { }")
                .write("src/test/java/p/TwinTest.java", "package p; class TwinTest { Twin twin; }").compile();
        TestProject library = new TestProject(root.resolve("library"))
                .write("src/main/java/p/Twin.java", "package p; class Twin { }").compile();
        ProjectLayout own = app.layout();
        ProjectLayout both = new ProjectLayout(root, root,
                List.of(app.classes("java", "main"), library.classes("java", "main")), own.testClassDirs(),
                List.of(root.resolve("src/main/java"), root.resolve("library/src/main/java")), own.testSourceDirs(),
                List.of(), List.of(), own.adapters());
        // Nothing says which of the two sources the class is from, so an edit of either is an unknown file.
        assertNull(GraphBuilder.build(both, null, List.of()).classes().get("p/Twin").sourceFile());

        library.write("src/main/java/p/Twin.java", "package p; class Twin { int other; }").compile();
        String message = assertThrows(IOException.class, () -> GraphBuilder.build(both, null, List.of())).getMessage();
        assertTrue(message.startsWith("Different classes with the same name: "), message);
        assertTrue(message.contains(app.classes("java", "main").resolve("p/Twin.class").toString())
                && message.contains(library.classes("java", "main").resolve("p/Twin.class").toString()), message);
        assertTrue(message.contains("rename one, or take its project off the class path"), message);
    }

    @Test
    void implementationReachesCallersOfTheInterfaceButNotSiblings() throws IOException {
        project.write("src/main/java/p/Api.java", "package p; public interface Api { void run(); }")
                .write("src/main/java/p/Base.java", """
                        package p;
                        abstract class Base implements Api { public void run() { hook(); } abstract void hook(); }""")
                .write("src/main/java/p/One.java", """
                        package p;
                        class One extends Base { public void run() { super.run(); } void hook() { } }""")
                .write("src/main/java/p/Two.java", "package p; class Two extends Base { void hook() { } }")
                .write("src/main/java/p/Caller.java", "package p; class Caller { void go(Api api) { api.run(); } }")
                .compile();
        DependencyGraph graph = project.graph();
        Set<String> affected = affectedBy(graph, "p/One");
        assertTrue(affected.contains("class:p/Caller"));
        assertFalse(affected.contains("class:p/Two"));
        assertTrue(affectedBy(graph, "p/Api").containsAll(Set.of("class:p/One", "class:p/Two", "class:p/Caller")));
    }

    @Test
    void javaLambdaReachesCallersOfItsInterface() throws IOException {
        project.write("src/main/java/p/Parent.java", "package p; interface Parent { void run(); }")
                .write("src/main/java/p/Api.java", "package p; interface Api extends Parent { }")
                .write("src/main/java/p/Mark.java", "package p; interface Mark { }")
                .write("src/main/java/p/Caller.java", "package p; class Caller { void go(Parent p) { p.run(); } }")
                .write("src/main/java/p/Lambda.java", "package p; class Lambda { Object o() { return (Api) () -> { }; } }")
                .write("src/main/java/p/Reference.java", "package p; class Reference { Api a = this::hashCode; }")
                .write("src/main/java/p/Marked.java", """
                        package p;
                        class Marked { Object o() { return (Runnable & java.io.Serializable & Mark) () -> { }; } }""")
                .write("src/main/java/p/User.java", "package p; class User { Api api; Mark mark; }")
                .compile();
        DependencyGraph graph = project.graph();
        assertEquals(Set.of(
                new Edge("dispatch:p/Api", "class:p/Lambda", EdgeKinds.LAMBDA),
                new Edge("dispatch:p/Api", "class:p/Reference", EdgeKinds.LAMBDA),
                new Edge("dispatch:p/Mark", "class:p/Marked", EdgeKinds.LAMBDA)), ofKind(graph, EdgeKinds.LAMBDA));
        assertTrue(affectedBy(graph, "p/Lambda").contains("class:p/Caller"));
    }

    @Test
    void coercedGroovyClosureReachesCallersOfItsInterface() throws IOException {
        project.write("src/main/groovy/p/Api.groovy", "package p\ninterface Api { int go(int x) }")
                .write("src/main/groovy/p/Caller.groovy", "package p\nclass Caller { def run(Api a) { a.go(1) } }")
                .write("src/main/groovy/p/Users.groovy", """
                        package p
                        import groovy.transform.CompileStatic
                        class As { def x() { { a -> a } as Api } }
                        class Assigned { def x() { Api api = { a -> a }; api } }
                        class Pointer { def x() { Api api = this.&hashCode; api } }
                        class NotAClosure { def x(o) { Api api = o; o as Api } }
                        @CompileStatic class StaticAs { def x() { { a -> 1 } as Api } }
                        @CompileStatic class StaticAssigned { def x() { Api api = { int a -> a }; api } }
                        @CompileStatic class StaticLambda { def x() { Api api = (int a) -> a; api } }
                        """).compile();
        DependencyGraph graph = project.graph();
        assertEquals(Set.of("As", "Assigned", "Pointer", "StaticAs", "StaticAssigned", "StaticLambda"),
                ofKind(graph, EdgeKinds.LAMBDA).stream().map(edge -> edge.target().substring("class:p/".length()))
                        .collect(Collectors.toSet()));
        assertTrue(affectedBy(graph, "p/As$_x_closure1").contains("class:p/Caller"));
    }

    @Test
    void nestedImplementationsOfASealedTypeAreSiblingsToo() throws IOException {
        project.write("src/main/java/p/Shape.java", """
                        package p;
                        public sealed interface Shape {
                            int area();
                            record Square(int side) implements Shape { public int area() { return side * side; } }
                            record Line() implements Shape { public int area() { return 0; } }
                        }
                        """)
                .write("src/main/java/p/Caller.java", "package p; class Caller { int go(Shape s) { return s.area(); } }")
                .compile();
        Set<String> affected = affectedBy(project.graph(), "p/Shape$Square");
        assertTrue(affected.contains("class:p/Caller"));
        assertFalse(affected.contains("class:p/Shape$Line"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void untypedGroovyCallsGiveNoEdges(boolean classicCallSites) throws IOException {
        project.classicCallSites = classicCallSites;
        project.write("src/main/groovy/p/Store.groovy",
                        "package p\nclass Store { def name\n def save(o) { o } \n def find(o) { o } }")
                .write("src/main/groovy/save.groovy", "println 'a script class with the name of a method'")
                .write("src/main/groovy/p/Dynamic.groovy", """
                        package p
                        class Dynamic {
                            def run(service) {
                                service.save(1)
                                service.find(2).each { it.save(it.name) }
                                service.name = 'x'
                            }
                        }
                        """)
                .write("src/main/groovy/p/Static.groovy", """
                        package p
                        @groovy.transform.CompileStatic
                        class Static { def run(Store service) { service.save(1) } }
                        """)
                .compile();
        DependencyGraph graph = project.graph();
        assertEquals(Set.of("class:p/Dynamic$_run_closure1", "dispatch:p/Dynamic$_run_closure1"),
                graph.edges().stream().filter(edge -> edge.source().equals("class:p/Dynamic")).map(Edge::target)
                        .collect(Collectors.toSet()));
        assertTrue(graph.edges().stream().filter(edge -> edge.source().equals("class:p/Dynamic$_run_closure1"))
                .allMatch(edge -> edge.target().endsWith(":p/Dynamic")));
        assertTrue(graph.edges().contains(new Edge("class:p/Static", "class:p/Store", EdgeKinds.TYPE)));
    }

    @Test
    void stringsThatNameAClassAreEdges() throws IOException {
        project.write("src/main/java/p/Feature.java", "package p; class Feature { static class Part { } }")
                .write("src/main/java/p/When.java", "package p; @interface When { String[] value(); }")
                .write("src/main/java/p/A.java", "package p; @When({\"other\", \"p.Feature\"}) class A { }")
                .write("src/main/java/p/B.java", "package p; class B { Object o() { return \"p/Feature\"; } }")
                .write("src/main/java/p/C.java", "package p; class C { static final String N = \"p.Feature$Part\"; }")
                .write("src/main/java/p/D.java", "package p; class D { Object o() { return \"use p.Feature\"; } }")
                .write("src/main/groovy/p/E.groovy", "package p\nclass E { def x = 'p.Feature' }")
                .compile();
        assertEquals(Set.of(
                new Edge("class:p/A", "class:p/Feature", EdgeKinds.NAME),
                new Edge("class:p/B", "class:p/Feature", EdgeKinds.NAME),
                new Edge("class:p/C", "class:p/Feature$Part", EdgeKinds.NAME),
                new Edge("class:p/E", "class:p/Feature", EdgeKinds.NAME)), ofKind(project.graph(), EdgeKinds.NAME));
    }

    @Test
    void testClassesDependOnDocumentsThatTheyName() throws IOException {
        project.write("README.md", "x").write("docs/README.md", "x").write("docs/OTHER.md", "x").write("LICENSE", "x")
                .write("build/README.md", "x").write(".git/README.md", "x")
                .write("nested/.git", "gitdir: elsewhere").write("nested/README.md", "x")
                .write("src/main/java/p/Main.java", "package p; class Main { String s = \"LICENSE\"; }")
                .write("src/test/java/p/DocTest.java", """
                        package p;
                        class DocTest {
                            String read(String dir) { return dir + "/README.md"; }
                            String other(String dir) { return "LICENSE"; }
                        }""").compile();
        assertEquals(Set.of(
                new Edge("class:p/DocTest", "file:README.md", EdgeKinds.READS),
                new Edge("class:p/DocTest", "file:docs/README.md", EdgeKinds.READS),
                new Edge("class:p/DocTest", "file:LICENSE", EdgeKinds.READS)), ofKind(project.graph(), EdgeKinds.READS));
    }

    @Test
    void classThatUsesAClassReadingLibraryDependsOnAllClasses() throws IOException {
        project.library("com/tngtech/archunit/lang/ArchRule.java",
                        "package com.tngtech.archunit.lang; public interface ArchRule { void check(); }")
                .library("com/tngtech/archunit/junit/AnalyzeClasses.java",
                        "package com.tngtech.archunit.junit; public @interface AnalyzeClasses { }")
                .library("org/springframework/modulith/core/ApplicationModules.java", """
                        package org.springframework.modulith.core;
                        public class ApplicationModules {
                            public static ApplicationModules of(Class<?> type) { return null; }
                            public void verify() { }
                        }""")
                .library("io/github/classgraph/ClassGraph.java",
                        "package io.github.classgraph; public class ClassGraph { public Object scan() { return null; } }")
                .library("org/reflections/Reflections.java",
                        "package org.reflections; public class Reflections { public Reflections(String p) { } }")
                .write("src/main/java/p/Main.java",
                        "package p; class Main { Object scan() { return new io.github.classgraph.ClassGraph().scan(); } }")
                .write("src/test/java/p/RuleTest.java",
                        "package p; class RuleTest { com.tngtech.archunit.lang.ArchRule rule; }")
                .write("src/test/java/p/AnnotatedTest.java",
                        "package p; @com.tngtech.archunit.junit.AnalyzeClasses class AnnotatedTest { }")
                .write("src/test/java/p/ModulesTest.java", """
                        package p;
                        class ModulesTest {
                            void verify() { org.springframework.modulith.core.ApplicationModules.of(Main.class).verify(); }
                        }""")
                .write("src/test/java/p/ScanTest.java", """
                        package p;
                        class ScanTest {
                            Runnable inLambda = () -> new io.github.classgraph.ClassGraph().scan();
                            class Nested { Object found = new org.reflections.Reflections("p"); }
                        }""")
                .write("src/test/java/p/PlainTest.java", "package p; class PlainTest { Main main; }").compile();
        assertEquals(Set.of(
                new Edge("class:p/Main", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/RuleTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/AnnotatedTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ModulesTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ScanTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ScanTest$Nested", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS)),
                ofKind(project.graph(), EdgeKinds.SCANS));
    }

    @Test
    void callThatListsTheClassesOfAPackageCountsButNotItsNeighbors() throws IOException {
        project.library("nl/jqno/equalsverifier/ConfiguredEqualsVerifier.java", """
                        package nl.jqno.equalsverifier;
                        public class ConfiguredEqualsVerifier { public Object forPackage(String name) { return null; } }""")
                .library("nl/jqno/equalsverifier/EqualsVerifier.java", """
                        package nl.jqno.equalsverifier;
                        public class EqualsVerifier {
                            public static Object forClass(Class<?> type) { return null; }
                            public static Object forPackage(String name) { return null; }
                            public static ConfiguredEqualsVerifier simple() { return null; }
                        }""")
                .write("src/main/java/p/Main.java", "package p; public class Main { }")
                .write("src/test/java/p/OneClassTest.java", """
                        package p;
                        class OneClassTest {
                            Object one = nl.jqno.equalsverifier.EqualsVerifier.forClass(Main.class);
                            Object method = org.junit.platform.commons.support.ReflectionSupport.findMethod(Main.class, "x");
                        }""")
                .write("src/test/java/p/PackageTest.java",
                        "package p; class PackageTest { Object all = nl.jqno.equalsverifier.EqualsVerifier.forPackage(\"p\"); }")
                .write("src/test/java/p/ConfiguredTest.java", """
                        package p;
                        class ConfiguredTest { Object all = nl.jqno.equalsverifier.EqualsVerifier.simple().forPackage("p"); }""")
                .write("src/test/java/p/FindTest.java", """
                        package p;
                        class FindTest {
                            Object all = org.junit.platform.commons.support.ReflectionSupport
                                    .findAllClassesInPackage("p", type -> true, name -> true);
                        }""")
                .write("src/test/groovy/p/GroovyOneSpec.groovy", """
                        package p
                        class GroovyOneSpec { def check() { nl.jqno.equalsverifier.EqualsVerifier.forClass(Main) } }""")
                .write("src/test/groovy/p/GroovyPackageSpec.groovy", """
                        package p
                        class GroovyPackageSpec { def check() { nl.jqno.equalsverifier.EqualsVerifier.forPackage('p') } }""")
                .write("src/test/groovy/p/OtherForPackageSpec.groovy", """
                        package p
                        class OtherForPackageSpec { def check(Map helper) { helper.forPackage('p') } }""")
                .compile();
        assertEquals(Set.of(
                new Edge("class:p/PackageTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ConfiguredTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/FindTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/GroovyPackageSpec", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS)),
                ofKind(project.graph(), EdgeKinds.SCANS));
    }

    /** The method does not have to be called where it is named: a reference, a pointer, or its name is enough. */
    @Test
    void listingOfClassesThroughAReferenceOrByNameCounts() throws IOException {
        project.library("nl/jqno/equalsverifier/EqualsVerifier.java", """
                        package nl.jqno.equalsverifier;
                        public class EqualsVerifier {
                            public static Object forClass(Class<?> type) { return null; }
                            public static Object forPackage(String name) { return null; }
                        }""")
                .write("src/main/java/p/Main.java", "package p; public class Main { }")
                .write("src/test/java/p/ReferenceTest.java", """
                        package p;
                        class ReferenceTest {
                            java.util.function.Function<String, Object> all = nl.jqno.equalsverifier.EqualsVerifier::forPackage;
                        }""")
                .write("src/test/java/p/OtherReferenceTest.java", """
                        package p;
                        class OtherReferenceTest {
                            java.util.function.Function<Class<?>, Object> one = nl.jqno.equalsverifier.EqualsVerifier::forClass;
                        }""")
                .write("src/test/java/p/ReflectiveTest.java", """
                        package p;
                        class ReflectiveTest {
                            Object find() throws Exception {
                                return nl.jqno.equalsverifier.EqualsVerifier.class.getMethod("forPackage", String.class);
                            }
                        }""")
                .write("src/test/java/p/NameOnlyTest.java", "package p; class NameOnlyTest { String name = \"forPackage\"; }")
                .write("src/test/java/p/ByNamesTest.java", """
                        package p;
                        class ByNamesTest {
                            Object find() throws Exception {
                                return Class.forName("nl.jqno.equalsverifier.EqualsVerifier")
                                        .getMethod("forPackage", String.class);
                            }
                        }""")
                .write("src/test/java/p/OtherByNamesTest.java", """
                        package p;
                        class OtherByNamesTest {
                            Object find() throws Exception {
                                return Class.forName("nl.jqno.equalsverifier.EqualsVerifier")
                                        .getMethod("forClass", Class.class);
                            }
                        }""")
                .write("src/test/groovy/p/GroovyPointerSpec.groovy", """
                        package p
                        class GroovyPointerSpec { def check() { nl.jqno.equalsverifier.EqualsVerifier.&forPackage } }""")
                .write("src/test/groovy/p/GroovyReferenceSpec.groovy", """
                        package p
                        class GroovyReferenceSpec { def check() { nl.jqno.equalsverifier.EqualsVerifier::forPackage } }""")
                .write("src/test/groovy/p/GroovyOtherPointerSpec.groovy", """
                        package p
                        class GroovyOtherPointerSpec { def check() { nl.jqno.equalsverifier.EqualsVerifier.&forClass } }""")
                .compile();
        assertEquals(Set.of(
                new Edge("class:p/ReferenceTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ReflectiveTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ByNamesTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/GroovyPointerSpec", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/GroovyReferenceSpec", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS)),
                ofKind(project.graph(), EdgeKinds.SCANS));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classesThatCanStartAProcessAreMarked(boolean classicCallSites) throws IOException {
        project.classicCallSites = classicCallSites;
        for (String name : List.of("org/apache/commons/exec/DefaultExecutor", "org/zeroturnaround/exec/ProcessExecutor",
                "com/zaxxer/nuprocess/NuProcessBuilder", "com/pty4j/PtyProcessBuilder",
                "org/codehaus/plexus/util/cli/Commandline", "org/apache/tools/ant/taskdefs/Java",
                "org/apache/tools/ant/taskdefs/ExecTask", "org/apache/tools/ant/taskdefs/Execute",
                "org/apache/maven/shared/invoker/DefaultInvoker", "org/apache/maven/shared/verifier/Verifier",
                "groovy/ant/AntBuilder", "groovy/util/AntBuilder",
                "org/apache/maven/it/Verifier", "org/gradle/testkit/runner/GradleRunner",
                "org/gradle/tooling/GradleConnector")) {
            int slash = name.lastIndexOf('/');
            String type = name.substring(slash + 1);
            project.library(name + ".java", "package " + name.substring(0, slash).replace('/', '.') + "; public class "
                    + type + " { }").write("src/test/java/yes/" + name.replace('/', '_') + ".java",
                    "package yes; class " + name.replace('/', '_') + " { Object o = new " + name.replace('/', '.') + "(); }");
        }
        project.library("lib/FrozenList.java", "package lib; public interface FrozenList<T> extends java.util.List<T> { }")
                .library("lib/FrozenMap.java", "package lib; public interface FrozenMap<K, V> extends java.util.Map<K, V> { }")
                .library("org/apache/tools/ant/taskdefs/Javac.java",
                        "package org.apache.tools.ant.taskdefs; public class Javac { }")
                .write("src/main/java/yes/Java.java", """
                        package yes;
                        class Builder { Object run() throws Exception { return new ProcessBuilder("x").start(); } }
                        class Exec { void run() throws Exception { Runtime.getRuntime().exec("x"); } }
                        class Reference {
                            interface Start { Process of(String command) throws Exception; }
                            Start start = Runtime.getRuntime()::exec;
                        }
                        class Result { void run(java.util.concurrent.Callable<Process> start) { } }
                        class Reflective {
                            Object run() throws Exception { return Runtime.class.getMethod("exec", String.class); }
                        }
                        class Named { String name = "java.lang.ProcessBuilder"; }
                        class Stored {
                            String[] names = {"exec"};
                            Object run() throws Exception { return Runtime.class.getMethod(names[0], String.class); }
                        }
                        class Elsewhere {
                            String name() { return "exec"; }
                            Object run() throws Exception { return Runtime.class.getMethod(name(), String.class); }
                        }""")
                .write("src/main/java/no/Java.java", """
                        package no;
                        class Processors { int count = Runtime.getRuntime().availableProcessors(); }
                        class Id { long id = ProcessHandle.current().pid(); }
                        class Pool { void run(java.util.concurrent.Executor pool) { pool.execute(() -> { }); } }
                        class Text { String text = "exec execute"; String name = "execute"; }
                        class Compiler { Object javac = new org.apache.tools.ant.taskdefs.Javac(); }
                        class ByHelper { yes.Helper helper; void run() { helper.run(); } }""")
                .write("src/main/java/yes/Helper.java",
                        "package yes; public class Helper { ProcessBuilder builder; public void run() { } }")
                .write("src/main/groovy/yes/Groovy.groovy", """
                        package yes
                        class Literal { def run() { 'ls'.execute() } }
                        class Template { def run(x) { "ls ${x}".execute() } }
                        class Words { def run() { ['ls', '-l'].execute() } }
                        class Options { def run() { ['ls'].execute(dir: 'x') } }
                        class Environment { def run() { 'ls'.execute([], new File('.')) } }
                        class NullWithCast { def run(cmd) { cmd.execute((List) null, new File('.')) } }
                        class UnknownWithCast { def run(cmd, a, b) { cmd.execute((List) a, (File) b) } }
                        class ListOfBoth { def run(List cmd, List both) { cmd.execute(both) } }
                        class LiteralOfBoth { def run(cmd) { cmd.execute([[], new File('.')]) } }
                        class LibraryList { def run(cmd, lib.FrozenList env, File dir) { cmd.execute(env, dir) } }
                        class LibraryReceiver { def run(lib.FrozenList cmd) { cmd.execute() } }
                        class TupleReceiver { def run(Tuple2 cmd) { cmd.pipeline() } }
                        class TupleOfEnvironment { def run(cmd, Tuple2 env, File dir) { cmd.execute(env, dir) } }
                        class Settings { def run(cmd, ConfigObject options) { cmd.execute(options) } }
                        class LibraryMap { def run(cmd, lib.FrozenMap options) { cmd.execute(options) } }
                        class Strings { def run(String[] words) { words.execute() } }
                        class Unknown { def command; def run() { command.execute() } }
                        class Safe { def command; def run() { command?.execute() } }
                        class Spread { def run() { ['ls', 'pwd']*.execute() } }
                        class Pointer { def run() { 'ls'.&execute } }
                        class Several { def run() { ['ls', 'wc'].pipeline() } }
                        class CreatedCommand { def run(a) { new ArrayList(a).execute() + new String(a).execute(a) } }
                        class CreatedText { def run(a, b) { new org.codehaus.groovy.runtime.GStringImpl(a, b).execute() } }
                        class SpreadExec { def run(runtime, List a) { runtime.exec(*a) } }
                        class ByBuilder { def run() { 'ls'.toProcessBuilder() } }
                        class DynamicExec { def run() { Runtime.runtime.exec('ls') } }
                        class UntypedExec { def runtime; def run(args) { runtime.exec(args) } }
                        class ParameterExec { def run(helper) { helper.exec('x') } }
                        class Second { def run(service, a, b) { service.execute(a, b, 1) + service.name(a).execute(a) } }
                        class Inner { def run(service, a) { service.handle(a.execute(), 'x', 1) } }
                        class Choice { def run(a, b) { a.execute(b ? [dir: 'x'] : 'y') + a.execute(b ?: 'y') } }
                        class Spreads { def run(a, List b) { a.execute(*b) } }
                        class TwoArguments { def run(command, a, b) { command.execute(a, b) } }
                        class StringNamedSql { def run(String sql) { sql.execute() } }
                        class OneOfTwo { def sql; def run(x, a) { (x ? sql : a).execute(a) } }
                        class Script { def js; def run() { js.execute() } }
                        class FieldOfString { String command; def run() { command.execute() } }
                        class FieldOfDeque { Deque<String> command; def run() { command.execute() } }
                        class PartOfField { def holder; def run() { this.holder.command.execute() } }
                        class ByString { def run(command) { command.invokeMethod('execute', null) } }
                        class ExecPointer { def run(runtime) { runtime.&exec } }
                        class ManyWords { def run(Collection<String> words) { words.execute() } }
                        class AnyWords { def run(Iterable<String> words) { words.execute() } }
                        class Characters { def run(CharSequence command) { command.execute() } }
                        class Value { def run(Serializable command) { command.execute() } }
                        class Order { def run(Comparable command) { command.execute() } }
                        @groovy.transform.CompileStatic class Typed { def run() { 'ls'.execute() } }""")
                .write("src/main/groovy/no/Groovy.groovy", """
                        package no
                        class Plain { def run(list) { list.collect { it.name } } }
                        class Word { def run(action) { action == 'execute' ? [action: 'execute'] : [all: 'index execute'] } }
                        class Constant { static final String ACTION = 'execute'; def run(x) { x.show(ACTION) } }
                        class Mappings { static routes = {
                            "/a"(controller: 'jobs', action: 'execute'); group('/b') { "/c"(action: 'execute') } } }
                        class Mapping { static routes = { '/run'(controller: 'jobs', action: 'execute') } }
                        class Named { def execute() { log('execute') }; def log(text) { text } }""")
                .write("src/main/java/no/Jobs.java",
                        "package no; public class Jobs { public Object exec(Object job) { return job; } }")
                .write("src/main/groovy/typed/Groovy.groovy", """
                        package typed
                        class InClosure { def command; def run() { [1].each { command.execute() } } }
                        class Statement { def sql; def run() { sql.execute('select 1') } }
                        class Created {
                            def run(a) { new Query(a).execute(a) + new Query().execute { 1 } + new Query(a).execute() }
                            def command(a) { a.container(a).exec() + a?.exec() }
                            def statement(connection, a) { connection.with { statement -> statement.execute(a) } }
                        }
                        class OfSuperclass extends Query {
                            def execute() { super.execute() }
                            def execute(a) { super.execute(a) }
                            def exec(a) { super.exec(a) }
                        }
                        class Tasks { def run(java.util.concurrent.Executor pool) { pool.execute { 1 } } }
                        class OtherExec { def run(no.Jobs jobs) { jobs.exec('x') } }
                        class DelegateExec { def run(runtime) { runtime.with { exec('ls') } } }
                        class DelegateWords { def run(command) { command.with { execute() } } }
                        class OwnExec { def run() { exec('x') }; def exec(job) { job } }
                        class Database { def run(Query query) { query.execute('select 1') } }
                        class Fields {
                            Query query
                            def run(a, b) { query.execute(a) + query.execute(a, b) + query.execute() + query.execute(a, 'x') }
                        }
                        class ManyArguments {
                            def run(service, a, b) { service.execute(a, b, 1) + service.execute(a, b, 1, 2, 3, 4, 5, 6) }
                        }
                        class Named {
                            def sql, isolatedSql, js
                            def run(a, b) {
                                sql.execute(a) + sql.execute(a, b) + isolatedSql.execute() + js.exec(a) + js.exec(a, b)
                            }
                            def later(a) { [1].each { sql.execute(a); js.exec(a) } }
                            def shared(sql, a) { [1].each { sql.execute(a) } }
                        }
                        class Declared {
                            def run(Query query, a, b) { Query other = query; other.execute(a) + query.execute(a, b) }
                        }
                        class Statements {
                            def run(db, a, b) { db.execute('select ?', [a]) + db.execute("select ${a}", b) + db.execute(a, [b]) }
                            def later(db, String text) { db.execute(text) }
                        }
                        class Casts { def run(db, a, b) { db.execute((String) a, (Map) b) + db.execute((String) a) } }
                        class Texts { def run(sql, b) { sql.execute("select ${b}") + sql.execute { b } } }
                        class Query {
                            Query() { }
                            Query(a) { }
                            def execute(text) { text }
                            def exec(text) { text }
                        }
                        class Own { def execute() { 1 } }
                        class Self { def run() { execute() }; def execute() { 1 } }""")
                .compile();
        Set<String> marked = ofKind(project.graph(), EdgeKinds.STARTS).stream().map(Edge::source)
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> expected = project.graph().classes().keySet().stream().filter(name -> name.startsWith("yes/"))
                .map(NodeIds::classNode).collect(Collectors.toCollection(TreeSet::new));
        // The closure hands the call on. Its class has the mark, not the class around it.
        expected.addAll(Set.of("class:typed/DelegateExec$_run_closure1", "class:typed/DelegateWords$_run_closure1",
                "class:typed/InClosure$_run_closure1"));
        assertEquals(expected, marked);
        assertEquals(Set.of(NodeIds.PROCESSES), ofKind(project.graph(), EdgeKinds.STARTS).stream().map(Edge::target)
                .collect(Collectors.toSet()));
    }

    /** Spock calls the method of a condition by its name, and an interaction names a method that nothing calls. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void conditionsOfSpockAreJudgedByTheirReceiver(boolean classicCallSites) throws IOException {
        project.classicCallSites = classicCallSites;
        project.spock = true;
        // The compiler plugin of Geb writes such a question before the call itself.
        project.library("groovy/ant/AntBuilder.java", "package groovy.ant; public class AntBuilder { }");
        project.library("geb/transform/implicitassertions/Runtime.java", """
                package geb.transform.implicitassertions;
                public class Runtime {
                    public static boolean isVoidMethod(Object target, String method, Object... args) { return false; } }""")
                .write("src/test/groovy/yes/Specs.groovy", """
                        package yes
                        class CommandSpec extends spock.lang.Specification {
                            def command
                            def "runs"() { expect: command.execute() } }
                        class AntSpec extends spock.lang.Specification {
                            private groovy.ant.AntBuilder ant
                            def "runs"() { expect: ant.exec(executable: 'java') } }
                        class AntJavaSpec extends spock.lang.Specification {
                            private groovy.ant.AntBuilder ant
                            def "runs"() { when: ant.java(classname: 'x'); then: true } }
                        class TextSpec extends spock.lang.Specification { def "runs"() { expect: 'ls'.execute() } }
                        class CastSpec extends spock.lang.Specification {
                            def sql
                            def "runs"() { expect: ((String) sql).execute() } }
                        class RuntimeSpec extends spock.lang.Specification {
                            def runtime
                            def "runs"() { expect: runtime.exec('ls') } }
                        class BothSpec extends spock.lang.Specification {
                            def js, runtime
                            def "runs"() { expect: js.exec('x'); runtime.exec('ls') } }
                        class DirectorySpec extends spock.lang.Specification {
                            def command, env, dir
                            def "runs"() { expect: command.execute(env, dir) } }
                        class WaitingForCommand { def run(runtime, a) {
                            geb.transform.implicitassertions.Runtime.isVoidMethod(runtime, 'exec', a) ?: runtime.exec(a) } }""")
                .write("src/test/groovy/no/Specs.groovy", """
                        package no
                        class BrowserSpec extends spock.lang.Specification {
                            def js
                            def "asks the page"() { when: def a = 1; then: js.exec('return 1') == a; js.exec('x', a) }
                            def "asserts"() { when: assert js.exec('x'); then: true } }
                        class DatabaseSpec extends spock.lang.Specification {
                            def sql
                            def "asks"() { expect: sql.execute('select 1'); !sql.execute('select ?', [1]) } }
                        class ServiceSpec extends spock.lang.Specification {
                            def "is called"() {
                                given: def service = Mock(Runnable)
                                when: service.run()
                                then: 1 * service.execute(_) >> 1; 0 * service.exec('x') } }
                        class WaitingForPage { def js; def run(a) {
                            geb.transform.implicitassertions.Runtime.isVoidMethod(js, 'exec', a) ?: js.exec(a) } }
                        class ManySpec extends spock.lang.Specification {
                            def service
                            def "passes much"() { expect: service.execute(1, 2, 3) } }""").compile();
        Set<String> expected = project.graph().classes().keySet().stream().filter(name -> name.startsWith("yes/"))
                .map(NodeIds::classNode).collect(Collectors.toCollection(TreeSet::new));
        Set<String> marked = ofKind(project.graph(), EdgeKinds.STARTS).stream().map(Edge::source)
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(expected, marked);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classesThatLookAtTheMembersOfTypesAreMarked(boolean classicCallSites) throws IOException {
        project.classicCallSites = classicCallSites;
        project.library("com/github/victools/jsonschema/generator/SchemaGenerator.java", """
                        package com.github.victools.jsonschema.generator;
                        public class SchemaGenerator { }""")
                .write("src/main/java/yes/Java.java", """
                        package yes;
                        class Fields { Object of(Class<?> type) { return type.getDeclaredFields(); } }
                        class Components { java.util.function.Function<Class<?>, Object> of = Class::getRecordComponents; }
                        class Permitted { Object of(Class<?> type) { return type.getPermittedSubclasses(); } }
                        class Beans { Object of(Class<?> type) throws Exception {
                            return java.beans.Introspector.getBeanInfo(type); } }
                        class Schemas { Object generator = new com.github.victools.jsonschema.generator.SchemaGenerator(); }""")
                .write("src/main/groovy/yes/Groovy.groovy", """
                        package yes
                        class DynamicCall { def of(type) { type.getDeclaredFields() } }
                        class DynamicProperty { def of(type) { type.declaredMethods } }
                        class PublicFields { def of(type) { type.getFields() } }
                        class PublicMethods { def of(type) { type?.getMethods() } }
                        class Pointer { def of(type) { type.&getDeclaredFields } }
                        class Reference { def of(type) { type::getMethods } }
                        class Spread { def of(types) { types*.getDeclaredFields() } }
                        class SpreadProperty { def of(types) { types*.declaredFields } }""")
                .write("src/main/java/no/Java.java", """
                        package no;
                        class Plain { String name(Class<?> type) { return type.getName(); } }
                        class Own { Object getDeclaredFields() { return null; } Object of() { return getDeclaredFields(); } }
                        enum Level { LOW, HIGH }
                        record Point(int x, int y) { }
                        sealed interface Shape permits Circle { }
                        final class Circle implements Shape { }""")
                .write("src/main/groovy/no/Groovy.groovy", """
                        package no
                        import groovy.transform.*
                        class Fields { def fields; def of(form) { form.fields.each { println it } } }
                        @Canonical @Sortable class Value { String name; int size }
                        @CompileStatic class Typed { def of(List<String> names) { names.collect { it.trim() } } }
                        enum Color { RED, GREEN }
                        trait Named { String name; def hello() { "hello " + name } }
                        class Person implements Named { }""")
                .compile();
        DependencyGraph graph = project.graph();
        Set<String> marked = ofKind(graph, EdgeKinds.INSPECTS).stream().map(Edge::source)
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> expected = graph.classes().keySet().stream().filter(name -> name.startsWith("yes/"))
                .map(NodeIds::classNode).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(expected, marked);
    }

    /** A class that is loaded by its name has no typed reference, but the name is a constant of the class. */
    @Test
    void classReaderThatIsNamedByAStringCounts() throws IOException {
        project.library("com/tngtech/archunit/core/importer/ClassFileImporter.java", """
                        package com.tngtech.archunit.core.importer;
                        public class ClassFileImporter { }""")
                .write("src/main/java/p/Main.java", "package p; public class Main { }")
                .write("src/test/java/p/ByNameTest.java", """
                        package p;
                        class ByNameTest {
                            Object importer() throws Exception {
                                return Class.forName("com.tngtech.archunit.core.importer.ClassFileImporter")
                                        .getConstructor().newInstance();
                            }
                        }""")
                .write("src/test/java/p/ByInternalNameTest.java", """
                        package p;
                        class ByInternalNameTest { String name = "org/objectweb/asm/ClassReader"; }""")
                .write("src/test/java/p/TextTest.java", """
                        package p;
                        class TextTest {
                            String text = "com.tngtech.archunit is a library";
                            String writer = "org.objectweb.asm.ClassWriter";
                        }""")
                .compile();
        assertEquals(Set.of(
                new Edge("class:p/ByNameTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS),
                new Edge("class:p/ByInternalNameTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS)),
                ofKind(project.graph(), EdgeKinds.SCANS));
    }

    @Test
    void resourcePatternsCountInTestSourcesOnly() throws IOException {
        project.library("org/springframework/core/io/support/PathMatchingResourcePatternResolver.java", """
                        package org.springframework.core.io.support;
                        public class PathMatchingResourcePatternResolver { public Object[] getResources(String p) { return null; } }""")
                .write("src/main/java/p/Mappers.java", """
                        package p;
                        class Mappers {
                            Object[] xml() throws Exception {
                                return new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                                        .getResources("classpath:mapper/*.xml");
                            }
                        }""")
                .write("src/test/java/p/NamesTest.java", """
                        package p;
                        class NamesTest {
                            Object[] all() throws Exception {
                                return new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                                        .getResources("classpath*:p/**/*.class");
                            }
                        }""")
                .write("src/test/java/p/Uses.java", """
                        package p;
                        import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
                        class Properties {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.properties"); }
                        }
                        class Everything {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:p/**"); }
                        }
                        class Url {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("file:/p/A.class#a.xml"); }
                        }
                        class Variable {
                            Object[] all(String pattern) throws Exception { return new PathMatchingResourcePatternResolver().getResources(pattern); }
                        }
                        class Both {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.xml"); }
                            Object[] more() throws Exception { return new PathMatchingResourcePatternResolver().getResources("p/*.class"); }
                        }
                        class Handed {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.xml"); }
                            Object resolver() { return new PathMatchingResourcePatternResolver(); }
                        }
                        @interface With { Class<?> value(); }
                        @With(PathMatchingResourcePatternResolver.class)
                        class Annotated {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.xml"); }
                        }
                        class Named {
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.xml"); }
                            Object other() throws Exception {
                                return Class.forName("org.springframework.core.io.support.PathMatchingResourcePatternResolver"); }
                        }
                        class Typed {
                            java.util.List<PathMatchingResourcePatternResolver> list;
                            Object[] all() throws Exception { return new PathMatchingResourcePatternResolver().getResources("classpath*:a.xml"); }
                        }""")
                .write("src/test/groovy/p/Pages.groovy", """
                        package p
                        import org.springframework.core.io.support.PathMatchingResourcePatternResolver
                        @groovy.transform.CompileStatic
                        class Pages { int all() { int n = 0
                            for (Object page : new PathMatchingResourcePatternResolver().getResources('classpath*:gsp/views.properties')) { n++ }
                            n } }""")
                .compile();
        assertEquals(Stream.of("NamesTest", "Everything", "Url", "Variable", "Both", "Handed", "Annotated", "Named", "Typed")
                .map(name -> new Edge("class:p/" + name, NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS))
                .collect(Collectors.toSet()), ofKind(project.graph(), EdgeKinds.SCANS));
    }

    @Test
    void annotatedPackageReachesItsClasses() throws IOException {
        project.write("src/main/java/p/package-info.java", "@Deprecated package p;")
                .write("src/main/java/p/A.java", "package p; class A { }").compile();
        assertTrue(affectedBy(project.graph(), "p/package-info").contains("class:p/A"));
    }

    @Test
    void moduleDescriptorsHaveNoSuperclass() throws IOException {
        String path = "src/main/java/module-info.java";
        project.write("src/main/java/p/Service.java", "package p; public class Service { }")
                .write(path, "module sample { exports p; }");
        ClassInfo before = project.compile().graph().classes().get("module-info");
        assertEquals(path, before.sourceFile());
        assertEquals(Set.of(), before.supertypes());
        assertEquals(before, project.write(path, "/** Same. */ module sample { exports p; }").compile().graph()
                .classes().get("module-info"));
        for (String changed : List.of("module sample { }", "open module sample { exports p; }",
                "module sample { exports p; opens p; }", "module sample { exports p; requires java.sql; }",
                "module sample { exports p; uses p.Service; }", "@Deprecated module sample { exports p; }",
                "module sample { exports p; provides p.Service with p.Service; }")) {
            ClassInfo after = project.write(path, changed).compile().graph().classes().get("module-info");
            assertNotEquals(before.shapeDigest(), after.shapeDigest(), changed);
        }
        assertTrue(affectedBy(project.graph(), "p/Service").contains("class:module-info"));
    }

    @Test
    void rootOfTheClassHierarchyHasNoSuperclass() throws IOException {
        generate("java/lang/Object", null, "Object.java");
        assertEquals(Set.of(), project.graph().classes().get("java/lang/Object").supertypes());
    }

    @Test
    void classesMapToTheirSourceFiles() throws IOException {
        project.write("src/main/java/p/A.java", """
                        package p;
                        class A { class Inner { } Object o = new Object() { }; }
                        class Second { }
                        """)
                .write("src/main/groovy/flat/B.groovy", """
                        #!/usr/bin/env groovy
                        /* package wrong */ // package wrong
                        @Deprecated
                        package p.deep
                        class B { def c = { { -> 1 } } }
                        trait T { int x = 1; def hi() { x } }
                        """)
                .write("src/main/groovy/p/B.groovy", "package p\nclass B { }")
                .compile();
        // No Kotlin compiler here: the class file is generated, the source only needs a package statement.
        project.write("src/main/java/files.kt", """
                @file:JvmName("Tools (\\")")
                /* outer /* nested */ package wrong */
                package `p`.tools
                """);
        generate("p/tools/Tools", "java/lang/Object", "files.kt");
        generate("p/tools/Generated", "java/lang/Object", "Unknown.java");
        DependencyGraph graph = project.graph();
        graph.classes().forEach((name, info) -> {
            String expected = switch (name) {
                case "p/A", "p/A$Inner", "p/A$1", "p/Second" -> "src/main/java/p/A.java";
                case "p/B" -> "src/main/groovy/p/B.groovy";
                case "p/tools/Tools" -> "src/main/java/files.kt";
                case "p/tools/Generated" -> null;
                default -> "src/main/groovy/flat/B.groovy";
            };
            assertEquals(expected, info.sourceFile(), name);
        });
        assertTrue(graph.classes().size() > 10, "closures and trait helpers: " + graph.classes().keySet());
    }

    @Test
    void ambiguousSourceIsUnknown() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { }").compile();
        project.write("src/main/groovy/copy/A.java", "package p; class A { }");
        assertNull(project.graph().classes().get("p/A").sourceFile());
    }

    @Test
    void corruptClassFilesAreErrors() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { int x() { return 1; } }").compile();
        Path file = project.classes("java", "main").resolve("p/A.class");
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length / 2));
        assertThrows(IOException.class, project::graph);
        Files.write(file, new byte[0]);
        assertThrows(IOException.class, project::graph);
        Files.delete(file);
        Files.write(project.classes("java", "main").resolve("p/B.class"), bytes);
        assertThrows(IOException.class, project::graph);
    }

    @Test
    void differentClassesWithOneNameAreAnError() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { }")
                .write("src/test/java/p/A.java", "package p; class A { }").compile();
        assertEquals("src/main/java/p/A.java", project.graph().classes().get("p/A").sourceFile());
        project.write("src/test/java/p/A.java", "package p; class A { int changed; }").compile();
        assertCollision("main", "test", "p/A");
    }

    @Test
    void infoClassesOfAllSourceSetsAreOneNode() throws IOException {
        project.library("lib/Marked.java", "package lib; public @interface Marked { }")
                .library("lib/Unmarked.java", "package lib; public @interface Unmarked { }");
        String main = "src/main/java/p/package-info.java";
        String test = "src/test/java/p/package-info.java";
        String other = "src/integrationTest/java/p/package-info.java";
        project.write(main, "@lib.Marked package p;").write(test, "@lib.Unmarked package p;")
                .write(other, "@Deprecated package p;")
                .write("src/main/java/p/A.java", "package p; class A { }");
        DependencyGraph graph = project.compile().graph();
        ClassInfo info = graph.classes().get("p/package-info");
        assertEquals(Set.of("lib/Marked", "lib/Unmarked", "java/lang/Deprecated"), info.annotations());
        assertFalse(info.testClass());
        assertEquals(Set.of(main, test, other), sources(graph, "p/package-info"));
        assertTrue(affectedBy(graph, "p/package-info").contains("class:p/A"));
        assertEquals(Set.of(), graph.tests().get(":integrationTest"));

        for (String path : List.of(main, test, other)) {
            String source = Files.readString(project.root.resolve(path));
            assertEquals(info, project.write(path, "/** Same. */ " + source).compile().graph().classes()
                    .get("p/package-info"), path);
            assertNotEquals(info.shapeDigest(), project.write(path, source.replace("package",
                    path.equals(other) ? "@lib.Marked package" : "@Deprecated package")).compile().graph().classes()
                    .get("p/package-info").shapeDigest(), path);
            project.write(path, source);
        }
        project.write(main, "@lib.Unmarked package p;").write(test, "@lib.Marked package p;");
        assertNotEquals(info.shapeDigest(), project.compile().graph().classes().get("p/package-info").shapeDigest());
    }

    @Test
    void testSourceSetCanHaveItsOwnModule() throws IOException {
        String test = "src/test/java/module-info.java";
        project.write("src/main/java/p/Service.java", "package p; public class Service { }")
                .write("src/main/java/module-info.java", "module sample { exports p; }")
                .write(test, "module other { }").compile();
        DependencyGraph graph = project.graph();
        assertEquals(Set.of("src/main/java/module-info.java", test), sources(graph, "module-info"));
        assertNotEquals(graph.classes().get("module-info").shapeDigest(), project.write(test, "open module other { }")
                .compile().graph().classes().get("module-info").shapeDigest());
    }

    @Test
    void equalInfoClassesCountOncePerSourceSet() throws IOException {
        String main = "src/main/java/p/package-info.java";
        project.write(main, "@Deprecated package p;");
        ClassInfo one = project.compile().graph().classes().get("p/package-info");
        project.write("src/test/java/p/package-info.java", "@Deprecated package p;");
        ClassInfo both = project.compile().graph().classes().get("p/package-info");
        assertNotEquals(one.shapeDigest(), both.shapeDigest());
    }

    private static Set<String> sources(DependencyGraph graph, String name) {
        Set<String> result = graph.edges().stream()
                .filter(edge -> edge.kind().equals(EdgeKinds.SOURCE) && edge.source().equals("class:" + name))
                .map(edge -> edge.target().substring("file:".length())).collect(Collectors.toSet());
        result.add(graph.classes().get(name).sourceFile());
        return result;
    }

    @Test
    void equalClassesInSeveralTestSourceSetsAreOne() throws IOException {
        String source = "package p; class ATest { @org.junit.jupiter.api.Test void t() { } }";
        project.write("src/test/java/p/ATest.java", source).write("src/integrationTest/java/p/ATest.java", source);
        DependencyGraph graph = project.compile().graph();
        assertEquals(Map.of(":test", Set.of("p.ATest"), ":integrationTest", Set.of("p.ATest")), graph.tests());
        project.write("src/integrationTest/java/p/ATest.java", source.replace("t()", "other()")).compile();
        assertCollision("test", "integrationTest", "p/ATest");
    }

    private void assertCollision(String first, String second, String name) {
        String message = assertThrows(IOException.class, project::graph).getMessage();
        for (String set : List.of(first, second)) {
            assertTrue(message.contains(project.classes("java", set).resolve(name + ".class").toString()), message);
        }
    }

    @Test
    void orderOfDirectoriesDoesNotMatter() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { p.B b; }")
                .write("src/main/java/p/B.java", "package p; class B { }")
                .write("src/main/groovy/p/C.groovy", "package p\nclass C { A a; def x = { new B() } }")
                .write("src/test/java/p/ATest.java", "package p; class ATest { @org.junit.jupiter.api.Test void t() { } }")
                .compile();
        ProjectLayout layout = project.layout();
        ProjectLayout reversed = new ProjectLayout(layout.repoRoot(), layout.projectDir(),
                layout.mainClassDirs().reversed(),
                new TreeMap<>(Map.of(":test", layout.testClassDirs().get(":test").reversed())),
                layout.mainSourceDirs().reversed(), layout.testSourceDirs().reversed(), List.of(), List.of(),
                new TreeSet<>());
        String json = GraphJson.write(GraphBuilder.build(layout, "c", List.of()));
        assertEquals(json, GraphJson.write(GraphBuilder.build(reversed, "c", List.of())));
        assertEquals(json, GraphJson.write(GraphJson.parse(json)));
    }

    @Test
    void contributorsSeeTheScannedBytesEvenIfTheFileIsReplaced() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { }").compile();
        project.adapters.add("example");
        Path file = project.classes("java", "main").resolve("p/A.class");
        byte[] scanned = Files.readAllBytes(file);
        project.graph(contributor("example", (context, sink) -> {
            Files.write(file, new byte[scanned.length]);
            byte[] first = context.classBytes("p/A");
            assertArrayEquals(scanned, first);
            first[0] = 0;
            assertArrayEquals(scanned, context.classBytes("p/A"));
        }));
    }

    @Test
    void classesBeyondTheBudgetMustMatchTheScannedFileOnEveryRead() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { }").compile();
        Path file = project.classes("java", "main").resolve("p/A.class");
        byte[] bytes = Files.readAllBytes(file);
        ScannedClass.Budget budget = new ScannedClass.Budget(bytes.length);
        ScannedClass cached = ScannedClass.read(file, budget);
        ScannedClass uncached = ScannedClass.read(file, budget);
        assertArrayEquals(bytes, uncached.classBytes());
        Files.write(file, new byte[bytes.length]);
        assertArrayEquals(bytes, cached.classBytes());
        assertTrue(assertThrows(IOException.class, uncached::classBytes).getMessage().contains(file.toString()));
    }

    @Test
    void contributorsRunOnlyForEnabledAdapters() throws IOException {
        project.write("src/main/java/p/A.java", "package p; class A { }").compile();
        project.adapters.add("spring-boot");
        DependencyGraph graph = project.graph(contributor("spring-boot", (context, sink) -> {
            assertArrayEquals(Files.readAllBytes(project.classes("java", "main").resolve("p/A.class")),
                    context.classBytes("p/A"));
            String file = context.relativize(directory.resolve("views/a.html"));
            sink.file(file);
            sink.edge(NodeIds.classNode("p/A"), NodeIds.fileNode(file), "view");
            sink.edge(NodeIds.classNode("lib/Library"), NodeIds.fileNode(file), "view");
            sink.unanalyzable("views/b.html", "second");
            sink.unanalyzable("views/b.html", "first");
            sink.unknownUsers("views/c.html", "nobody names it");
        }), contributor("grails", (context, sink) -> {
            throw new AssertionError("not enabled");
        }));
        assertEquals(Set.of("views/a.html"), graph.declaredFiles());
        assertEquals(Map.of("views/b.html", "first; second"), graph.unanalyzableFiles());
        assertEquals(Map.of("views/c.html", "nobody names it"), graph.unknownUsers());
        assertEquals(Set.of(new Edge("class:p/A", "file:views/a.html", "view")), graph.edges());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/a", "a\\b", "../a", "./a", "a//b", "", "C:/a"})
    void contributorPathsMustBeCanonical(String path) {
        project.adapters.add("x");
        assertThrows(IllegalArgumentException.class,
                () -> project.graph(contributor("x", (context, sink) -> sink.file(path))));
        assertThrows(IllegalArgumentException.class,
                () -> project.graph(contributor("x", (context, sink) -> sink.edge("route:r", "file:" + path, "k"))));
    }

    @Test
    void thousandsOfClassesTakeSeconds() throws IOException {
        int count = 4000;
        for (int i = 0; i < count; i++) {
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V21, 0, "q/C" + i, null, i % 10 == 0 ? "java/lang/Object" : "q/C" + (i / 10 * 10), null);
            for (int j = 1; j <= 20; j++) {
                writer.visitField(0, "f" + j, "Lq/C" + (i * 31 + j * 7) % count + ";", null, null).visitEnd();
            }
            writer.visitEnd();
            Path file = project.classes("java", "main").resolve("q/C" + i + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, writer.toByteArray());
        }
        assertTimeout(Duration.ofSeconds(30), () -> {
            DependencyGraph graph = GraphJson.parse(GraphJson.write(project.graph()));
            assertEquals(count, graph.classes().size());
            assertTrue(affectedBy(graph, "q/C1").size() > 1000);
        });
    }

    private interface Contribution {
        void contribute(GraphContext context, GraphSink sink) throws IOException;
    }

    private static GraphContributor contributor(String adapter, Contribution contribution) {
        return new GraphContributor() {
            @Override
            public String adapter() {
                return adapter;
            }

            @Override
            public void contribute(GraphContext context, GraphSink sink) throws IOException {
                contribution.contribute(context, sink);
            }
        };
    }

    private void generate(String name, String superName, String sourceFile) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superName, null);
        writer.visitSource(sourceFile, null);
        writer.visitEnd();
        Path file = project.classes("java", "main").resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    private static Set<Edge> ofKind(DependencyGraph graph, String kind) {
        return graph.edges().stream().filter(edge -> edge.kind().equals(kind)).collect(Collectors.toSet());
    }
}
