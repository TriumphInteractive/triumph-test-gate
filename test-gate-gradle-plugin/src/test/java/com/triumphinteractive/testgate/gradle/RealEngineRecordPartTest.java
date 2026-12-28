package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When a build leaves no part of a split recording, with the published plugin, the real engine, and the recorder. */
class RealEngineRecordPartTest {

    private static final String RECORD_PART = RealEngineSplitRecordingTest.RECORD_PART;
    private static final String COLLECT = RealEngineSplitRecordingTest.COLLECT;
    private static final String COVERAGE = "build/test-gate/part/coverage.json";
    private static final String RECEIPT = "build/test-gate/part/part.json";
    /** A second task with the classes of the first one, and a file on its class path that a task writes. */
    private static final String SECOND_TASK = """
            test { useJUnitPlatform() }
            tasks.register('againTest', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                useJUnitPlatform()
                enabled = !providers.gradleProperty('off').present
            }
            if (providers.gradleProperty('late').present) {
                def data = layout.buildDirectory.dir('data')
                def generate = tasks.register('generate') {
                    outputs.dir(data)
                    mustRunAfter 'testGatePrepareRecording'
                    doLast { data.get().file('late.txt').asFile.text = 'late' }
                }
                againTest {
                    dependsOn generate
                    classpath += files(data)
                }
            }
            """;

    @TempDir
    Path temp;
    private Path directory;
    private TestProject project;

    @BeforeEach
    void realPath() throws IOException {
        directory = temp.toRealPath();
    }

    private void listed(String script) throws Exception {
        project = RealEngineSplitRecordingTest.project(directory, script);
        commitAndList();
    }

    private void commitAndList() throws Exception {
        RealEngineClassPathTest.commit(project.directory);
        project.run(RealEngineSplitRecordingTest.LIST);
    }

    private String part(Map<String, Object> tests) throws IOException {
        return RealEngineSplitRecordingTest.partFile(project, directory.resolve("part.json"), tests);
    }

    private String refused(Map<String, Object> tests, String... more) throws IOException {
        List<String> arguments = new ArrayList<>(List.of(RECORD_PART, COLLECT, part(tests)));
        arguments.addAll(List.of(more));
        String failure = TestProject.failure(project.fail(arguments.toArray(String[]::new)));
        assertFalse(project.exists(RECEIPT));
        assertFalse(project.exists(COVERAGE));
        assertFalse(project.exists(".test-gate"));
        return failure;
    }

    /** The tests that run and the tests that the result names are those of the file at the start. */
    @Test
    void aPartFileThatIsReplacedAfterTheStartChangesNothing() throws Exception {
        listed("""
                test { useJUnitPlatform() }
                def file = new File(providers.gradleProperty('testGatePart').getOrElse('none'))
                testGatePrepareRecording.doLast { file.text = file.text.replace('CountTest', 'WordTest') }
                """);
        project.run(RECORD_PART, COLLECT, part(Map.of(":test", List.of("demo.CountTest"))));
        assertTrue(Files.readString(directory.resolve("part.json")).contains("demo.WordTest"));
        assertEquals(Set.of("demo.CountTest"), project.reports("test"));
        assertEquals(Map.of(":test", List.of("demo.CountTest")), project.json(RECEIPT).get("tests"));
    }

    /**
     * No test runs in two of the classes, so nothing but the number of test JVMs asks for their shards. Each class has
     * a test JVM of its own.
     */
    @Test
    void theShardOfEachTestJvmIsNeeded() throws Exception {
        project = RealEngineSplitRecordingTest.project(directory, """
                def shards = layout.buildDirectory.dir('test-gate/shards')
                def lose = providers.gradleProperty('lose').orNull
                test {
                    useJUnitPlatform { excludeTags 'slow' }
                    forkEvery = 1
                    doLast {
                        if (lose == 'all') { shards.get().asFile.deleteDir() }
                        if (lose == 'one') { shards.get().asFile.listFiles().first().delete() }
                    }
                }
                """);
        project.write("src/test/java/demo/OffTest.java", """
                package demo;
                class OffTest {
                    @org.junit.jupiter.api.Disabled
                    @org.junit.jupiter.api.Test
                    void never() { }
                }
                """);
        project.write("src/test/java/demo/SlowTest.java", """
                package demo;
                @org.junit.jupiter.api.Tag("slow")
                class SlowTest {
                    @org.junit.jupiter.api.Test
                    void never() { }
                }
                """);
        commitAndList();
        Map<String, Object> tests = Map.of(":test", List.of("demo.OffTest", "demo.SlowTest"));
        project.run(RECORD_PART, COLLECT, part(tests));
        assertEquals(Set.of("demo.OffTest"), project.reports("test"));
        assertTrue(refused(tests, "-Plose=all").contains(":test started 2 test JVMs, and only 0 of them left a usable "
                + "shard."));
        assertTrue(refused(tests, "-Plose=one").contains(":test started 2 test JVMs, and only 1 of them left a usable "
                + "shard."));

        String complete = TestProject.failure(project.fail("testGateMergeCoverage", COLLECT, "-Plose=all"));
        assertTrue(complete.contains(":test started 4 test JVMs, and only 0 of them left a usable shard."), complete);
        assertFalse(project.exists(".test-gate/baseline/receipt.json"));
        project.run("testGateMergeCoverage", COLLECT);
    }

