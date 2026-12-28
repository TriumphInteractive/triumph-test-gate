package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A recording that is split over builds in several copies of a checkout, with the published plugin, the real engine,
 * and the real recorder. No test runs in the checkout that merges the parts.
 */
class RealEngineSplitRecordingTest {

    static final String COLLECT = "-PtestGateCollect=true";
    static final String LIST = "testGateListTests";
    static final String RECORD_PART = "testGateRecordPart";
    static final String MERGE_PARTS = "testGateMergeParts";
    private static final String SELECTION = "build/test-gate/selection.json";
    /** Reaches Word by a name that it puts together, so only the recording leads from Word to it. */
    static final String WORD_TEST = RealEngineSuitesTest.Kind.PLATFORM.says("");

    @TempDir
    Path temp;
    private Path directory;

    @BeforeEach
    void realPath() throws IOException {
        // Gradle reports real paths, and the temporary directory of Windows can be a short name.
        directory = temp.toRealPath();
    }

    /** A project in the directory {@code main} with CountTest, WordTest, and what a script adds. */
    static TestProject project(Path directory, String script) throws Exception {
        TestProject project = RealEngineResultsTest.project(Files.createDirectories(directory.resolve("main")), "",
                script);
        project.write(RealEngineResultsTest.WORD_TEST, WORD_TEST);
        return project;
    }

    static TestProject copy(TestProject project, Path target) throws IOException {
        try (Stream<Path> files = Files.walk(project.directory)) {
            for (Path file : files.toList()) {
                Path name = project.directory.relativize(file);
                if (Files.isRegularFile(file) && !name.startsWith("build") && !name.startsWith(".gradle")) {
                    Files.createDirectories(target.resolve(name).getParent());
                    Files.copy(file, target.resolve(name));
                }
            }
        }
        return TestProject.published(target);
    }

    /** The option for a part file with the id of the list that a project made. */
    static String partFile(TestProject list, Path file, Map<String, Object> tests) throws IOException {
        CanonicalJson.writeFile(file, Map.of("schemaVersion", 1, "recordingId",
                list.json("build/test-gate/tests.json").get("recordingId"), "tests", tests));
        return "-PtestGatePart=" + file;
    }

    private String part(TestProject list, Map<String, Object> tests) throws IOException {
        return partFile(list, directory.resolve("part.json"), tests);
    }

    private void keep(TestProject project, String name) throws IOException {
        Path target = Files.createDirectories(directory.resolve("parts/" + name));
        for (String file : List.of("coverage.json", "part.json")) {
            Files.copy(project.directory.resolve("build/test-gate/part/" + file), target.resolve(file));
        }
    }

    private String[] mergeParts() {
        return new String[] {MERGE_PARTS, "-PtestGateTests=build/test-gate/tests.json",
            "-PtestGateParts=" + directory.resolve("parts")};
    }

