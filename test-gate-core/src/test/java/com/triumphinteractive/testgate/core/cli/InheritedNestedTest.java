package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Test classes that inherit a {@code @Nested} class from a base class. JUnit runs the nested class once for each of
 * them, and a report names it as it is declared: {@code p.Base$Cases}. Nothing in it says which test class ran it.
 *
 * <p>The report files have the names and the content that a test task wrote for these sources with JUnit 6.0.3:
 * Gradle 9.9.4 writes one file for every run of the nested class ({@code TEST-p.Base$Cases-1.xml}, {@code -2}), and
 * one without a number if it ran once. Gradle 9.0.0 writes one file with a test case for every run. Neither writes a
 * file for a test class that has no test of its own.
 */
class InheritedNestedTest {

    private static final String BASE = "src/test/java/p/Base.java";
    private static final String NESTED = "Base$Cases";

    private EngineProject project;

    @BeforeEach
    void create(@TempDir Path temp) throws Exception {
        project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
    }

    private static String base(String more) {
        return """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class Base {
                    @Nested class Cases {
                        @Test void inherited() { new Upper().of("x"); }
                        %s
                    }
                }
                """.formatted(more);
    }

    private static String heir(String name, String body) {
        return "package p;\nclass " + name + " extends Base {\n" + body + "}\n";
    }

    private void shard(Map<String, List<String>> tests) throws IOException {
        project.shard("Adder", "Upper");
        Map<String, Object> shard = new TreeMap<>(project.json("build/shards/worker-1-1.json"));
        Map<String, Object> recorded = new TreeMap<>();
        tests.forEach((test, classes) -> recorded.put("p." + test, classes.stream().map(name -> "p/" + name).toList()));
        shard.put("tests", recorded);
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-1-1.json"), shard);
    }

    /** The results of a nested class that ran {@code runs} times, as the Gradle version writes them. */
    private void nestedResults(String gradle, String nested, int runs, String... methods) throws IOException {
        if (gradle.equals("9.9.4") && runs > 1) {
            for (int run = 1; run <= runs; run++) {
                project.reportRun(run, nested, methods);
            }
        } else {
            String[] all = new String[runs * methods.length];
            for (int i = 0; i < all.length; i++) {
                all[i] = methods[i % methods.length];
            }
            project.report(nested, all);
        }
    }

    private Map<String, Object> inventory() throws IOException {
        Map<String, Object> coverage = project.json(".test-gate/baseline/coverage.json");
        return CanonicalJson.object(CanonicalJson.object(coverage.get("inventory"), "inventory").get(":test"), ":test");
    }

    private Object methods(String test, String reportedClass) throws IOException {
        Map<String, Object> counts = CanonicalJson.object(inventory().get(test), test);
        return CanonicalJson.object(counts.get("methods"), "methods").get(reportedClass);
    }

    private static Object selected(Map<String, Object> plan) {
        return CanonicalJson.object(plan.get("selectedTests"), "selectedTests").get(":test");
    }

    private static Object reason(Map<String, Object> plan, String test) {
        return CanonicalJson.object(CanonicalJson.object(plan.get("testReasons"), "testReasons").get(test), test)
                .get("code");
    }

    @Test
    void classThatOnlyInheritsItsTestsHasTheResultsOfTheNestedClass() throws Exception {
        project.repo.write(BASE, base("@Test void second() {}"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", ""));
        project.repo.commit();
        project.graph();
        assertEquals(List.of("p.Base$Cases inherited()", "p.Base$Cases second()"), project.launch("UpperTest"));
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        project.report(NESTED, "inherited()", "second()");
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper")));
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(Set.of("p.AdderTest", "p.UpperTest"), inventory().keySet());
        assertEquals(Map.of("inherited()", 1L, "second()", 1L), methods("p.UpperTest", "p.Base$Cases"));
        assertEquals(List.of(), selected(project.plan()));

        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.trim().toUpperCase(); } }\n");
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(List.of("p.UpperTest"), selected(plan));
        project.clearResults();
        project.expectRefusedReceipt("TEST_NOT_EXECUTED: p.UpperTest");
        project.report(NESTED, "inherited()");
        project.expectRefusedReceipt("FEWER_TESTS: p.Base$Cases ran 'second()' 0 times in :test");
        project.report(NESTED, "!inherited()", "second()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");
        project.report(NESTED, "inherited()", "second()");
        project.expect(0, "verify", project.verifyRequest());
    }