    /** No task of the gate runs, and a build from the configuration cache does not come to the plugin. */
    @Test
    void aCompileErrorLeavesNoEarlierPart() throws Exception {
        listed("test { useJUnitPlatform() }\n");
        String[] record = {RECORD_PART, COLLECT, part(Map.of(":test", List.of("demo.CountTest")))};
        project.run(record);
        project.write(RealEngineResultsTest.WORD, "no Java");
        BuildResult compiler = project.fail(record);
        assertTrue(compiler.getOutput().contains("Reusing configuration cache."), compiler.getOutput());
        assertEquals(FAILED, compiler.task(":compileJava").getOutcome());
        assertFalse(project.exists(RECEIPT));
        assertFalse(project.exists(COVERAGE));
    }

    @Test
    void aBuildThatFailsBeforeItsFirstTaskLeavesNoEarlierPart() throws Exception {
        listed("test { useJUnitPlatform() }\n");
        String part = part(Map.of(":test", List.of("demo.CountTest")));
        project.run(RECORD_PART, COLLECT, part);
        project.run(RECORD_PART, COLLECT, part, "--dry-run");
        assertTrue(project.exists(RECEIPT));
        BuildResult excluded = project.fail(RECORD_PART, COLLECT, part, "-x", "test");
        assertEquals(List.of(), excluded.getTasks());
        assertFalse(project.exists(RECEIPT));
        assertFalse(project.exists(COVERAGE));
    }

    /** WordTest never ran. A test class without a test in the reports is accepted, so only the state shows it. */
    @Test
    void aStateThatChangesAfterTheTestsLeavesNoPart() throws Exception {
        listed("""
                test { useJUnitPlatform() }
                def state = layout.buildDirectory.file('test-gate/run.json')
                if (providers.gradleProperty('change').present) {
                    test.doLast {
                        def json = new groovy.json.JsonSlurper().parse(state.get().asFile)
                        json.part.tests[':test'].given << 'demo.WordTest'
                        json.part.tests[':test'].others = []
                        state.get().asFile.text = groovy.json.JsonOutput.toJson(json)
                    }
                }
                """);
        Map<String, Object> tests = Map.of(":test", List.of("demo.CountTest"));
        project.run(RECORD_PART, COLLECT, part(tests));
        String failure = refused(tests, "-Pchange");
        assertTrue(failure.contains("run.json changed while the build ran"), failure);
        assertEquals(Set.of("demo.CountTest"), project.reports("test"));
    }

    @Test
    void aTaskOfWhichThePartHasNothingStillComparesItsSetup() throws Exception {
        listed(SECOND_TASK);
        Map<String, Object> tests = Map.of(":test", "*");
        project.run(RECORD_PART, COLLECT, part(tests));
        assertEquals(Set.of(), project.reports("againTest"));

        String disabled = refused(tests, "-Poff");
        assertTrue(disabled.contains("testGateRecordPart cannot accept this run: :againTest did not compare itself with "
                + "the recording in this build."), disabled);
        String changed = refused(tests, "-Plate");
        assertTrue(changed.contains("The class path of :againTest changed while the build ran: data"), changed);
    }

    /** The file is wrong before a test runs, and the part of an earlier build is gone. */
    @Test
    void aPartFileThatDoesNotFitThisCheckoutStopsTheBuildBeforeItsTests() throws Exception {
        listed(SECOND_TASK);
        project.run(RECORD_PART, COLLECT, part(Map.of(":test", List.of("demo.CountTest"))));
        assertTrue(project.exists(RECEIPT));

        BuildResult result = project.fail(RECORD_PART, COLLECT, part(Map.of(":test", List.of("demo.GoneTest"))));
        assertEquals(FAILED, result.task(":testGatePrepareRecording").getOutcome());
        assertNull(result.task(":test"));
        String failure = TestProject.failure(result);
        assertTrue(failure.contains("Configuration error (testGatePart): "), failure);
        assertTrue(failure.contains("does not have demo.GoneTest of :test"), failure);
        assertFalse(project.exists(RECEIPT));
        assertFalse(project.exists(COVERAGE));

        BuildResult missing = project.fail(RECORD_PART, COLLECT, "-PtestGatePart=none.json");
        assertTrue(TestProject.failure(missing).contains("Configuration error (testGatePart): "), missing.getOutput());
        assertNull(missing.task(":test"));

        project.write("notes.txt", "not committed");
        String dirty = refused(Map.of(":test", "*"));
        assertTrue(dirty.contains("clean working tree"), dirty);
    }

