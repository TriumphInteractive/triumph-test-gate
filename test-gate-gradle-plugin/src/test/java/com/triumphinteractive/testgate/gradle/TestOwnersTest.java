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
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.xml.parsers.DocumentBuilderFactory;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The test owners (section 9 of the contract). A test class that inherits a {@code @Nested} class from a base class
 * runs it, and the JUnit XML names the nested class of the base class, whichever class ran it. Each participating test
 * task writes which class ran each such result, from the descriptors that Gradle gives a listener. Every case here is
 * a build of a real Gradle, with the stub engine in place of the real one: it requires the file of each task that ran,
 * for that task and that run, and in the canonical form of the engine.
 */
class TestOwnersTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String OWNERS = "build/test-gate/executions/test.owners.json";
    private static final String MARKER = "build/test-gate/executions/test.txt";
    private static final List<String> LOWER = List.of(
            "demo.LowerTest demo.Base$Cases inherited() 1/0/0",
            "demo.LowerTest demo.Base$Cases$Deep deeper() 1/0/0");
    private static final List<String> UPPER = List.of(
            "demo.UpperTest demo.Base$Cases inherited() 1/0/0",
            "demo.UpperTest demo.Base$Cases$Deep deeper() 1/0/0");
    private static final List<String> BOTH = List.of(LOWER.get(0), LOWER.get(1), UPPER.get(0), UPPER.get(1));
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

    /** The rows of a file, which must be that of the task and of the run that its marker names. */
    private static List<String> rows(TestProject project, String task, String file, String marker) {
        Map<String, Object> document = project.json(file);
        assertEquals(Set.of("schemaVersion", "task", "run", "owners"), document.keySet());
        assertEquals(1, ((Number) document.get("schemaVersion")).intValue());
        assertEquals(task, document.get("task"));
        assertEquals(project.read(marker), document.get("run"));
        List<String> rows = new ArrayList<>();
        for (Object entry : (List<?>) document.get("owners")) {
            Map<?, ?> row = (Map<?, ?>) entry;
            rows.add(row.get("testClass") + " " + row.get("reportedClass") + " " + row.get("name") + " "
                    + row.get("executed") + "/" + row.get("skipped") + "/" + row.get("failed"));
        }
        return rows;
    }

    private static List<String> rows(TestProject project) {
        return rows(project, ":test", OWNERS, MARKER);
    }

    /**
     * Rule 3 of the engine, with the reports that the engine gets: for each reported class of the file, the rows of a
     * name add up to the test cases of that class and name, and no test case of such a class is without a row.
     *
     * @return the reported classes and names with their numbers, executed, skipped, and failed
     */
    private static Map<String, String> agreesWithReports(TestProject project, String task, String file) {
        Map<String, int[]> rows = new TreeMap<>();
        Set<String> reportedClasses = new TreeSet<>();
        for (Object entry : (List<?>) project.json(file).get("owners")) {
            Map<?, ?> row = (Map<?, ?>) entry;
            reportedClasses.add((String) row.get("reportedClass"));
            int[] counts = rows.computeIfAbsent(row.get("reportedClass") + " " + row.get("name"), key -> new int[3]);
            counts[0] += ((Number) row.get("executed")).intValue();
            counts[1] += ((Number) row.get("skipped")).intValue();
            counts[2] += ((Number) row.get("failed")).intValue();
        }
        Map<String, int[]> reports = new TreeMap<>();
        Path directory = project.directory.resolve(file).getParent().resolveSibling("reports/" + task);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "TEST-*.xml")) {
            for (Path report : files) {
                NodeList cases = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.toFile())
                        .getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    Element testCase = (Element) cases.item(i);
                    if (!reportedClasses.contains(testCase.getAttribute("classname"))) {
                        continue;
                    }
                    int[] counts = reports.computeIfAbsent(
                            testCase.getAttribute("classname") + " " + testCase.getAttribute("name"),
                            key -> new int[3]);
                    boolean failed = testCase.getElementsByTagName("failure").getLength() > 0
                            || testCase.getElementsByTagName("error").getLength() > 0;
                    boolean skipped = !failed && testCase.getElementsByTagName("skipped").getLength() > 0;
                    counts[0] += skipped ? 0 : 1;
                    counts[1] += skipped ? 1 : 0;
                    counts[2] += failed ? 1 : 0;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertEquals(text(reports), text(rows), "the rows of " + file + " and the reports in " + directory);
        return text(rows);
    }

    private static Map<String, String> agreesWithReports(TestProject project) {
        return agreesWithReports(project, "test", OWNERS);
    }

    private static Map<String, String> text(Map<String, int[]> counts) {
        Map<String, String> result = new TreeMap<>();
        counts.forEach((name, numbers) -> result.put(name, numbers[0] + "/" + numbers[1] + "/" + numbers[2]));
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

        // The second build starts from the configuration cache, and its listener from nothing.
        project.runTwice(MERGE, COLLECT);
        assertEquals(BOTH, rows(project));
        assertEquals(Map.of("demo.Base$Cases inherited()", "2/0/0", "demo.Base$Cases$Deep deeper()", "2/0/0"),
                agreesWithReports(project));
        assertEquals(project.directory.resolve(OWNERS),
                Path.of((String) ((Map<?, ?>) project.request("merge").get("testOwners")).get(":test")));

        // What a gate run leaves out has no row, with the same configuration cache entry for both plans.
        project.plan(Map.of(":test", List.of("demo.LowerTest")));
        project.run(VERIFY);
        assertEquals(LOWER, rows(project));
        assertEquals(Map.of("demo.Base$Cases inherited()", "1/0/0", "demo.Base$Cases$Deep deeper()", "1/0/0"),
                agreesWithReports(project));
        project.plan(Map.of(":test", List.of("demo.UpperTest")));
        BuildResult second = project.run(VERIFY);
        assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
        assertEquals(UPPER, rows(project));
        assertEquals(project.request("merge").get("testOwners"), project.request("verify").get("testOwners"));
        assertEquals("""
                {
                  "owners": [
                    {
                      "executed": 1,
                      "failed": 0,
                      "name": "inherited()",
                      "reportedClass": "demo.Base$Cases",
                      "skipped": 0,
                      "testClass": "demo.UpperTest"
                    },
                    {
                      "executed": 1,
                      "failed": 0,
                      "name": "deeper()",
                      "reportedClass": "demo.Base$Cases$Deep",
                      "skipped": 0,
                      "testClass": "demo.UpperTest"
                    }
                  ],
                  "run": "%s",
                  "schemaVersion": 1,
                  "task": ":test"
                }
                """.formatted(project.json("build/test-gate/selection.json").get("planId")), project.read(OWNERS));

        // A task without an inherited nested class, which is the normal case, has a file without a row.
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        project.run(VERIFY);
        assertEquals(List.of(), rows(project));
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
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
        String owners = "app/" + OWNERS;
        List<String> both = List.of("demo.FirstTest shared.Base$Cases inherited() 1/0/0",
                "demo.SecondTest shared.Base$Cases inherited() 1/0/0");

        project.runTwice(":app:" + MERGE, COLLECT);
        assertEquals(both, rows(project, ":app:test", owners, "app/" + MARKER));
        assertEquals(Map.of("shared.Base$Cases inherited()", "2/0/0"), agreesWithReports(project, "test", owners));

        project.runTwice(":app:" + VERIFY);
        assertEquals(both, rows(project, ":app:test", owners, "app/" + MARKER));
        // The stub engine reads the plan of a project in the directory of that project.
        project.write("app/stub/plan.json", CanonicalJson.write(Map.of("decision", "SCOPED", "selectedTests",
                Map.of(":app:test", List.of("demo.SecondTest")))));
        project.run(":app:" + VERIFY);
        assertEquals(both.subList(1, 2), rows(project, ":app:test", owners, "app/" + MARKER));
        assertEquals(Map.of("shared.Base$Cases inherited()", "1/0/0"), agreesWithReports(project, "test", owners));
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
            assertEquals(BOTH, rows(project));
        }
        String first = project.read(OWNERS);
        // With one class less the file is that of the classes that are left.
        Files.delete(project.directory.resolve("src/test/java/demo/UpperTest.java"));
        assertEquals(SUCCESS, project.run(VERIFY, "--build-cache").task(":test").getOutcome());
        assertEquals(LOWER, rows(project));
        // With everything as it was in the first gate run, nothing of that run comes back.
        project.write("src/test/java/demo/UpperTest.java", HEIR.formatted("UpperTest"));
        assertEquals(SUCCESS, project.run("clean", VERIFY, "--build-cache").task(":test").getOutcome());
        assertEquals(BOTH, rows(project));
        assertFalse(first.equals(project.read(OWNERS)), "the file names its run");

        // A plain run after it writes nothing and listens to nothing, and a recording after that is not up to date.
        String before = project.read(OWNERS);
        assertEquals(FROM_CACHE, project.run("test", "--build-cache").task(":test").getOutcome());
        assertEquals(UP_TO_DATE, project.run("test", "--build-cache").task(":test").getOutcome());
        assertEquals(before, project.read(OWNERS));
        for (int run = 0; run < 2; run++) {
            assertEquals(SUCCESS, project.run(MERGE, COLLECT, "--build-cache").task(":test").getOutcome());
            assertEquals(BOTH, rows(project));
            assertFalse(before.equals(project.read(OWNERS)));
        }
    }

    @Test
    void aRunThatFailsLeavesNoFileOfAnEarlierOne() throws IOException {
        TestProject project = inherited("");
        project.run(VERIFY);
        assertEquals(BOTH, rows(project));

        // A test JVM that ends in the middle of the tests fails the task, whatever the gate lets tests do.
        project.test("test", "CrashTest", "Runtime.getRuntime().halt(7);");
        BuildResult crashed = project.fail(VERIFY);
        assertEquals(FAILED, crashed.task(":test").getOutcome());
        assertFalse(project.exists(OWNERS));
        assertFalse(project.exists(MARKER));
        assertFalse(project.passed());
        Files.delete(project.directory.resolve("src/test/java/demo/CrashTest.java"));

        // A test that fails is a result like any other: the task goes on, and testGateVerify fails the build.
        project.write("src/test/java/demo/Base.java",
                BASE.formatted("Assertions.assertFalse(Base.this instanceof UpperTest);"));
        BuildResult red = project.fail(VERIFY);
        assertEquals(SUCCESS, red.task(":test").getOutcome());
        assertTrue(red.getOutput().contains("failed: demo.Base"), red.getOutput());
        assertEquals(List.of(LOWER.get(0), LOWER.get(1), "demo.UpperTest demo.Base$Cases inherited() 1/0/1",
                UPPER.get(1)), rows(project));
        assertEquals(Map.of("demo.Base$Cases inherited()", "2/0/1", "demo.Base$Cases$Deep deeper()", "2/0/0"),
                agreesWithReports(project));

        // A recording ends with its first red test task. Its marker is not written, and neither is the file.
        BuildResult recording = project.fail(MERGE, COLLECT);
        assertEquals(FAILED, recording.task(":test").getOutcome());
        assertFalse(project.exists(OWNERS));
        assertFalse(project.exists(MARKER));

        // A task that is not the one of the plan when its tests start has no marker, and no file either.
        project.write("src/test/java/demo/Base.java", BASE.formatted(""));
        project.run(VERIFY);
        assertEquals(BOTH, rows(project));
        project.append("build.gradle", "test.doFirst { exclude '**/BetaTest.class' }\n");
        BuildResult changed = project.fail(VERIFY);
        assertEquals(FAILED, changed.task(":test").getOutcome());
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
        for (String[] build : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            project.run(build);
            List<String> rows = rows(project);
            Map<String, String> sums = agreesWithReports(project);
            // Nine names for each class: the method, and the eight calls of the parameterized one.
            assertEquals(9 * heirs, rows.size(), rows.toString());
            assertTrue(rows.stream().allMatch(row -> row.endsWith(" 1/0/0")), rows.toString());
            assertEquals(9, sums.size(), sums.toString());
            assertEquals(Set.of(heirs + "/0/0"), Set.copyOf(sums.values()), sums.toString());
            for (int heir = 1; heir <= heirs; heir++) {
                String start = "demo.Heir" + heir + "Test demo.Base$Cases ";
                assertEquals(9, rows.stream().filter(row -> row.startsWith(start)).count(), rows.toString());
                assertTrue(rows.contains(start + "inherited() 1/0/0"), rows.toString());
            }
        }
    }

    /**
     * Names as the report has them: parameters, tests of a factory, a display name, repetitions, disabled tests and a
     * disabled class, a test that fails for one test class only, a nested class whose setup fails, and characters that
     * a report cannot have.
     */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void hasTheNamesAndTheNumbersOfTheReports(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = TestProject.java(directory, "");
        if (!version.isEmpty()) {
            project.gradleVersion(version);
        }
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import static org.junit.jupiter.api.DynamicTest.dynamicTest;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                abstract class Base {
                    @Nested class Cases {
                        @ParameterizedTest @ValueSource(strings = {"x", "two  words", "<&>'", "x"})
                        void each(String value) { }
                        @TestFactory Stream<DynamicTest> made() {
                            return Stream.of(dynamicTest("dyn one", () -> { }), dynamicTest("dyn one", () -> { }),
                                    dynamicTest("dyn \\"two\\" \\\\", () -> { }));
                        }
                        @Test @DisplayName("shown \\u00e4\\u20ac \\ud83d\\ude00") void named() { }
                        @Test @DisplayName("tab\\t line\\n control\\u0001") void control() { }
                        @Test @DisplayName("lone\\ud83dx \\ufffe\\uffff") void unwritable() { }
                        @Test @Disabled void off() { }
                        @RepeatedTest(2) void again() { }
                        @Test void red() { Assertions.assertFalse(Base.this instanceof RedTest); }
                    }
                    @Nested @Disabled class Off { @Test void never() { } }
                    @Nested class Broken {
                        @BeforeAll static void fails() { throw new IllegalStateException("before all"); }
                        @Test void unreachable() { }
                    }
                }
                """);
        project.write("src/test/java/demo/RedTest.java", HEIR.formatted("RedTest"));
        project.write("src/test/java/demo/GreenTest.java", HEIR.formatted("GreenTest"));

        BuildResult result = project.fail(VERIFY);

        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("failed: demo.Base"), result.getOutput());
        List<String> rows = rows(project);
        Map<String, String> sums = agreesWithReports(project);
        assertTrue(rows.containsAll(List.of(
                "demo.GreenTest demo.Base$Cases dyn \"two\" \\ 1/0/0",
                "demo.GreenTest demo.Base$Cases dyn one 2/0/0",
                "demo.GreenTest demo.Base$Cases off() 0/1/0",
                "demo.GreenTest demo.Base$Cases red() 1/0/0",
                "demo.GreenTest demo.Base$Cases shown \u00e4\u20ac \ud83d\ude00 1/0/0",
                "demo.GreenTest demo.Base$Cases lone?x ?? 1/0/0",
                "demo.GreenTest demo.Base$Off never() 0/1/0",
                "demo.RedTest demo.Base$Cases red() 1/0/1")), rows.toString());
        assertEquals("2/0/1", sums.get("demo.Base$Cases red()"), sums.toString());
        // Each class ran each name as often as the other one, apart from the test that fails for one of them.
        List<String> green = rows.stream().filter(row -> row.startsWith("demo.GreenTest "))
                .map(row -> row.substring("demo.GreenTest ".length())).toList();
        List<String> red = rows.stream().filter(row -> row.startsWith("demo.RedTest "))
                .map(row -> row.substring("demo.RedTest ".length()).replace("red() 1/0/1", "red() 1/0/0")).toList();
        assertEquals(green, red);
        assertEquals(rows.size(), green.size() + red.size());
        // A name for each call with its parameter and for each repetition, and one for the class that never starts.
        assertEquals(1, green.stream().filter(row -> row.endsWith(" 2/0/0")).count(), green.toString());
        assertEquals(4, green.stream().filter(row -> row.startsWith("demo.Base$Cases [")
                && row.endsWith(" 1/0/0")).count(), green.toString());
        assertEquals(2, green.stream().filter(row -> row.startsWith("demo.Base$Cases repetition ")
                && row.endsWith(" 1/0/0")).count(), green.toString());
        assertEquals(1, green.stream().filter(row -> row.startsWith("demo.Base$Broken ")
                && row.endsWith(" 1/0/1")).count(), green.toString());
        assertEquals(Set.of("demo.Base$Broken", "demo.Base$Cases", "demo.Base$Off"),
                Set.copyOf(green.stream().map(row -> row.substring(0, row.indexOf(' '))).toList()));
    }

    /**
     * JUnit 4 and Spock next to JUnit Jupiter in one task, with listeners of the build script. A suite of JUnit 4 is
     * the test class that ran the tests of its classes. Spock reports an inherited feature under the specification
     * that ran, so it has no row.
     */
    @Test
    void worksWithOtherTestEnginesAndOtherListeners() {
        TestProject project = new TestProject(directory);
        project.build("id 'groovy'\nid 'java-library'\nid 'com.triumphinteractive.test-gate'", TestProject.JUNIT + """
                dependencies {
                    testImplementation 'junit:junit:4.13.2'
                    testRuntimeOnly 'org.junit.vintage:junit-vintage-engine'
                    testImplementation 'org.spockframework:spock-core:2.4-groovy-5.0'
                }
                test {
                    afterTest { descriptor, result ->
                        println "closure heard ${descriptor.className} ${descriptor.name} ${result.resultType}"
                    }
                    addTestListener(new Heard())
                }
                class Heard implements TestListener {
                    void beforeSuite(TestDescriptor suite) { }
                    void afterSuite(TestDescriptor suite, TestResult result) { }
                    void beforeTest(TestDescriptor test) { }
                    void afterTest(TestDescriptor test, TestResult result) {
                        println "listener heard ${test.className} ${test.name} ${result.resultType}"
                    }
                }
                """);
        project.write("src/test/java/demo/Base.java", BASE.formatted(""));
        project.write("src/test/java/demo/UpperTest.java", HEIR.formatted("UpperTest"));
        project.write("src/test/java/demo/OldBase.java", """
                package demo;
                public abstract class OldBase { @org.junit.Test public void old() { } }
                """);
        project.write("src/test/java/demo/OldTest.java", "package demo;\npublic class OldTest extends OldBase { }\n");
        project.write("src/test/java/demo/OldSuite.java", """
                package demo;
                import org.junit.runner.RunWith;
                import org.junit.runners.Suite;
                @RunWith(Suite.class)
                @Suite.SuiteClasses(OldTest.class)
                public class OldSuite { }
                """);
        project.write("src/test/groovy/demo/BaseSpec.groovy", """
                package demo
                abstract class BaseSpec extends spock.lang.Specification {
                    def "shared feature"() {
                        expect: value > 0
                        where: value << [1, 2]
                    }
                }
                """);
        project.write("src/test/groovy/demo/OneSpec.groovy", """
                package demo
                class OneSpec extends BaseSpec {
                    def "own feature"() { expect: true }
                }
                """);
        project.write("src/test/groovy/demo/TwoSpec.groovy", "package demo\nclass TwoSpec extends BaseSpec { }\n");

        BuildResult result = project.runTwice(VERIFY);

        // The suite has no report of its own, and each specification has one with the feature that it inherits.
        assertEquals(Set.of("demo.Base$Cases", "demo.Base$Cases$Deep", "demo.OldTest", "demo.OneSpec", "demo.TwoSpec",
                "demo.UpperTest"), Set.copyOf(project.reports("test").stream()
                        .map(report -> report.replaceAll("-\\d+$", "")).toList()));
        // The class of JUnit 4 ran once on its own and once for the suite. Both runs are in the file.
        assertEquals(List.of(
                "demo.OldSuite demo.OldTest old 1/0/0",
                "demo.OldTest demo.OldTest old 1/0/0",
                UPPER.get(0), UPPER.get(1)), rows(project));
        assertEquals(Map.of("demo.OldTest old", "2/0/0", "demo.Base$Cases inherited()", "1/0/0",
                "demo.Base$Cases$Deep deeper()", "1/0/0"), agreesWithReports(project));
        for (String heard : List.of("closure heard", "listener heard")) {
            assertTrue(result.getOutput().contains(heard + " demo.Base$Cases inherited() SUCCESS"), result.getOutput());
            assertTrue(result.getOutput().contains(heard + " demo.OneSpec own feature SUCCESS"), result.getOutput());
            assertEquals(2, result.getOutput().split(heard + " demo.OldTest old SUCCESS", -1).length - 1,
                    result.getOutput());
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
        List<String> fast = List.of("demo.FastTest demo.Base$Cases inherited() 1/0/0",
                "demo.FastTest demo.Base$Cases$Deep deeper() 1/0/0");
        List<String> slow = List.of("demo.SlowTest demo.Base$Cases inherited() 1/0/0",
                "demo.SlowTest demo.Base$Cases$Deep deeper() 1/0/0");

        project.runTwice(VERIFY);
        assertEquals(fast, rows(project));
        assertEquals(slow, rows(project, ":slowTest", slowOwners, slowMarker));
        agreesWithReports(project);
        agreesWithReports(project, "slowTest", slowOwners);

        project.write("src/test/java/demo/SlowTest.java", tagged.formatted("slwo", "SlowTest", "extends Base", ""));
        BuildResult result = project.run(VERIFY);
        assertEquals(SUCCESS, result.task(":slowTest").getOutcome());
        assertEquals(fast, rows(project));
        assertEquals(List.of(), rows(project, ":slowTest", slowOwners, slowMarker));
        assertEquals(Set.of("demo.BetaTest"), project.reports("slowTest"));

        // A task for which the plan has nothing does not run. It writes no marker, and no file.
        project.plan(Map.of(":test", List.of("demo.FastTest")));
        result = project.run(VERIFY);
        assertEquals(SKIPPED, result.task(":slowTest").getOutcome());
        assertEquals(fast, rows(project));
        assertFalse(project.exists(slowOwners));
        assertFalse(project.exists(slowMarker));
    }
}
