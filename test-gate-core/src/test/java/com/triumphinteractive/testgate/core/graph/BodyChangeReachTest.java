package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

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
    private BodyChanges bodyChanges = BodyChanges.RECORDED;

    @BeforeEach
    void createProject() {
        project = new TestProject(temp);
    }

    private void ran(String test, String... classes) {
        coverage.put(test, new TreeSet<>(Set.of(classes)));
    }

    private Selection select(String changed) throws Exception {
        SortedMap<String, TestCounts> counts = new TreeMap<>();
        coverage.keySet().forEach(test -> counts.put(test, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>())));
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), initialized, coverage,
                new TreeSet<>(), new TreeMap<>(Map.of(":test", counts)), new TreeMap<>());
        // The format of the graph has to keep what the rule needs.
        Selection selection = ImpactSelector.select(new SelectionInput(baseline, GraphJson.parse(GraphJson.write(base)),
                GraphJson.parse(GraphJson.write(project.graph())), List.of(), new TreeMap<>(), "b",
                new WorkingTree("h", true, List.of(new ChangedFile(changed, Status.MODIFIED)), new TreeMap<>()),
                new TreeMap<>(), true, new SelectionPolicy(List.of(), List.of(), true, bodyChanges, new TreeSet<>(),
                        new TreeMap<>(), path -> false),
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
}
