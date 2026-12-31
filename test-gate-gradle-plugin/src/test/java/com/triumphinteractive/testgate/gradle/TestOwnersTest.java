package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.gradle.testkit.runner.TaskOutcome.FROM_CACHE;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The test owners (section 9 of the contract). Each participating test task writes down all its results with the
 * classes that lead to them, from the descriptors that Gradle gives a listener, because a report names an inherited
 * nested class by the class that declares it. Here: when the file is written, and for which run.
 * {@link TestResultShapesTest} has the kinds of results. Every case is a build of a real Gradle, with the stub engine
 * in place of the real one: it requires the file of each task that ran, for that task and that run, and in the
 * canonical form of the engine.
 */
class TestOwnersTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String OWNERS = "build/test-gate/executions/test.owners.json";
    private static final String MARKER = "build/test-gate/executions/test.txt";
    private static final Set<String> OTHERS = Set.of("demo.AlphaTest | works() 1/0/0", "demo.BetaTest | works() 1/0/0");
    private static final Set<String> LOWER = Set.of(
            "demo.LowerTest | own() 1/0/0",
            "demo.LowerTest > demo.LowerTest$Own | inner() 1/0/0",
            "demo.LowerTest > demo.Base$Cases | inherited() 1/0/0",
            "demo.LowerTest > demo.Base$Cases > demo.Base$Cases$Deep | deeper() 1/0/0");
    private static final Set<String> UPPER = Set.of(
            "demo.UpperTest | own() 1/0/0",
            "demo.UpperTest > demo.Base$Cases | inherited() 1/0/0",
            "demo.UpperTest > demo.Base$Cases > demo.Base$Cases$Deep | deeper() 1/0/0");
    private static final Set<String> ALL = union(OTHERS, LOWER, UPPER);
    private static final String BASE = """
            package demo;
            import org.junit.jupiter.api.*;
            abstract class Base {
                @Nested class Cases {
                    @Test void inherited() { %s }
                    @Nested class Deep { @Test void deeper() { } }
                }
            }
            """;
    private static final String HEIR = """
            package demo;
            class %s extends Base { @org.junit.jupiter.api.Test void own() { } }
            """;

    @TempDir
    Path directory;

    /**
     * A base class with a nested class in a nested class. One test class is its subclass, and one the subclass of an
     * abstract subclass: two classes, and two levels of both kinds. The two test classes of the project are there too.
     */
    private TestProject inherited(String script) {
        TestProject project = TestProject.java(directory, script);
        project.write("src/test/java/demo/Base.java", BASE.formatted(""));
        project.write("src/test/java/demo/Middle.java", "package demo;\nabstract class Middle extends Base { }\n");
        project.write("src/test/java/demo/LowerTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                class LowerTest extends Middle {
                    @Test void own() { }
                    @Nested class Own { @Test void inner() { } }
                }
                """);
        project.write("src/test/java/demo/UpperTest.java", HEIR.formatted("UpperTest"));
        return project;
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> result = new TreeSet<>();
        for (Set<String> set : sets) {
            result.addAll(set);
        }
        return result;
    }

    /** The versions of Gradle that the plugin supports: the first one, one in between, and that of this build. */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void namesTheClassThatRanAnInheritedNestedClass(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = inherited("");
        if (!version.isEmpty()) {
            project.gradleVersion(version);
        }

        boolean oldForm = version.equals("9.0.0");

        // The second build starts from the configuration cache, and its listener from nothing.
        project.runTwice(MERGE, COLLECT);
        assertEquals(ALL, TestLedger.rows(project, "", "test", oldForm));
        assertEquals(project.directory.resolve(OWNERS),
                Path.of((String) ((Map<?, ?>) project.request("merge").get("testOwners")).get(":test")));

        // What a gate run leaves out has no row, with the same configuration cache entry for both plans.
        project.plan(Map.of(":test", List.of("demo.LowerTest")));
        project.run(VERIFY);
        assertEquals(LOWER, TestLedger.rows(project, "", "test", oldForm));
        project.plan(Map.of(":test", List.of("demo.UpperTest")));
        BuildResult second = project.run(VERIFY);
        assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
        assertEquals(UPPER, TestLedger.rows(project, "", "test", oldForm));
        assertEquals(project.request("merge").get("testOwners"), project.request("verify").get("testOwners"));
        assertEquals("""
                {
                  "results": [
                    {
                      "childless": [],
                      "classes": [
                        "demo.UpperTest"
                      ],
                      "executed": {
                        "own()": 1
                      },
                      "failed": {},
                      "method": "own()",
                      "skipped": {}
                    },
                    {
                      "childless": [],
                      "classes": [
                        "demo.UpperTest",
                        "demo.Base$Cases"
                      ],
                      "executed": {
                        "inherited()": 1
                      },
                      "failed": {},
                      "method": "inherited()",
                      "skipped": {}
                    },
                    {
                      "childless": [],
                      "classes": [
                        "demo.UpperTest",
                        "demo.Base$Cases",
                        "demo.Base$Cases$Deep"
                      ],
                      "executed": {
                        "deeper()": 1
                      },
                      "failed": {},
                      "method": "deeper()",
                      "skipped": {}
                    }
                  ],
                  "run": "%s",
                  "schemaVersion": 3,
                  "task": ":test",
                  "testJvms": 1
                }
                """.formatted(project.json("build/test-gate/selection.json").get("planId")), project.read(OWNERS));
    }

    @Test
    void namesTheClassThatRanANestedClassOfAnotherProject() {
        TestProject project = new TestProject(directory);
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'base', 'app'\n");
        project.write("base/build.gradle", """
                plugins { id 'java-library' }
                repositories { mavenCentral() }
                dependencies {
                    api platform('org.junit:junit-bom:%s')
                    api 'org.junit.jupiter:junit-jupiter'
                }
                """.formatted(System.getProperty("testgate.junit")));
        project.write("base/src/main/java/shared/Base.java", """
                package shared;
                import org.junit.jupiter.api.*;
                public abstract class Base {
                    @Nested public class Cases { @Test public void inherited() { } }
                }
                """);
        project.write("app/build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate'
                }
                repositories { maven { url = uri("${rootDir}/stub/repo") } }
                """ + TestProject.JUNIT + "dependencies { testImplementation project(':base') }\n");
        for (String name : List.of("FirstTest", "SecondTest")) {
            project.write("app/src/test/java/demo/" + name + ".java", """
                    package demo;
                    class %s extends shared.Base { @org.junit.jupiter.api.Test void own() { } }
                    """.formatted(name));
        }
        Set<String> second = Set.of("demo.SecondTest | own() 1/0/0",
                "demo.SecondTest > shared.Base$Cases | inherited() 1/0/0");
        Set<String> both = union(second, Set.of("demo.FirstTest | own() 1/0/0",
                "demo.FirstTest > shared.Base$Cases | inherited() 1/0/0"));

        project.runTwice(":app:" + MERGE, COLLECT);
        assertEquals(both, TestLedger.rows(project, "app/", "test", false));
        project.runTwice(":app:" + VERIFY);
        assertEquals(both, TestLedger.rows(project, "app/", "test", false));
        // The stub engine reads the plan of a project in the directory of that project.
        project.write("app/stub/plan.json", CanonicalJson.write(Map.of("decision", "SCOPED", "selectedTests",
                Map.of(":app:test", List.of("demo.SecondTest")))));
        project.run(":app:" + VERIFY);
        assertEquals(second, TestLedger.rows(project, "app/", "test", false));
    }

    /**
     * A participating test task is never up to date and never from the build cache while the gate or a recording is
     * active, so its file is always that of the tests that just ran. A plain build has no file and keeps its cache.
     */
    @Test
    void neverComesFromAnEarlierRunOrFromTheBuildCache() throws IOException {
        TestProject project = inherited("");
        project.run("test", "--build-cache");
        assertEquals(FROM_CACHE, project.run("clean", "test", "--build-cache").task(":test").getOutcome());
        assertEquals(UP_TO_DATE, project.run("test", "--build-cache").task(":test").getOutcome());
        assertFalse(project.exists("build/test-gate"));

        for (int run = 0; run < 2; run++) {
            assertEquals(SUCCESS, project.run(VERIFY, "--build-cache").task(":test").getOutcome());
            assertEquals(ALL, TestLedger.rows(project));
        }
        String first = project.read(OWNERS);
        // With one class less the file is that of the classes that are left.
        Files.delete(project.directory.resolve("src/test/java/demo/UpperTest.java"));
        assertEquals(SUCCESS, project.run(VERIFY, "--build-cache").task(":test").getOutcome());
        assertEquals(union(OTHERS, LOWER), TestLedger.rows(project));
        // With everything as it was in the first gate run, nothing of that run comes back.
        project.write("src/test/java/demo/UpperTest.java", HEIR.formatted("UpperTest"));
        assertEquals(SUCCESS, project.run("clean", VERIFY, "--build-cache").task(":test").getOutcome());
        assertEquals(ALL, TestLedger.rows(project));
        assertFalse(first.equals(project.read(OWNERS)), "the file names its run");

        // A plain run after it writes nothing and listens to nothing, and a recording after that is not up to date.
        String before = project.read(OWNERS);
        assertEquals(FROM_CACHE, project.run("test", "--build-cache").task(":test").getOutcome());
        assertEquals(UP_TO_DATE, project.run("test", "--build-cache").task(":test").getOutcome());
        assertEquals(before, project.read(OWNERS));
        for (int run = 0; run < 2; run++) {
            assertEquals(SUCCESS, project.run(MERGE, COLLECT, "--build-cache").task(":test").getOutcome());
            assertEquals(ALL, TestLedger.rows(project));
            assertFalse(before.equals(project.read(OWNERS)));
        }
    }

    @Test
    void aRunThatFailsLeavesNoFileOfAnEarlierOne() throws IOException {
        TestProject project = inherited("");
        project.run(VERIFY);
        assertEquals(ALL, TestLedger.rows(project));

        // A test JVM that ends in the middle of the tests fails the task, whatever the gate lets tests do.
        // Gradle itself lets it pass on Linux if the exit code is 0.
        for (String end : List.of("Runtime.getRuntime().halt(7);", "System.exit(0);")) {
            project.test("test", "CrashTest", end);
            BuildResult crashed = project.fail(VERIFY);
            assertEquals(FAILED, crashed.task(":test").getOutcome());
            assertFalse(project.exists(OWNERS));
            assertFalse(project.exists(MARKER));
            assertFalse(project.passed());
        }
        Files.delete(project.directory.resolve("src/test/java/demo/CrashTest.java"));

        // A test that fails is a result like any other: the task goes on, and testGateVerify fails the build.
        project.write("src/test/java/demo/Base.java",
                BASE.formatted("Assertions.assertFalse(Base.this instanceof UpperTest);"));
        BuildResult red = project.fail(VERIFY);
        assertEquals(SUCCESS, red.task(":test").getOutcome());
        assertTrue(red.getOutput().contains("failed: demo.Base"), red.getOutput());
        Set<String> expected = new TreeSet<>(ALL);
        expected.remove("demo.UpperTest > demo.Base$Cases | inherited() 1/0/0");
        expected.add("demo.UpperTest > demo.Base$Cases | inherited() 1/0/1");
        assertEquals(expected, TestLedger.rows(project));

        // A recording ends with its first red test task. Its marker is not written, and neither is the file.
        BuildResult recording = project.fail(MERGE, COLLECT);
        assertEquals(FAILED, recording.task(":test").getOutcome());
        assertFalse(project.exists(OWNERS));
        assertFalse(project.exists(MARKER));

        // A task that is not the one of the plan when its tests start has no marker, and no file either.
        project.write("src/test/java/demo/Base.java", BASE.formatted(""));
        project.run(VERIFY);
        assertEquals(ALL, TestLedger.rows(project));
        project.append("build.gradle", "test.doFirst { exclude '**/BetaTest.class' }\n");
        BuildResult changed = project.fail(VERIFY);
        assertEquals(FAILED, changed.task(":test").getOutcome());
        assertFalse(project.exists(OWNERS));
        assertFalse(project.exists(MARKER));
    }

    /** Neither the marker nor the file is there without the other one, whichever of the two cannot be written. */
    @ParameterizedTest
    @ValueSource(strings = {"test.txt", "test.owners.json"})
    void theMarkerAndTheFileAreThereTogetherOrNotAtAll(String name) {
        TestProject project = inherited("");
        project.run(VERIFY);
        assertEquals(ALL, TestLedger.rows(project));
        // Something with the name of the file that the task writes first and then renames.
        project.append("build.gradle", "def way = file('build/test-gate/executions/" + name + ".tmp/in/the/way')\n"
                + "test.doFirst { way.mkdirs() }\n");
        BuildResult result = project.fail(VERIFY);
        assertEquals(FAILED, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("Cannot write "), result.getOutput());
        assertTrue(project.exists("build/test-gate/reports/test/TEST-demo.UpperTest.xml"), "the tests ran");
        assertFalse(project.exists(OWNERS));
        assertFalse(project.exists(MARKER));
    }

    /**
     * Results of several test JVMs at once, of new JVMs for every two classes, and of test classes that JUnit runs
     * in several threads of one JVM.
     */
    @Test
    void countsTheResultsOfAllTestJvmsAndThreads() {
        TestProject project = TestProject.java(directory, """
                test {
                    maxParallelForks = 3
                    forkEvery = 2
                    systemProperty 'junit.jupiter.execution.parallel.enabled', 'true'
                    systemProperty 'junit.jupiter.execution.parallel.mode.default', 'concurrent'
                    systemProperty 'junit.jupiter.execution.parallel.mode.classes.default', 'concurrent'
                }
                """);
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                abstract class Base {
                    @Nested class Cases {
                        @ParameterizedTest @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 1})
                        void each(int value) throws Exception { Thread.sleep(value); }
                        @Test void inherited() { }
                    }
                }
                """);
        int heirs = 9;
        for (int heir = 1; heir <= heirs; heir++) {
            project.write("src/test/java/demo/Heir" + heir + "Test.java", HEIR.formatted("Heir" + heir + "Test"));
        }
        // Nine names for each class: the method, and the eight calls of the parameterized one.
        Set<String> expected = new TreeSet<>(OTHERS);
        for (int heir = 1; heir <= heirs; heir++) {
            String testClass = "demo.Heir" + heir + "Test";
            expected.add(testClass + " | own() 1/0/0");
            expected.add(testClass + " > demo.Base$Cases | inherited() 1/0/0");
            for (String call : List.of("[1] 1", "[2] 2", "[3] 3", "[4] 4", "[5] 5", "[6] 6", "[7] 7", "[8] 1")) {
                expected.add(testClass + " > demo.Base$Cases | " + call + " 1/0/0");
            }
        }
        for (String[] build : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            project.run(build);
            assertEquals(expected, TestLedger.rows(project));
        }
    }

    /**
     * A test class with a tag that no task includes runs nowhere, and then no row names it: the engine finds a class
     * without a result. The tasks of Gradle pass, because each of them still has a test to run.
     */
    @Test
    void aClassThatNoTaskRunsAfterATypingErrorInItsTagHasNoRow() {
        TestProject project = TestProject.java(directory, """
                test { useJUnitPlatform { includeTags 'fast' } }
                tasks.register('slowTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform { includeTags 'slow' }
                }
                testGate.testTasks = ['test', 'slowTest']
                """);
        project.write("src/test/java/demo/Base.java", BASE.formatted(""));
        String tagged = """
                package demo;
                @org.junit.jupiter.api.Tag("%s")
                class %s %s {
                    %s
                }
                """;
        String own = "@org.junit.jupiter.api.Test void own() { }";
        project.write("src/test/java/demo/AlphaTest.java", tagged.formatted("fast", "AlphaTest", "", own));
        project.write("src/test/java/demo/BetaTest.java", tagged.formatted("slow", "BetaTest", "", own));
        project.write("src/test/java/demo/FastTest.java", tagged.formatted("fast", "FastTest", "extends Base", own));
        // The class has no test of its own, so only the nested class can show that it ran.
        project.write("src/test/java/demo/SlowTest.java", tagged.formatted("slow", "SlowTest", "extends Base", ""));
        String slowOwners = OWNERS.replace("test.owners", "slowTest.owners");
        String slowMarker = MARKER.replace("test.txt", "slowTest.txt");
        Set<String> fast = Set.of("demo.AlphaTest | own() 1/0/0", "demo.FastTest | own() 1/0/0",
                "demo.FastTest > demo.Base$Cases | inherited() 1/0/0",
                "demo.FastTest > demo.Base$Cases > demo.Base$Cases$Deep | deeper() 1/0/0");
        Set<String> slow = Set.of("demo.BetaTest | own() 1/0/0");

        project.runTwice(VERIFY);
        assertEquals(fast, TestLedger.rows(project));
        assertEquals(union(slow, Set.of("demo.SlowTest > demo.Base$Cases | inherited() 1/0/0",
                "demo.SlowTest > demo.Base$Cases > demo.Base$Cases$Deep | deeper() 1/0/0")),
                TestLedger.rows(project, "", "slowTest", false));

        project.write("src/test/java/demo/SlowTest.java", tagged.formatted("slwo", "SlowTest", "extends Base", ""));
        BuildResult result = project.run(VERIFY);
        assertEquals(SUCCESS, result.task(":slowTest").getOutcome());
        assertEquals(fast, TestLedger.rows(project));
        assertEquals(slow, TestLedger.rows(project, "", "slowTest", false));

        // A task for which the plan has nothing does not run. It writes no marker, and no file.
        project.plan(Map.of(":test", List.of("demo.FastTest")));
        result = project.run(VERIFY);
        assertEquals(SKIPPED, result.task(":slowTest").getOutcome());
        assertEquals(Set.of("demo.FastTest | own() 1/0/0", "demo.FastTest > demo.Base$Cases | inherited() 1/0/0",
                "demo.FastTest > demo.Base$Cases > demo.Base$Cases$Deep | deeper() 1/0/0"), TestLedger.rows(project));
        assertFalse(project.exists(slowOwners));
        assertFalse(project.exists(slowMarker));
    }
}