    /**
     * The four tasks: test, the same classes in a second task, a suite that gets the project as a jar, and a suite
     * without classes. Every file of the baseline is the one that a recording in one build writes.
     */
    @Test
    void threePartsFromTwoCheckoutsAreTheRecordingOfOneBuild() throws Exception {
        TestProject main = project(directory, """
                test { useJUnitPlatform() }
                tasks.register('againTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform()
                }
                testing.suites {
                    register('flowTest', JvmTestSuite) {
                        useJUnitJupiter('%1$s')
                        dependencies { implementation project() }
                    }
                    register('emptyTest', JvmTestSuite) { useJUnitJupiter('%1$s') }
                }
                """.formatted(System.getProperty("testgate.junit")));
        main.write("src/test/java/demo/DeepTest.java", """
                package demo;
                class DeepTest {
                    @org.junit.jupiter.api.Nested
                    class Inner {
                        @org.junit.jupiter.api.Test
                        void counts() { org.junit.jupiter.api.Assertions.assertEquals(1, new Count().of("a")); }
                    }
                }
                """);
        main.write("src/flowTest/java/demo/FlowTest.java", """
                package demo;
                class FlowTest {
                    @org.junit.jupiter.api.Test
                    void says() { org.junit.jupiter.api.Assertions.assertNotNull(new Word().say()); }
                }
                """);
        RealEngineClassPathTest.commit(main.directory);
        TestProject one = copy(main, directory.resolve("one"));
        TestProject two = copy(main, directory.resolve("deeper/down/two"));
        TestProject three = copy(main, directory.resolve("three"));

        BuildResult listed = main.run(LIST);
        assertNull(listed.task(":test"));
        List<String> unit = List.of("demo.CountTest", "demo.DeepTest", "demo.WordTest");
        assertEquals(Map.of(":test", unit, ":againTest", unit, ":flowTest", List.of("demo.FlowTest"),
                ":emptyTest", List.of()), main.json("build/test-gate/tests.json").get("tests"));

        BuildResult first = one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.CountTest"))));
        assertEquals(Set.of("demo.CountTest"), one.reports("test"));
        assertEquals(SKIPPED, first.task(":flowTest").getOutcome());
        assertEquals(SKIPPED, first.task(":againTest").getOutcome());
        assertFalse(one.exists(".test-gate"));
        keep(one, "a");

        // The same file with other content, so the build starts from the configuration cache and gives other tests.
        BuildResult second = one.run(RECORD_PART, COLLECT, part(main, Map.of(
                ":test", List.of("demo.DeepTest"), ":flowTest", List.of("demo.FlowTest"))));
        assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
        assertEquals(Set.of("demo.DeepTest$Inner"), one.reports("test"));
        assertEquals(Set.of("demo.FlowTest"), one.reports("flowTest"));
        keep(one, "b");

        BuildResult incomplete = main.fail(mergeParts());
        String reasons = TestProject.failure(incomplete);
        assertTrue(reasons.contains("No part has these test classes of :test: demo.WordTest."), reasons);
        assertTrue(reasons.contains("No part has these test classes of :againTest: " + String.join(", ", unit)),
                reasons);
        assertFalse(main.exists(".test-gate/baseline/receipt.json"));

        two.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.WordTest"), ":againTest", "*")));
        assertEquals(Set.of("demo.WordTest"), two.reports("test"));
        assertEquals(3, two.reports("againTest").size());
        keep(two, "c");

        // No test JVM ever ran in this checkout.
        three.run(RECORD_PART, COLLECT, part(main, Map.of(":emptyTest", "*")));
        keep(three, "d");

        BuildResult merged = main.runTwice(mergeParts());
        for (String task : List.of(":test", ":againTest", ":flowTest", ":testGatePrepareRecording")) {
            assertNull(merged.task(task), task);
        }

        two.run("testGateMergeCoverage", COLLECT);
        for (String file : List.of("coverage.json", "graph.json", "receipt.json")) {
            assertEquals(two.read(".test-gate/baseline/" + file), main.read(".test-gate/baseline/" + file), file);
        }

        main.run("testGateVerify");
        assertTrue(main.passed());
        assertEquals(Set.of(), main.reports("test"));
        main.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("words"));
        BuildResult red = main.fail("testGateVerify", "--continue");
        assertTrue(red.getOutput().contains("TEST_FAILED"), red.getOutput());
        assertEquals("SCOPED", main.json(SELECTION).get("decision"), main.read(SELECTION));
        Map<?, ?> selected = (Map<?, ?>) main.json(SELECTION).get("selectedTests");
        assertEquals(List.of("demo.WordTest"), selected.get(":test"));
        assertEquals(List.of("demo.WordTest"), selected.get(":againTest"));
        assertEquals(List.of("demo.FlowTest"), selected.get(":flowTest"));
    }

    /** What the members of the suite do counts for the suite that ran them, in a part that has only the suite. */
    @Test
    void aSuiteAndItsMembersCanBeInDifferentParts() throws Exception {
        TestProject main = project(directory, """
                dependencies { testImplementation 'org.junit.platform:junit-platform-suite' }
                test { useJUnitPlatform() }
                """);
        main.write("src/test/java/demo/WordSuite.java", """
                package demo;
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses(WordTest.class)
                public class WordSuite { }
                """);
        RealEngineClassPathTest.commit(main.directory);
        TestProject one = copy(main, directory.resolve("one"));
        main.run(LIST);
        one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.WordSuite"))));
        keep(one, "suite");
        one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.CountTest", "demo.WordTest"))));
        keep(one, "members");
        main.run(mergeParts());

        one.run("testGateMergeCoverage", COLLECT);
        assertEquals(one.read(".test-gate/baseline/coverage.json"), main.read(".test-gate/baseline/coverage.json"));
        main.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("wort"));
        main.run("testGateVerify");
        assertEquals("SCOPED", main.json(SELECTION).get("decision"), main.read(SELECTION));
        assertEquals(Map.of(":test", List.of("demo.WordSuite", "demo.WordTest")),
                main.json(SELECTION).get("selectedTests"));
    }

    /** Gradle would fail neither a complete recording of such a task nor the part. */
    @Test
    void aPartWhoseTestsAreAllExcludedByTagsIsAPart() throws Exception {
        TestProject main = project(directory, "test { useJUnitPlatform { excludeTags 'slow' } }\n");
        main.write("src/test/java/demo/SlowTest.java", """
                package demo;
                @org.junit.jupiter.api.Tag("slow")
                class SlowTest {
                    @org.junit.jupiter.api.Test
                    void never() { throw new AssertionError(); }
                }
                """);
        RealEngineClassPathTest.commit(main.directory);
        TestProject one = copy(main, directory.resolve("one"));
        main.run(LIST);
        BuildResult slow = one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.SlowTest"))));
        assertEquals(SUCCESS, slow.task(":test").getOutcome());
        assertTrue(slow.getOutput().contains("No tests ran in 1 test class, for example because its tags are "
                + "excluded. The gate does not expect it until it changes: demo.SlowTest"), slow.getOutput());
        keep(one, "slow");
        one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.CountTest", "demo.WordTest"))));
        keep(one, "others");
        BuildResult merged = main.run(mergeParts());
        assertTrue(merged.getOutput().contains("demo.SlowTest"), merged.getOutput());

        one.run("testGateMergeCoverage", COLLECT);
        assertEquals(one.read(".test-gate/baseline/coverage.json"), main.read(".test-gate/baseline/coverage.json"));
    }

    /**
     * Gradle fails a recording in one build. Each part alone cannot know that. The message names the setting that
     * decides, and with that one off, there is a baseline.
     */
    @ParameterizedTest
    @CsvSource({
        "filter.includeTestsMatching '*.nothing',filter.failOnNoMatchingTests",
        "filter.excludeTestsMatching '*',filter.failOnNoMatchingTests",
        "filter.includeTestsMatching 'demo.EmptyFactoryTest',filter.failOnNoMatchingTests",
        "options.excludeEngines 'junit-jupiter',failOnNoDiscoveredTests"})
    void aTaskInWhichNoPartFindsATestGivesNoBaseline(String filter, String setting) throws Exception {
        TestProject main = project(directory, """
                test {
                    useJUnitPlatform()
                    %s
                    if (providers.gradleProperty('lenient').present) { %s = false }
                }
                tasks.register('againTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform()
                }
                """.formatted(filter, setting));
        // A result, and no test.
        main.write("src/test/java/demo/EmptyFactoryTest.java", """
                package demo;
                class EmptyFactoryTest {
                    @org.junit.jupiter.api.TestFactory
                    java.util.List<org.junit.jupiter.api.DynamicTest> none() { return java.util.List.of(); }
                }
                """);
        RealEngineClassPathTest.commit(main.directory);
        TestProject one = copy(main, directory.resolve("one"));
        main.run(LIST);
        one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.CountTest"))));
        keep(one, "a");
        one.run(RECORD_PART, COLLECT, part(main, Map.of(":test", List.of("demo.EmptyFactoryTest", "demo.WordTest"),
                ":againTest", "*")));
        keep(one, "b");
        String failure = TestProject.failure(main.fail(mergeParts()));
        assertTrue(failure.contains("No part found a test in :test."), failure);
        assertTrue(failure.contains("set " + setting + " = false on the task."), failure);
        assertFalse(main.exists(".test-gate/baseline/receipt.json"));
        assertEquals(FAILED, one.fail("testGateMergeCoverage", COLLECT).task(":test").getOutcome());

        List<String> lenient = new ArrayList<>(List.of(mergeParts()));
        lenient.add("-Plenient");
        main.run(lenient.toArray(String[]::new));
        one.run("testGateMergeCoverage", COLLECT, "-Plenient");
        assertEquals(one.read(".test-gate/baseline/coverage.json"), main.read(".test-gate/baseline/coverage.json"));
    }

    /** Each project has its own build directory, state, and baseline, so neither run is evidence for the other. */
    @Test
    void oneProjectCanBeVerifiedWhileThePartsOfAnotherAreMerged() throws Exception {
        TestProject main = RealEngineReceiptTest.twoProjects(Files.createDirectories(directory.resolve("main")));
        TestProject one = copy(main, directory.resolve("one"));
        main.run(":a:testGateMergeCoverage", COLLECT);
        main.run(":b:" + LIST);
        Path file = directory.resolve("part.json");
        CanonicalJson.writeFile(file, Map.of("schemaVersion", 1, "recordingId",
                main.json("b/build/test-gate/tests.json").get("recordingId"), "tests", Map.of(":b:test", "*")));
        one.run(":b:" + RECORD_PART, COLLECT, "-PtestGatePart=" + file);
        Files.createDirectories(directory.resolve("parts"));
        Files.move(one.directory.resolve("b/build/test-gate/part"), directory.resolve("parts/all"));
        one.run(":b:testGateMergeCoverage", COLLECT);

        BuildResult both = main.runTwice(":a:testGateVerify", "-PtestGateForceFull=true", "--parallel",
                ":b:" + MERGE_PARTS, "-PtestGateTests=" + main.directory.resolve("b/build/test-gate/tests.json"),
                "-PtestGateParts=" + directory.resolve("parts"));
        assertEquals(SUCCESS, both.task(":a:test").getOutcome());
        assertNull(both.task(":b:test"));
        assertEquals("PASSED", main.json("a/build/test-gate/receipt.json").get("outcome"));
        assertFalse(main.exists("b/build/test-gate/receipt.json"));
        for (String name : List.of("coverage.json", "graph.json", "receipt.json")) {
            assertEquals(one.read("b/.test-gate/baseline/" + name), main.read("b/.test-gate/baseline/" + name), name);
        }
        main.run("testGateVerify");
        assertEquals("SCOPED", main.json("a/" + SELECTION).get("decision"));
        assertEquals("SCOPED", main.json("b/" + SELECTION).get("decision"));
    }
}