    @Test
    void aFailedTestAndAKilledTestJvmLeaveNoPart() throws Exception {
        project = RealEngineSplitRecordingTest.project(directory, "test { useJUnitPlatform() }\n");
        project.write("src/test/java/demo/HowTest.java", """
                package demo;
                import java.nio.file.Files;
                import java.nio.file.Path;
                class HowTest {
                    @org.junit.jupiter.api.Test
                    void ends() throws Exception {
                        String how = Files.readString(Path.of("build/how"));
                        if (how.equals("halt")) {
                            Runtime.getRuntime().halt(0);
                        }
                        org.junit.jupiter.api.Assertions.assertEquals("green", how);
                    }
                }
                """);
        commitAndList();
        Map<String, Object> tests = Map.of(":test", List.of("demo.CountTest", "demo.HowTest"));
        project.write("build/how", "green");
        project.run(RECORD_PART, COLLECT, part(tests));
        assertTrue(project.exists(RECEIPT));
        for (String how : List.of("red", "halt")) {
            project.write("build/how", how);
            refused(tests);
            // No other step takes the task for finished.
            refused(tests, "--continue");
        }
        project.write("build/how", "green");
        project.run(RECORD_PART, COLLECT, part(tests));
        assertTrue(project.exists(RECEIPT));
    }

    /** The class carries no annotation that the gate knows, and a test engine of the project runs it by its name. */
    @Test
    void testsThatTheGateDoesNotKnowNeedTheWholeTask() throws Exception {
        project = RealEngineSplitRecordingTest.project(directory, """
                dependencies { testImplementation 'org.junit.platform:junit-platform-engine' }
                test { useJUnitPlatform() }
                """);
        project.write("src/test/java/demo/ByName.java", """
                package demo;
                class ByName {
                    static void check() { org.junit.jupiter.api.Assertions.assertEquals(2, new Count().of("ab")); }
                }
                """);
        project.write("src/test/resources/META-INF/services/org.junit.platform.engine.TestEngine", "demo.NameEngine\n");
        project.write("src/test/java/demo/NameEngine.java", """
                package demo;
                import org.junit.platform.engine.*;
                import org.junit.platform.engine.discovery.ClassSelector;
                import org.junit.platform.engine.support.descriptor.*;
                public class NameEngine implements TestEngine {
                    static class Node extends AbstractTestDescriptor {
                        private final Type type;
                        Node(UniqueId id, String name, TestSource source, Type type) {
                            super(id, name, source);
                            this.type = type;
                        }
                        @Override public Type getType() { return type; }
                    }
                    @Override public String getId() { return "by-name"; }
                    @Override public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId id) {
                        EngineDescriptor engine = new EngineDescriptor(id, "By name");
                        for (ClassSelector selector : request.getSelectorsByType(ClassSelector.class)) {
                            if (selector.getClassName().equals("demo.ByName")) {
                                UniqueId ofClass = id.append("class", "demo.ByName");
                                Node type = new Node(ofClass, "ByName", ClassSource.from("demo.ByName"),
                                        TestDescriptor.Type.CONTAINER);
                                type.addChild(new Node(ofClass.append("method", "check"), "check",
                                        MethodSource.from("demo.ByName", "check"), TestDescriptor.Type.TEST));
                                engine.addChild(type);
                            }
                        }
                        return engine;
                    }
                    @Override public void execute(ExecutionRequest request) {
                        run(request.getRootTestDescriptor(), request.getEngineExecutionListener());
                    }
                    private static void run(TestDescriptor node, EngineExecutionListener listener) {
                        listener.executionStarted(node);
                        if (node.isTest()) {
                            ByName.check();
                        }
                        node.getChildren().forEach(child -> run(child, listener));
                        listener.executionFinished(node, TestExecutionResult.successful());
                    }
                }
                """);
        commitAndList();
        // The gate does not know what the engine inherits from the library, so it may be a test.
        assertEquals(Map.of(":test", List.of("demo.CountTest", "demo.NameEngine", "demo.WordTest")),
                project.json("build/test-gate/tests.json").get("tests"));
        String failure = refused(Map.of(":test", List.of("demo.CountTest")));
        assertTrue(failure.contains("Test class demo.ByName of :test ran, but it was not given to this part."), failure);
        assertTrue(failure.contains("Give the whole task to one part (\"*\")."), failure);

        project.run(RECORD_PART, COLLECT, part(Map.of(":test", "*")));
        assertTrue(project.reports("test").contains("demo.ByName"));
        Files.createDirectories(directory.resolve("parts"));
        Files.move(project.directory.resolve("build/test-gate/part"), directory.resolve("parts/all"));
        project.run(RealEngineSplitRecordingTest.MERGE_PARTS, "-PtestGateTests=build/test-gate/tests.json",
                "-PtestGateParts=" + directory.resolve("parts"));
        assertTrue(project.read(".test-gate/baseline/coverage.json").contains("demo.ByName"));
    }
}