    /**
     * UpperTest and LowerTest have a test of their own, OnlyNestedTest has none. Only UpperTest ran Adder, and no
     * source says so, as with a call by reflection: the static graph alone would take all subclasses of a class
     * together.
     */
    private void recordThreeHeirs(String gradle) throws Exception {
        project.repo.write(BASE, base(""));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest",
                "    @org.junit.jupiter.api.Test void one() { new Upper().of(\"x\"); }\n"));
        project.repo.write("src/test/java/p/LowerTest.java", heir("LowerTest",
                "    @org.junit.jupiter.api.Test void one() { new Upper().of(\"y\"); }\n"));
        project.repo.write("src/test/java/p/OnlyNestedTest.java", heir("OnlyNestedTest", ""));
        project.repo.commit();
        project.graph();
        assertEquals(List.of("p.Base$Cases inherited()", "p.UpperTest one()"), project.launch("UpperTest"));
        assertEquals(List.of("p.Base$Cases inherited()"), project.launch("OnlyNestedTest"));
        ownResults();
        nestedResults(gradle, NESTED, 3, "inherited()");
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper", "Adder"),
                "LowerTest", List.of("Upper"), "OnlyNestedTest", List.of("Upper")));
        project.expect(0, "merge", project.mergeRequest());
    }

    private void ownResults() throws IOException {
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.report("LowerTest", "one()");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9.9.4", "9.0.0"})
    void resultsOfANestedClassCountForEveryClassThatInheritsIt(String gradle) throws Exception {
        recordThreeHeirs(gradle);
        assertEquals(Set.of("p.AdderTest", "p.LowerTest", "p.OnlyNestedTest", "p.UpperTest"), inventory().keySet());
        for (String heir : List.of("p.LowerTest", "p.OnlyNestedTest", "p.UpperTest")) {
            assertEquals(Map.of("inherited()", 3L), methods(heir, "p.Base$Cases"), heir);
        }
        assertEquals(Map.of("one()", 1L), methods("p.UpperTest", "p.UpperTest"));
        assertEquals(List.of(), selected(project.plan()));

        // Of the three, only UpperTest ran Adder. The reports cannot tell their runs apart, so they run together.
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(List.of("p.AdderTest", "p.LowerTest", "p.OnlyNestedTest", "p.UpperTest"), selected(plan));
        assertEquals("DEPENDENCY_CHANGED", reason(plan, "p.UpperTest"));
        assertEquals("SHARED_RESULTS", reason(plan, "p.LowerTest"));
        assertEquals("SHARED_RESULTS", reason(plan, "p.OnlyNestedTest"));
        project.clearResults();
        ownResults();
        nestedResults(gradle, NESTED, 3, "inherited()");
        project.expect(0, "verify", project.verifyRequest());

        // One of the three did not run the nested class.
        project.clearResults();
        ownResults();
        nestedResults(gradle, NESTED, 2, "inherited()");
        project.expectRefusedReceipt("FEWER_TESTS: p.Base$Cases ran 'inherited()' 2 times in :test, and 3 times in the "
                + "baseline");
        project.clearResults();
        ownResults();
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("TEST_NOT_EXECUTED: p.OnlyNestedTest was selected for :test but did not run"),
                project.errors);
        assertTrue(project.errors.contains("FEWER_TESTS: p.Base$Cases ran 'inherited()' 0 times"), project.errors);
        nestedResults(gradle, NESTED, 3, "!inherited()");
        project.expectRefusedReceipt("TEST_FAILED: p.OnlyNestedTest");
    }

    @Test
    void deletedClassTakesItsShareOfTheResultsWithIt() throws Exception {
        recordThreeHeirs("9.9.4");
        project.repo.delete("src/test/java/p/LowerTest.java");
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.repo.commit();
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals(List.of("p.AdderTest", "p.OnlyNestedTest", "p.UpperTest"), selected(plan), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        nestedResults("9.9.4", NESTED, 2, "inherited()");
        project.expect(0, "verify", project.verifyRequest());

        // Two classes are left, and one of them did not run the nested class.
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.report(NESTED, "inherited()");
        project.expectRefusedReceipt("FEWER_TESTS: p.Base$Cases ran 'inherited()' 1 times in :test");
    }

    @Test
    void newClassThatInheritsTheNestedClassMustRunIt() throws Exception {
        recordThreeHeirs("9.9.4");
        project.repo.write("src/test/java/p/NewTest.java", heir("NewTest", ""));
        project.graph();
        assertEquals(List.of("p.Base$Cases inherited()"), project.launch("NewTest"));
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(List.of("p.LowerTest", "p.NewTest", "p.OnlyNestedTest", "p.UpperTest"), selected(plan));
        assertEquals("TEST_CHANGED", reason(plan, "p.NewTest"));
        project.clearResults();
        project.report("UpperTest", "one()");
        project.report("LowerTest", "one()");
        nestedResults("9.9.4", NESTED, 4, "inherited()");
        project.expect(0, "verify", project.verifyRequest());

        // As many results as in the baseline, and one class more that should have run the nested class.
        project.clearResults();
        project.report("UpperTest", "one()");
        project.report("LowerTest", "one()");
        nestedResults("9.9.4", NESTED, 3, "inherited()");
        project.expect(2, "verify", project.verifyRequest());
        for (String heir : List.of("p.NewTest", "p.OnlyNestedTest")) {
            assertTrue(project.errors.contains("TEST_NOT_EXECUTED: " + heir + " was selected for :test and has no "
                    + "result of its own. p.Base$Cases has 3 results in :test, and 4 selected classes run it: "
                    + "p.LowerTest, p.NewTest, p.OnlyNestedTest, p.UpperTest."), project.errors);
        }
        assertEquals(2, project.errors.lines().filter(line -> line.contains("TEST_NOT_EXECUTED")).count());
    }

    @Test
    void newClassMaySkipWhatEveryClassSkips() throws Exception {
        project.repo.write(BASE, base("@Test @org.junit.jupiter.api.Disabled void off() {}"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", ""));
        project.repo.write("src/test/java/p/LowerTest.java", heir("LowerTest", ""));
        project.repo.commit();
        project.graph();
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        nestedResults("9.9.4", NESTED, 2, "inherited()", "?off()");
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper"), "LowerTest", List.of("Upper")));
        project.expect(0, "merge", project.mergeRequest());

        project.repo.write("src/test/java/p/NewTest.java", heir("NewTest", ""));
        project.graph();
        assertEquals(List.of("p.LowerTest", "p.NewTest", "p.UpperTest"), selected(project.plan()), project.output);
        project.clearResults();
        nestedResults("9.9.4", NESTED, 3, "inherited()", "?off()");
        project.expect(0, "verify", project.verifyRequest());

        // A test that ran before is skipped now. Nothing says that it is the one of the new class.
        project.clearResults();
        nestedResults("9.9.4", NESTED, 2, "inherited()", "?off()");
        project.reportRun(3, NESTED, "?inherited()", "?off()");
        project.expectRefusedReceipt("NEW_SKIP: p.Base$Cases skipped 'inherited()' 1 times in :test, and 0 times in the "
                + "baseline");
    }

    /** The two tasks have the same classes. One leaves out the tag "slow", the other one runs nothing else. */
    @Test
    void classesOfTwoTasksInheritTheSameNestedClass() throws Exception {
        project.secondTask = ":integrationTest";
        project.splitByTag = true;
        project.discovery.put("excludeTags", "[slow]");
        project.repo.write(BASE, base("// more"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest",
                "    @org.junit.jupiter.api.Test void one() { new Upper().of(\"x\"); }\n"));
        project.repo.write("src/test/java/p/SlowTest.java", "package p;\n@org.junit.jupiter.api.Tag(\"slow\")\n"
                + heir("SlowTest", "    @org.junit.jupiter.api.Test void one() { new Upper().of(\"x\"); }\n")
                        .substring("package p;\n".length()));
        project.repo.commit();
        project.graph();
        assertEquals(3, project.launchTagged(false, "test").getTestsSucceededCount());
        assertEquals(2, project.launchTagged(true, "test").getTestsSucceededCount());
        project.report(NESTED, "inherited()");
        project.reportSecond("SlowTest", "one()");
        project.reportSecond(NESTED, "inherited()");
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper")));
        Map<String, Object> second = new TreeMap<>(project.json("build/shards/worker-1-1.json"));
        second.put("task", project.secondTask);
        second.put("tests", Map.of("p.SlowTest", List.of("p/Upper")));
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-2-1.json"), second);
        project.repo.write("build/itrecorded", "recording\n");
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(Set.of("p.AdderTest", "p.UpperTest"), inventory().keySet());
        assertEquals(Map.of("inherited()", 1L), methods("p.UpperTest", "p.Base$Cases"));
        assertEquals(Map.of(":integrationTest", List.of(), ":test", List.of()), project.plan().get("selectedTests"));

        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.trim().toUpperCase(); } }\n");
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest"), ":test", List.of("p.UpperTest")),
                plan.get("selectedTests"));
        project.clearResults();
        project.report("UpperTest", "one()");
        project.report(NESTED, "inherited()");
        project.reportSecond("SlowTest", "one()");
        project.reportSecond(NESTED, "inherited()");
        project.expect(0, "verify", project.verifyRequest());
        project.repo.delete("build/itresults/TEST-p.Base$Cases.xml");
        project.expectRefusedReceipt("FEWER_TESTS: p.Base$Cases ran 'inherited()' 0 times in :integrationTest");

        // An edit of the base class: now nothing proves any more which task leaves which class out.
        project.repo.write(BASE, base("@Test void added() { }"));
        project.graph();
        plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest", "p.UpperTest"),
                ":test", List.of("p.SlowTest", "p.UpperTest")), plan.get("selectedTests"));
        project.clearResults();
        project.report("UpperTest", "one()");
        project.report(NESTED, "inherited()", "added()");
        project.reportSecond("SlowTest", "one()");
        project.reportSecond(NESTED, "inherited()", "added()");
        project.expect(0, "verify", project.verifyRequest());
        project.reportSecond(NESTED, "added()");
        project.expectRefusedReceipt("FEWER_TESTS: p.Base$Cases ran 'inherited()' 0 times in :integrationTest");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9.9.4", "9.0.0"})
    void baseClassThatRunsItselfSharesItsNestedClassWithASubclass(String gradle) throws Exception {
        String nested = "ConcreteBaseTest$Cases";
        project.repo.write("src/test/java/p/ConcreteBaseTest.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                class ConcreteBaseTest {
                    @Test void base() { new Upper().of("x"); }
                    @Nested class Cases {
                        @Test void inherited() { new Upper().of("x"); }
                    }
                }
                """);
        String child = "src/test/java/p/ConcreteChildTest.java";
        project.repo.write(child, "package p;\nclass ConcreteChildTest extends ConcreteBaseTest {\n}\n");
        project.repo.commit();
        project.graph();
        assertEquals(List.of("p.ConcreteBaseTest$Cases inherited()", "p.ConcreteChildTest base()"),
                project.launch("ConcreteChildTest"));
        project.report("ConcreteBaseTest", "base()");
        project.report("ConcreteChildTest", "base()");
        nestedResults(gradle, nested, 2, "inherited()");
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper"),
                "ConcreteBaseTest", List.of("Upper"), "ConcreteChildTest", List.of("Upper")));
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(List.of(), selected(project.plan()));

        // An edit of the subclass alone: its run writes a result of the nested class of the base class.
        project.repo.write(child, "package p;\nclass ConcreteChildTest extends ConcreteBaseTest {\n"
                + "    @org.junit.jupiter.api.Test void more() { }\n}\n");
        project.graph();
        assertEquals(List.of("p.ConcreteBaseTest$Cases inherited()", "p.ConcreteChildTest base()",
                "p.ConcreteChildTest more()"), project.launch("ConcreteChildTest"));
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(List.of("p.ConcreteBaseTest", "p.ConcreteChildTest"), selected(plan));
        project.clearResults();
        project.report("ConcreteBaseTest", "base()");
        project.report("ConcreteChildTest", "base()", "more()");
        nestedResults(gradle, nested, 2, "inherited()");
        project.expect(0, "verify", project.verifyRequest());
        project.report(nested, "inherited()");
        if (gradle.equals("9.9.4")) {
            project.repo.delete("build/results/TEST-p.ConcreteBaseTest$Cases-1.xml");
            project.repo.delete("build/results/TEST-p.ConcreteBaseTest$Cases-2.xml");
        }
        project.expectRefusedReceipt("FEWER_TESTS: p.ConcreteBaseTest$Cases ran 'inherited()' 1 times in :test");
    }

    @Test
    void nestedClassesOfANestedClassAndOfAnInterface() throws Exception {
        project.repo.write("src/test/java/p/DeepBase.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class DeepBase {
                    @Nested class Outer {
                        @Nested class Inner {
                            @Test void deep() { new Upper().of("x"); }
                        }
                    }
                }
                """);
        project.repo.write("src/test/java/p/DeepTest.java", "package p;\nclass DeepTest extends DeepBase {\n}\n");
        // A member class of an interface is static: JUnit runs it on its own, and not for a class of the interface.
        project.repo.write("src/test/java/p/Shared.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                interface Shared {
                    @Nested class Checks {
                        @Test void fromInterface() { new Upper().of("x"); }
                    }
                }
                """);
        project.repo.write("src/test/java/p/SharedTest.java", "package p;\nclass SharedTest implements Shared {\n"
                + "    @org.junit.jupiter.api.Test void one() { new Upper().of(\"x\"); }\n}\n");
        project.repo.commit();
        project.graph();
        assertEquals(List.of("p.DeepBase$Outer$Inner deep()"), project.launch("DeepTest"));
        assertEquals(List.of("p.SharedTest one()"), project.launch("SharedTest"));
        assertEquals(List.of("p.Shared$Checks fromInterface()"), project.launch("Shared$Checks"));
        project.report("DeepBase$Outer$Inner", "deep()");
        project.report("Shared$Checks", "fromInterface()");
        project.report("SharedTest", "one()");
        // The recorder names the top-level class of what JUnit runs on its own.
        shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper"), "DeepTest", List.of("Upper"),
                "Shared", List.of("Upper"), "SharedTest", List.of("Upper")));
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(Set.of("p.AdderTest", "p.DeepTest", "p.Shared", "p.SharedTest", "p.UpperTest"),
                inventory().keySet());
        assertEquals(Map.of("deep()", 1L), methods("p.DeepTest", "p.DeepBase$Outer$Inner"));
        assertEquals(Collections.emptyList(), selected(project.plan()));
    }
}
