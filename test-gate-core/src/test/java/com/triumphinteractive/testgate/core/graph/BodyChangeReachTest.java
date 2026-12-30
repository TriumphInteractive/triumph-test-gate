package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.ChangedFile;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.LibraryAnnotations;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** From compiled classes to the selection for a change of method bodies, with a recording that each test states. */
class BodyChangeReachTest {

    @TempDir
    Path temp;

    private TestProject project;
    private DependencyGraph base;
    private final SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
    private final SortedSet<String> initialized = new TreeSet<>();
    private final SortedMap<String, SortedSet<String>> bootMethods = new TreeMap<>();
    private final SortedSet<String> contextTests = new TreeSet<>();
    private BodyChanges bodyChanges = BodyChanges.RECORDED;

    @BeforeEach
    void createProject() {
        project = new TestProject(temp);
    }

    private void ran(String test, String... classes) {
        coverage.put(test, new TreeSet<>(Set.of(classes)));
    }

    private Selection select(String changed) throws Exception {
        return select(changed, Status.MODIFIED);
    }

    private Selection select(String changed, Status status) throws Exception {
        SortedMap<String, TestCounts> counts = new TreeMap<>();
        coverage.keySet().forEach(test -> counts.put(test, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>())));
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), bootMethods, initialized, coverage,
                contextTests, new TreeMap<>(Map.of(":test", counts)), new TreeMap<>());
        // The format of the graph has to keep what the rule needs.
        Selection selection = ImpactSelector.select(new SelectionInput(baseline, GraphJson.parse(GraphJson.write(base)),
                GraphJson.parse(GraphJson.write(project.graph())), List.of(), new TreeMap<>(), "b",
                new WorkingTree("h", true, List.of(new ChangedFile(changed, status)), new TreeMap<>()),
                new TreeMap<>(), true, new SelectionPolicy(List.of(), List.of(), true, bodyChanges, new TreeSet<>(),
                        new TreeMap<>(), path -> false, path -> false, path -> false),
                null, false, false, LibraryAnnotations.none()));
        assertEquals(List.of(), selection.escalations());
        return selection;
    }

    private Set<String> selected(String changed) throws Exception {
        return select(changed).selectedTests().get(":test");
    }

    /** The command runs in a JVM of its own, so only the other test has the changed class in its recording. */
    @Test
    void testThatStartsAProcessFollowsTheGraph() throws Exception {
        String formatter = "src/main/java/p/Formatter.java";
        String source = "package p; public class Formatter { static String format(String s) { return s; } }";
        project.write(formatter, source)
                .write("src/main/java/p/Cli.java", """
                        package p;
                        public class Cli {
                            public static void main(String[] args) { System.out.println(Formatter.format(args[0])); }
                        }""")
                .write("src/test/java/p/Processes.java", """
                        package p;
                        class Processes {
                            static Object run(Class<?> main, String argument) throws Exception {
                                return new ProcessBuilder("java", main.getName(), argument).start();
                            }
                            static class Pure { static String join(String a) { return a; } }
                        }""")
                .write("src/test/java/p/Tests.java", """
                        package p;
                        import org.junit.jupiter.api.Test;
                        class CliTest { @Test void test() throws Exception { Processes.run(Cli.class, "12"); } }
                        class FormatterTest { @Test void test() { Formatter.format("12"); } }
                        /** Connected with the formatter and with the class that starts processes, and ran neither. */
                        class NameTest {
                            Class<?> main = Cli.class;
                            @Test void test() throws Exception { if (main == null) { Processes.run(main, "12"); } }
                        }
                        abstract class Launching {
                            Object launch(Class<?> main) throws Exception { return Runtime.getRuntime().exec(main.getName()); }
                        }
                        class InheritingTest extends Launching {
                            @Test void test() throws Exception { launch(Cli.class); }
                        }""").compile();
        base = project.graph();
        ran("p.CliTest", "p/CliTest", "p/Processes");
        ran("p.FormatterTest", "p/FormatterTest", "p/Formatter");
        ran("p.NameTest", "p/NameTest", "p/Processes$Pure");
        ran("p.InheritingTest", "p/InheritingTest");
        project.write(formatter, source.replace("return s", "return s.trim()")).compile();

        Selection selection = select(formatter);
        assertEquals(Set.of("p.CliTest", "p.FormatterTest", "p.InheritingTest"), selection.selectedTests().get(":test"));
        assertEquals("It depends on class:p/Formatter, which changed. It uses p.Processes, which can start another "
                + "process, and the recording does not show what runs there, so every connection counts.",
                selection.testReasons().get("p.CliTest").message());
        bodyChanges = BodyChanges.GRAPH;
        assertEquals(coverage.keySet(), selected(formatter));
    }

    /** Groovy numbers closures through the class, so the closures after a new one get other names. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newClosureIsAChangeOfABody(boolean classicCallSites) throws Exception {
        project.classicCallSites = classicCallSites;
        String unit = "src/main/groovy/p/Unit.groovy";
        String source = """
                package p
                class Unit {
                    def one(list) { list.collect { it + 1 } }
                    def two(list, int limit) { list.each { a, b -> println(limit) }; list.any { it > 2 } }
                }""";
        String edited = source.replace("{ list.each", "{ list = list.findAll { it != 5 }; list.each");
        project.write(unit, source)
                .write("src/main/groovy/p/Caller.groovy", "package p; class Caller { Unit unit; def call() { unit?.one([]) } }")
                .write("src/test/java/p/Tests.java", """
                        package p;
                        import org.junit.jupiter.api.Test;
                        class UnitTest { @Test void test() { new Unit().one(null); } }
                        class CallerTest { @Test void test() { new Caller().call(); } }""").compile();
        base = project.graph();
        ran("p.UnitTest", "p/UnitTest", "p/Unit", "p/Unit$_one_closure1", "p/Unit$_two_closure2", "p/Unit$_two_closure3");
        ran("p.CallerTest", "p/CallerTest", "p/Caller");
        for (String name : coverage.get("p.UnitTest")) {
            if (base.classes().get(name).methodDigests().containsKey("<clinit>()V")) {
                initialized.add(name);
            }
        }
        project.write(unit, edited).compile();
        DependencyGraph head = project.graph();
        assertEquals(base.classes().get("p/Unit").shapeDigest(), head.classes().get("p/Unit").shapeDigest());
        assertNotEquals(base.classes().get("p/Unit$_two_closure2").shapeDigest(),
                head.classes().get("p/Unit$_two_closure2").shapeDigest());
        assertEquals(Set.of("p.UnitTest"), selected(unit));

        // The other way round, a closure is gone.
        base = head;
        Files.delete(project.classes("groovy", "main").resolve("p/Unit$_two_closure4.class"));
        project.write(unit, source).compile();
        ran("p.UnitTest", "p/UnitTest", "p/Unit", "p/Unit$_two_closure4");
        if (base.classes().get("p/Unit$_two_closure4").methodDigests().containsKey("<clinit>()V")) {
            initialized.add("p/Unit$_two_closure4");
        }
        assertEquals(Set.of("p.UnitTest"), selected(unit));
        bodyChanges = BodyChanges.GRAPH;
        assertEquals(coverage.keySet(), selected(unit));
    }

    /**
     * A new method is more than a change of a body. ReaderTest gets a value that the initializer of an enum computed, and
     * LabelTest calls a method that Card inherits now. No class of the edited file ran for them. FarTest is only connected.
     */
    @Test
    void changeOfTheShapeReachesTheTestsThatRanWhatDependsOnIt() throws Exception {
        String rules = "src/main/java/p/Rules.java";
        String source = "package p; public class Rules { static int base() { return 1; } }";
        project.write(rules, source)
                .write("src/main/java/p/Level.java",
                        "package p; public enum Level { LOW; public final int value = Rules.base(); }")
                .write("src/main/java/p/Reader.java",
                        "package p; public class Reader { public int low() { return Level.LOW.value; } }")
                .write("src/main/java/p/Card.java", "package p; public class Card extends Rules { }")
                .write("src/main/java/p/Label.java",
                        "package p; public class Label { static String of(Card card) { return card.toString(); } }")
                .write("src/main/java/p/Far.java",
                        "package p; public class Far { Reader reader; int low() { return reader == null ? 0 : reader.low(); } }")
                .write("src/test/java/p/Tests.java", """
                        package p;
                        import org.junit.jupiter.api.Test;
                        class LevelTest { @Test void test() { Level.LOW.name(); } }
                        class ReaderTest { @Test void test() { new Reader().low(); } }
                        class LabelTest { @Test void test() { Label.of(null); } }
                        class FarTest { @Test void test() { new Far().low(); } }""").compile();
        base = project.graph();
        initialized.add("p/Level");
        ran("p.LevelTest", "p/LevelTest", "p/Level", "p/Rules");
        ran("p.ReaderTest", "p/ReaderTest", "p/Reader");
        ran("p.LabelTest", "p/LabelTest", "p/Label");
        ran("p.FarTest", "p/FarTest", "p/Far");
        project.write(rules, source.replace("{ static", "{ @Override public String toString() { return \"\"; } static"))
                .compile();
        assertEquals(Set.of("p.LevelTest", "p.ReaderTest", "p.LabelTest"), selected(rules));
        bodyChanges = BodyChanges.GRAPH;
        assertEquals(coverage.keySet(), selected(rules));
    }

    private void project(String... sources) throws Exception {
        for (int i = 0; i < sources.length; i += 2) {
            project.write("src/main/java/p/" + sources[i] + ".java", "package p; " + sources[i + 1]);
        }
    }

    private void tests(String source) throws Exception {
        project.write("src/test/java/p/Tests.java", "package p;\nimport org.junit.jupiter.api.Test;\n" + source).compile();
        base = project.graph();
    }

    private Set<String> afterEdit(String type, String source) throws Exception {
        project(type, source);
        project.compile();
        return selected("src/main/java/p/" + type + ".java");
    }

    /** The result of BTest changes. Only a static method of Leaf ran, and Mid never did. */
    @Test
    void newDefaultMethodReachesObjectsBelowAnInterfaceThatRan() throws Exception {
        project("Root", "public interface Root { default int price() { return 1; } }",
                "Mid", "public interface Mid extends Root { }",
                "Leaf", "public interface Leaf extends Mid { static void warm() { } }",
                "Item", "public final class Item implements Leaf { }",
                "Caller", "public class Caller { public static int value() { return new Item().price(); } }");
        tests("""
                class ATest { @Test void test() { Leaf.warm(); } }
                class BTest { @Test void test() { Caller.value(); } }""");
        ran("p.ATest", "p/ATest", "p/Leaf");
        ran("p.BTest", "p/BTest", "p/Caller", "p/Item", "p/Root");
        assertEquals(Set.of("p.ATest", "p.BTest"), afterEdit("Mid",
                "public interface Mid extends Root { default int price() { return 2; } }"));
    }

    /** The call names Child, and a static method of a superclass runs without it. */
    @Test
    void newStaticMethodReachesCallersThatNameASubclassThatRan() throws Exception {
        project("Original", "public class Original { static int code() { return 10; } }",
                "Parent", "public class Parent extends Original { }", "Child", "public class Child extends Parent { }",
                "Reader", "public class Reader { static int read() { return Child.code(); } }");
        tests("""
                class ATest { @Test void test() { new Child(); } }
                class BTest { @Test void test() { Reader.read(); } }""");
        ran("p.ATest", "p/ATest", "p/Child", "p/Parent", "p/Original");
        ran("p.BTest", "p/BTest", "p/Reader", "p/Original");
        assertEquals(Set.of("p.ATest", "p.BTest"), afterEdit("Parent",
                "public class Parent extends Original { static int code() { return 20; } }"));
    }

    /** BTest looks at the types of the components and runs none of the records. */
    @Test
    void newComponentReachesTestsThatInspectARecordAroundIt() throws Exception {
        project("Address", "public record Address(String street) { }", "Order", "public record Order(Address address) { }",
                "Envelope", "public record Envelope(Order order) { }",
                "Schema", "public class Schema { static Object of(Class<?> type) { return type.getRecordComponents(); } }");
        tests("""
                class ATest { @Test void test() { new Order(null); } }
                class BTest { Class<?> type = Envelope.class; @Test void test() { } }""");
        ran("p.ATest", "p/ATest", "p/Order");
        ran("p.BTest", "p/BTest");
        assertEquals(Set.of("p.ATest", "p.BTest"),
                afterEdit("Address", "public record Address(String street, String postalCode) { }"));
    }

    /** With ordinary classes, the walk ends at Order. A test that inspects types itself or through what it ran goes on. */
    @Test
    void newFieldReachesTestsThatInspectTypes() throws Exception {
        project("Address", "public class Address { String street; }", "Order", "public class Order { Address address; }",
                "Envelope", "public class Envelope { Order order; }",
                "Schema", "public class Schema { static Object of(Class<?> type) { return type.getDeclaredFields(); } }");
        tests("""
                class ATest { @Test void test() { new Order(); } }
                class OwnTest { @Test void test() { Envelope.class.getDeclaredFields(); } }
                class HelperTest { Object of(Class<?> type) { return Schema.of(type); }
                    @Test void test() { of(Envelope.class); } }
                class NameTest { Class<?> type = Envelope.class; @Test void test() { } }""");
        ran("p.ATest", "p/ATest", "p/Order");
        ran("p.OwnTest", "p/OwnTest");
        ran("p.HelperTest", "p/HelperTest", "p/Schema");
        ran("p.NameTest", "p/NameTest");
        assertEquals(Set.of("p.ATest", "p.OwnTest", "p.HelperTest"),
                afterEdit("Address", "public class Address { String street; String postalCode; }"));
        assertEquals("It depends on class:p/Address, which changed. It uses p.Schema, which can look at the members of "
                + "types without running them, so every connection counts.",
                select("src/main/java/p/Address.java").testReasons().get("p.HelperTest").message());
    }

    /** The compiler adds a method for the lambda, and the assertion of OwnTest counts it. The shape stays the same. */
    @Test
    void newLambdaReachesTestsThatInspectTypes() throws Exception {
        String source = "public class Child { String format(String s) { return s.trim(); } int size(String s) { return 1; } }";
        project("Child", source, "Marker", "public class Marker { public Child child; }",
                "Counts", """
                        public class Counts { static int of() {
                            return Marker.class.getDeclaredFields()[0].getType().getDeclaredMethods().length; } }""");
        tests("""
                class UseTest { @Test void test() { new Marker(); } }
                class ChildTest { @Test void test() { new Child(); } }
                class CountTest { @Test void test() { Counts.of(); } }
                class NameTest { Class<?> type = Marker.class; @Test void test() { } }""");
        ran("p.UseTest", "p/UseTest", "p/Marker");
        ran("p.CountTest", "p/CountTest", "p/Counts");
        ran("p.NameTest", "p/NameTest");
        String edited = source.replace("return s.trim()", "return s.lines().map(line -> line.trim()).findFirst().get()");
        assertEquals(Set.of("p.UseTest", "p.CountTest", "p.NameTest"), afterEdit("Child", edited));
        // Also if the recording decides about the class.
        ran("p.ChildTest", "p/ChildTest", "p/Child");
        assertEquals(Set.of("p.ChildTest", "p.CountTest"), afterEdit("Child", edited));
        // The method of the lambda has the same name in both, but only the first one is static.
        base = project.graph();
        assertEquals(Set.of("p.ChildTest", "p.CountTest"),
                afterEdit("Child", edited.replace("line.trim()", "line.trim() + size(line)")));
    }

    /** A closure is a class of its own in the nest of the class around it. */
    @Test
    void newClosureReachesTestsThatInspectTypes() throws Exception {
        String unit = "src/main/groovy/p/Unit.groovy";
        project.write(unit, "package p; class Unit { def one() { [1] } }")
                .write("src/main/groovy/p/User.groovy", "package p; class User { public Unit unit }")
                .write("src/test/java/q/CountTest.java", """
                        package q;
                        class CountTest { @org.junit.jupiter.api.Test void test() throws Exception {
                            Class<?> unit = p.User.class.getField("unit").getType();
                            for (Class<?> type : unit.getNestMembers()) { type.getDeclaredMethods(); } } }""");
        tests("class UnitTest { @Test void test() { new Unit(); } }");
        ran("p.UnitTest", "p/UnitTest", "p/Unit");
        ran("q.CountTest", "q/CountTest");
        project.write(unit, "package p; class Unit { def one() { [1].collect { it + 1 } } }").compile();
        assertEquals(coverage.keySet(), selected(unit));
    }

    /**
     * A post processor that looks for annotated methods runs in every test with a context. The members of Unit stay the
     * same, and a new closure is no member. NestedTest could see the closure without running Unit.
     */
    @Test
    void reflectionSeesNothingNewIfTheMembersAreTheSame() throws Exception {
        String unit = "src/main/groovy/p/Unit.groovy";
        project.write(unit, "package p; class Unit { def one() { [1] } }")
                .write("src/main/groovy/p/User.groovy", "package p; class User { public Unit unit }")
                .write("src/main/groovy/p/Processor.groovy", """
                        package p; class Processor {
                            static int of() { User.getField('unit').type.getMethods().length } }""")
                .write("src/main/java/p/Nested.java", """
                        package p; public class Nested { public static int of(Class<?> type) {
                            return type.getNestMembers().length; } }""");
        tests("""
                class UnitTest { @Test void test() { new Unit(); } }
                class ContextTest { @Test void test() { Processor.of(); } }
                class NestedTest { @Test void test() { Nested.of(User.class); Processor.of(); } }""");
        ran("p.UnitTest", "p/UnitTest", "p/Unit");
        ran("p.ContextTest", "p/ContextTest", "p/Processor");
        ran("p.NestedTest", "p/NestedTest", "p/Nested", "p/Processor");
        project.write(unit, "package p; class Unit { def one() { [2] } }").compile();
        assertEquals(Set.of("p.UnitTest"), selected(unit));
        project.write(unit, "package p; class Unit { def one() { two() }; private two() { [2] } }").compile();
        assertEquals(coverage.keySet(), selected(unit));
        project.write(unit, "package p; class Unit { def one() { [1].collect { it + 1 } } }").compile();
        assertEquals(Set.of("p.UnitTest", "p.NestedTest"), selected(unit));
    }

    /** ContextTest gets the class of the closure from the annotation, without running Unit or listing nested classes. */
    @Test
    void reflectionSeesTheMembersOfAClosureInAnAnnotation() throws Exception {
        String unit = "src/main/groovy/p/Unit.groovy";
        String code = "package p; @Rule({ String s -> true }) class Unit { def one() { [1] } }";
        project.write(unit, code)
                .write("src/main/java/p/Rule.java", "package p; @java.lang.annotation.Retention("
                        + "java.lang.annotation.RetentionPolicy.RUNTIME) public @interface Rule { Class<?> value(); }")
                .write("src/main/groovy/p/Processor.groovy", """
                        package p; class Processor { static int of() {
                            return Unit.class.getAnnotation(Rule.class).value().getDeclaredMethods().length; } }""");
        tests("""
                class UnitTest { @Test void test() { new Unit(); } }
                class ContextTest { @Test void test() { Processor.of(); } }""");
        ran("p.UnitTest", "p/UnitTest", "p/Unit");
        ran("p.ContextTest", "p/ContextTest", "p/Processor");
        project.write(unit, code.replace("[1]", "[2]")).compile();
        assertEquals(Set.of("p.UnitTest"), selected(unit));
        project.write(unit, code.replace("String s", "Integer s")).compile();
        assertEquals(coverage.keySet(), selected(unit));
    }

    /** Mid belongs to the unit of the changed class and inherits from it, and the class below it is in another file. */
    @Test
    void newStaticMethodReachesCallersThroughANestedSubclass() throws Exception {
        project("Original", "public class Original { public static int code() { return 1; } }",
                "Base", "public class Base extends Original { public static class Mid extends Base { } }",
                "Marker", "public class Marker extends Base.Mid { }",
                "Policy", "public class Policy { static int count() { return Marker.code(); } }");
        tests("""
                class UseTest { @Test void test() { new Marker(); } }
                class CheckTest { @Test void test() { Policy.count(); } }""");
        ran("p.UseTest", "p/UseTest", "p/Marker", "p/Base$Mid", "p/Base", "p/Original");
        ran("p.CheckTest", "p/CheckTest", "p/Policy", "p/Original");
        assertEquals(coverage.keySet(), afterEdit("Base", "public class Base extends Original { "
                + "public static int code() { return 2; } public static class Mid extends Base { } }"));
    }

    /** The changed annotation is on Marker, and CheckTest names only the class in it. */
    @Test
    void changedAnnotationTypeReachesReadersThroughNestedClassesOfItsCarriers() throws Exception {
        String flag = "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) "
                + "public @interface Flag { String value() default \"1\"; }";
        project("Flag", flag, "Marker", "@Flag public class Marker { public static class Inner { } }",
                "Policy", """
                        public class Policy { static String read() {
                            return Marker.Inner.class.getEnclosingClass().getAnnotations()[0].toString(); } }""");
        tests("""
                class UseTest { @Test void test() { new Marker.Inner(); } }
                class CheckTest { @Test void test() { Policy.read(); } }""");
        ran("p.UseTest", "p/UseTest", "p/Marker$Inner");
        ran("p.CheckTest", "p/CheckTest", "p/Policy");
        assertEquals(coverage.keySet(), afterEdit("Flag", flag.replace("1", "2")));
    }

    /** CheckTest reads the annotation of the package through a class that it does not run. */
    @Test
    void changedAnnotationOfAPackageReachesReadersThroughItsClasses() throws Exception {
        project("Marker", "public class Marker { }");
        project.write("src/main/java/p/package-info.java", "@Deprecated(since = \"1\") package p;")
                .write("src/main/java/q/Policy.java", """
                        package q;
                        public class Policy { public static String since() {
                            return p.Marker.class.getPackage().getAnnotation(Deprecated.class).since(); } }""")
                .write("src/test/java/q/CheckTest.java",
                        "package q; class CheckTest { @org.junit.jupiter.api.Test void test() { Policy.since(); } }");
        tests("class UseTest { @Test void test() { new Marker(); } }");
        ran("p.UseTest", "p/UseTest", "p/Marker");
        ran("q.CheckTest", "q/CheckTest", "q/Policy");
        project.write("src/main/java/p/package-info.java", "@Deprecated(since = \"2\") package p;").compile();
        assertEquals(coverage.keySet(), selected("src/main/java/p/package-info.java"));
    }

    /** CheckTest gets to the changed class only through its nested class, and runs neither. */
    @Test
    void changedAnnotationOfAClassReachesReadersThroughItsNestedClass() throws Exception {
        project("Outer", "@Deprecated(since = \"1\") public class Outer { public static class Inner { } }");
        project.write("src/main/java/q/Policy.java", """
                        package q;
                        public class Policy { public static String since() {
                            Class<?> outer = p.Outer.Inner.class.getEnclosingClass();
                            return outer.getAnnotation(Deprecated.class).since(); } }""");
        tests("""
                class UseTest { @Test void test() { new Outer.Inner(); } }
                class CheckTest { @Test void test() { q.Policy.since(); } }""");
        ran("p.UseTest", "p/UseTest", "p/Outer$Inner");
        ran("p.CheckTest", "p/CheckTest", "q/Policy");
        assertEquals(coverage.keySet(), afterEdit("Outer",
                "@Deprecated(since = \"2\") public class Outer { public static class Inner { } }"));
    }

    /** The nested class ran at the start of a context and can have read the annotation there. */
    @ParameterizedTest
    @ValueSource(strings = {"static class Inner { }", "interface Inner { static void warm() { } }"})
    void changedAnnotationOfAClassReachesContextsThatStartedItsNestedClass(String inner) throws Exception {
        project("Outer", "@Deprecated(since = \"1\") public class Outer { public " + inner + " }",
                "Reader", "public class Reader { public Outer.Inner inner; }",
                "Page", "public class Page { public Reader reader; }");
        tests("""
                class ReaderTest { @Test void test() { new Reader(); new Page(); } }
                class ContextTest { Page page; @Test void test() { } }
                class OtherTest { Page page; @Test void test() { } }""");
        ran("p.ReaderTest", "p/ReaderTest", "p/Reader", "p/Page");
        ran("p.ContextTest", "p/ContextTest");
        ran("p.OtherTest", "p/OtherTest");
        bootMethods.put("p/Outer$Inner", new TreeSet<>(Set.of("<init>()V")));
        contextTests.add("p.ContextTest");
        assertEquals(Set.of("p.ReaderTest", "p.ContextTest"), afterEdit("Outer",
                "@Deprecated(since = \"2\") public class Outer { public " + inner + " }"));
    }

    /** The bean method calls the new method instead of the inherited one, whatever else changed in its class. */
    @ParameterizedTest
    @ValueSource(strings = {"a", "b"})
    void newStaticMethodReachesContextsThatStartedANestedConfiguration(String unused) throws Exception {
        String config = "public static class Inner { static Policy policy() { return new Policy(Outer.code()); } "
                + "static String unused() { return \"a\"; } }";
        project("Defaults", "public class Defaults { public static String code() { return \"1\"; } }",
                "Policy", "public class Policy { Marker marker; public Policy(String code) { } }",
                "Marker", "public class Marker { Outer outer; }",
                "Outer", "public class Outer extends Defaults { " + config + " }");
        tests("""
                class UseTest { @Test void test() { new Marker(); } }
                class ContextTest { Policy policy; @Test void test() { } }""");
        ran("p.UseTest", "p/UseTest", "p/Marker");
        ran("p.ContextTest", "p/ContextTest");
        bootMethods.put("p/Outer$Inner", new TreeSet<>(Set.of("policy()Lp/Policy;")));
        bootMethods.put("p/Defaults", new TreeSet<>(Set.of("code()Ljava/lang/String;")));
        bootMethods.put("p/Policy", new TreeSet<>(Set.of("<init>(Ljava/lang/String;)V")));
        contextTests.add("p.ContextTest");
        assertEquals(coverage.keySet(), afterEdit("Outer", "public class Outer extends Defaults { "
                + "public static String code() { return \"2\"; } " + config.replace("\"a\"", '"' + unused + '"') + " }"));
    }

    /** No edge leads from Base to the subclass in it. A second edit must not remove a test that the first one selects. */
    @ParameterizedTest
    @ValueSource(strings = {"", "(since = \"2\")"})
    void furtherChangeOfANestedSubclassKeepsTheTestsOfTheUnit(String annotation) throws Exception {
        String source = "public class Base { @Deprecated%s public static class Mid extends Base { static int f() { return %d; } } }";
        project("Base", source.formatted("", 1), "Other", "public class Other extends Base { }");
        tests("""
                class OtherTest { @Test void test() { new Other(); } }
                class MidTest { @Test void test() { Base.Mid.f(); } }""");
        ran("p.OtherTest", "p/OtherTest", "p/Other", "p/Base");
        ran("p.MidTest", "p/MidTest", "p/Base$Mid");
        assertEquals(coverage.keySet(), afterEdit("Base", source.formatted(annotation, 2)));
    }

    /** The object ran at the start of a context, but none of the methods that did changed. */
    @Test
    void newPrivateHelperIsAChangeOfABody() throws Exception {
        String source = "public class Orders extends Base { int total(int a) { return a%s; } %s }";
        project("Base", "public class Base { private static int tax(int a) { return a; } int all() { return tax(1); } }",
                "Orders", source.formatted("", ""));
        tests("""
                class OrdersTest { @Test void test() { new Orders().total(1); } }
                class ContextTest { Orders orders; @Test void test() { } }
                class FarTest { @Test void test() { Object base = new Base(); } }""");
        ran("p.OrdersTest", "p/OrdersTest", "p/Orders", "p/Base");
        ran("p.ContextTest", "p/ContextTest");
        ran("p.FarTest", "p/FarTest", "p/Base");
        bootMethods.put("p/Orders", new TreeSet<>(Set.of("<init>()V")));
        bootMethods.put("p/Base", new TreeSet<>(Set.of("<init>()V")));
        contextTests.add("p.ContextTest");
        Set<String> selected = afterEdit("Orders", source.formatted(" + round(a)",
                "private int round(int a) { return a; }"));
        assertEquals(Set.of("p.OrdersTest", "p.ContextTest"), selected, "ContextTest names the class");

        // A dynamic call of tax can get to another method now.
        project("Orders", source.formatted(" + tax(a)", "private static int tax(int a) { return a; }"));
        project.compile();
        AssertionError full = assertThrows(AssertionError.class, () -> select("src/main/java/p/Orders.java"));
        assertTrue(full.getMessage().contains("BOOT_SHAPE_CHANGED"), full::getMessage);
    }

    /** The recorder saw no method of the project behind the call, and the caller does not change. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newPrivateMethodThatGroovyCallsFromAnotherClassIsAChangeOfTheShape(boolean classicCallSites) throws Exception {
        project.classicCallSites = classicCallSites;
        project.write("src/main/groovy/p/Page.groovy",
                "package p; class Page { java.text.DateFormat dates; def show(day) { dates.format(day) } }");
        String source = "public class Dates extends java.text.SimpleDateFormat { %s }";
        project("Dates", source.formatted(""));
        tests("class PageTest { @Test void test() { new Page().show(null); } }");
        ran("p.PageTest", "p/PageTest", "p/Page");
        bootMethods.put("p/Dates", new TreeSet<>(Set.of("<init>()V")));

        assertEquals(Set.of(), afterEdit("Dates", source.formatted("private String year(java.sql.Date day) { return null; }")));
        project("Dates", source.formatted("private String format(java.sql.Date day) { return null; }"));
        project.compile();
        AssertionError full = assertThrows(AssertionError.class, () -> select("src/main/java/p/Dates.java"));
        assertTrue(full.getMessage().contains("BOOT_SHAPE_CHANGED"), full::getMessage);
    }

    /** Only the dispatch node leads from the sealed type to its subtypes. BTest makes no object of them. */
    @Test
    void changedSubtypeReachesTestsThatInspectTheSealedType() throws Exception {
        project("Event", "public sealed interface Event permits Accepted { }",
                "Accepted", "public final class Accepted implements Event { }",
                "Names", "public class Names { static int count() { return Event.class.getPermittedSubclasses().length; } }");
        tests("""
                class ATest { @Test void test() { new Accepted(); } }
                class BTest { @Test void test() { Event.class.getPermittedSubclasses(); } }
                class CTest { @Test void test() { Names.count(); } }""");
        ran("p.ATest", "p/ATest", "p/Accepted");
        ran("p.BTest", "p/BTest");
        ran("p.CTest", "p/CTest", "p/Names");
        assertEquals(coverage.keySet(), afterEdit("Accepted", "public non-sealed class Accepted implements Event { }"));
    }

    /** The factory finds an implementation by a convention for its name, so no text names the new class. */
    @Test
    void newTestClassReachesTheUsersOfItsSupertype() throws Exception {
        project("Widget", "public interface Widget { }", "Widgets", """
                public class Widgets {
                    static boolean custom() {
                        try { return Class.forName(Widget.class.getName() + "Impl") != null; }
                        catch (ClassNotFoundException e) { return false; }
                    }
                }""");
        tests("class BTest { @Test void test() { Widgets.custom(); } }");
        ran("p.BTest", "p/BTest", "p/Widgets");
        String added = "src/test/java/p/WidgetImpl.java";
        project.write(added, "package p; class WidgetImpl implements Widget { }").compile();
        assertEquals(Set.of("p.BTest"), select(added, Status.ADDED).selectedTests().get(":test"));
    }
}
