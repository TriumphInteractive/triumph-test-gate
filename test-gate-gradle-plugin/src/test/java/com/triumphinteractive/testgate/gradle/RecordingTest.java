package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingTest {

    private static final String BASELINE = ".test-gate/baseline/";

    @TempDir
    Path directory;

    @Test
    void onlyRecordingWorkersReceiveTheCallbacksThatAllThreeCommandsCheck() {
        TestProject project = TestProject.java(directory, """
                testGate {
                    policy { perCallCallbacks = ['x.y.Type.*', 'a.b.Type.method', 'x.y.Type.*'] }
                }
                """);
        project.test("test", "CallbacksTest", """
                String expected = Boolean.getBoolean("testgate.record") ? "a.b.Type.method,x.y.Type.*" : null;
                org.junit.jupiter.api.Assertions.assertEquals(expected, System.getProperty("testgate.perCallCallbacks"));
                """);
        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        project.runTwice("testGateVerify");
        project.run("test");
        List<String> names = List.of("a.b.Type.method", "x.y.Type.*");
        assertEquals(names, ((Map<?, ?>) project.request("plan").get("policy")).get("perCallCallbacks"));
        for (String command : List.of("merge", "verify")) {
            assertEquals(Map.of("perCallCallbacks", names), project.request(command).get("policy"));
        }
        // The engine makes the toolchain key of the list itself. The stub refuses a request that has it.
        for (String command : List.of("plan", "merge", "verify")) {
            assertFalse(((Map<?, ?>) project.request(command).get("toolchain")).containsKey("policy.perCallCallbacks"));
        }
    }

    /**
     * The engine gets the list of a recording only with the merge, after the tests, and the recorder gets it as one
     * text with commas. So the plugin refuses an entry that the engine would refuse before a test of the recording
     * runs. A gate run leaves the answer to the engine, which gives it before the tests.
     */
    @Test
    void aMalformedCallbackStopsARecordingBeforeItsTests() {
        TestProject project = TestProject.java(directory, """
                testGate.policy.perCallCallbacks = [providers.gradleProperty('contract').get()]
                """);
        project.test("test", "CallbacksTest", "");
        for (String malformed : List.of("a.b.Type.method,x.y.Other.*", "a.b.Type.class", " a.b.Type.method",
                "method")) {
            BuildResult failure = project.fail("testGateMergeCoverage", "-PtestGateCollect=true",
                    "-Pcontract=" + malformed);
            assertTrue(failure.getOutput().contains("testGate.policy.perCallCallbacks has the entry '" + malformed
                    + "', which is not the binary name of a type, a dot, and a method name or *"), failure.getOutput());
            assertNull(failure.task(":test"));
            assertFalse(project.exists(BASELINE + "coverage.json"));
        }
        project.run("testGateVerify", "-Pcontract=a.b.Type.class");
        assertEquals(List.of("a.b.Type.class"),
                ((Map<?, ?>) project.request("plan").get("policy")).get("perCallCallbacks"));
    }

    @Test
    void aWorkerCannotOverrideTheRecordingPolicy() {
        TestProject project = TestProject.java(directory, "test.jvmArgs '@build/options'");
        project.write("build/options", "-Dtestgate.perCallCallbacks=x.y.Secret.*");
        String failure = project.fail("testGateMergeCoverage", "-PtestGateCollect=true").getOutput();
        assertTrue(failure.contains("Use testGate.policy.perCallCallbacks"), failure);
        assertFalse(failure.contains("x.y.Secret"), failure);
        assertFalse(project.exists(BASELINE + "coverage.json"));
    }

    @Test
    void recordsEveryTaskIntoABaseline() {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                """);
        project.test("integrationTest", "FlowTest", "new Calculator();");

        BuildResult result = project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true", "--parallel");

        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(project.exists(BASELINE + "graph.json"));
        assertTrue(project.exists(BASELINE + "receipt.json"));
        // Two shards although two builds ran: the first ones are gone.
        Map<?, ?> shards = (Map<?, ?>) project.json(BASELINE + "coverage.json").get("shards");
        assertEquals(2, shards.size());
        for (Object shard : shards.values()) {
            List<?> classes = (List<?>) ((Map<?, ?>) shard).get("classes");
            // The suite gets the project as a jar from Gradle, but must be recorded from the class directory.
            assertTrue(classes.contains("demo/Calculator"), shard.toString());
        }
        List<String> listed = project.read("build/test-gate/recording/integrationTest-classes.txt").lines()
                .map(line -> line.replace('\\', '/').replaceAll(".*/classes/", "")).toList();
        assertEquals(List.of("java/main", "java/integrationTest", "java/test"), listed);
    }

    /** The test JVMs share a file beside the list. A directory in its place shows that the build takes the old one away. */
    @Test
    void whatTheTestJvmsOfAnEarlierRecordingSharedIsGone() throws Exception {
        TestProject project = TestProject.java(directory, "");
        Path shared = directory.resolve("build/test-gate/recording/test-classes.txt.supertypes");
        Files.createDirectories(shared);
        Path temporary = Files.writeString(shared.resolveSibling("test-classes.txt.supertypes.tmp"), "old");

        project.run("testGateMergeCoverage", "-PtestGateCollect=true");

        // The recorder may have written a new file.
        assertFalse(Files.isDirectory(shared));
        assertFalse(Files.exists(temporary));
    }

    @Test
    void recorderIsAbsentWithoutTheProperty() {
        TestProject project = TestProject.java(directory, """
                test { doFirst { println 'cp=' + classpath.files*.name + allJvmArgs } }
                """);
        assertFalse(project.run("test").getOutput().contains("test-gate-runtime"));
        assertFalse(project.run("testGateVerify").getOutput().contains("test-gate-runtime"));
        assertNull(project.run("test", "-PtestGateCollect=false").task(":testGatePrepareRecording"));
    }

    @Test
    void keepsForksAndTheJacocoPlugin() {
        TestProject project = new TestProject(directory);
        project.build("id 'java'\nid 'com.triumphinteractive.test-gate'\nid 'jacoco'", TestProject.JUNIT
                + "test { forkEvery = 1; maxParallelForks = 2 }");
        project.test("test", "AlphaTest", "");
        project.test("test", "BetaTest", "");
        project.write("build/test-gate/shards/worker-1-1.json", "stale");
        project.write("build/test-results/test/TEST-demo.OldTest.xml", "stale");
        project.run("testGateMergeCoverage", "-PtestGateCollect");
        assertEquals(2, ((Map<?, ?>) project.json(BASELINE + "coverage.json").get("shards")).size());
        assertTrue(project.exists("build/jacoco/test.exec"));
    }

    @Test
    void neverReusesResults() {
        TestProject project = TestProject.java(directory, "");
        project.run("test", "--build-cache");
        for (int i = 0; i < 2; i++) {
            BuildResult result = project.run("test", "-PtestGateCollect=true", "--build-cache");
            assertEquals(SUCCESS, result.task(":test").getOutcome());
        }
        assertEquals(SUCCESS, project.run("test").task(":test").getOutcome());
    }

    @Test
    void redRunIsNotABaselineAndKeepsTheOldOne() {
        TestProject project = TestProject.java(directory, "test { ignoreFailures = true }");
        project.write(BASELINE + "receipt.json", "old");
        project.write("stub/exit-merge", "2");
        BuildResult merge = project.fail("testGateMergeCoverage", "-PtestGateCollect=true");
        assertTrue(merge.getOutput().contains("The test gate failed (merge)"), merge.getOutput());
        assertEquals("old", project.read(BASELINE + "receipt.json"));

        project.test("test", "BetaTest", "throw new AssertionError();");
        BuildResult red = project.fail("testGateMergeCoverage", "-PtestGateCollect=true");
        assertNull(red.task(":testGateMergeCoverage"));
        assertEquals("old", project.read(BASELINE + "receipt.json"));
    }

    @Test
    void rejectsCommandLinesThatCannotGiveABaseline() {
        TestProject project = TestProject.java(directory, "");
        Map<String, List<String>> rejected = Map.of(
                "does not work together with the test gate: :test would run only [*AlphaTest]",
                List.of("test", "--tests", "*AlphaTest", "-PtestGateCollect=true"),
                ":test is a dry run and would not execute any test",
                List.of("test", "--test-dry-run", "-PtestGateCollect=true"),
                "testGateMergeCoverage needs -PtestGateCollect=true",
                List.of("testGateMergeCoverage"),
                "do not work in one build",
                List.of("testGateVerify", "-PtestGateCollect=true"),
                "The test gate needs :test, which -x excludes",
                List.of("testGateMergeCoverage", "-x", "test", "-PtestGateCollect=true"),
                "-PtestGateCollect must be true or false, not 'yes'",
                List.of("test", "-PtestGateCollect=yes"));
        rejected.forEach((message, arguments) -> {
            BuildResult result = project.fail(arguments.toArray(String[]::new));
            assertTrue(result.getOutput().contains(message), result.getOutput());
        });
    }

    @Test
    void refusesOwnArchivesThatTheRecorderCannotMap() {
        TestProject project = TestProject.java(directory, """
                def bundle = tasks.register('bundle', Jar) {
                    archiveClassifier = 'bundle'
                    from sourceSets.main.output
                }
                test { classpath = files(bundle) + classpath }
                """);
        BuildResult result = project.fail("test", "-PtestGateCollect=true");
        assertTrue(result.getOutput().contains("which this project builds itself"), result.getOutput());
    }

    /** Only archives that the build makes anyway are looked at. Gradle configures the others when they are needed. */
    @Test
    void recordingConfiguresNoArchiveTaskThatDoesNotRun() {
        TestProject project = TestProject.java(directory, """
                tasks.register('docsZip', Zip) { throw new GradleException('configured an archive that does not run') }
                """);
        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        assertTrue(project.exists(BASELINE + "receipt.json"));
    }

    @Test
    void testJvmGetsTheRecorderAndNoOtherModule() {
        TestProject project = TestProject.java(directory, "");
        project.build("id 'java'\nid 'com.triumphinteractive.test-gate.grails'",
                TestProject.JUNIT + "test { doLast { println 'cp=' + classpath.files*.name } }");
        String output = project.run("test", "-PtestGateCollect=true").getOutput();
        String classpath = output.lines().filter(line -> line.startsWith("cp=")).findFirst().orElseThrow();
        Set<String> ours = new TreeSet<>();
        for (String name : classpath.substring(4, classpath.length() - 1).split(", ")) {
            if (name.startsWith("test-gate-")) {
                ours.add(name.replace("-" + TestProject.VERSION + ".jar", ""));
            }
        }
        assertEquals(Set.of("test-gate-runtime"), ours);
        assertFalse(project.run("test").getOutput().contains("test-gate-"), "nothing without recording");
    }

    /**
     * The recorder cannot tell test classes apart that run at the same time in one JVM. The settings of the user
     * stay what the engine compares, so a gate run after the recording finds them unchanged.
     */
    @Test
    void recordingRunsParallelJupiterClassesOneAfterTheOther() {
        String parallel = "junit.jupiter.execution.parallel.enabled";
        TestProject project = TestProject.java(directory, """
                test {
                    systemProperty '%1$s', 'true'
                    // As a plugin does that sets options of the test JVM late. Ours must still be the last one.
                    doFirst { jvmArgumentProviders.add({ ['-Dother.option=true'] } as CommandLineArgumentProvider) }
                }
                """.formatted(parallel));
        project.write("src/test/resources/junit-platform.properties", parallel + """
                =true
                junit.jupiter.execution.parallel.mode.default=concurrent
                junit.jupiter.execution.parallel.mode.classes.default=concurrent
                junit.jupiter.execution.parallel.config.strategy=fixed
                junit.jupiter.execution.parallel.config.fixed.parallelism=2
                """);
        // Writes how many test classes were running at once, and waits a while for the other one.
        project.write("src/test/java/demo/Running.java", """
                package demo;
                class Running {
                    private static final java.util.concurrent.atomic.AtomicInteger NOW =
                            new java.util.concurrent.atomic.AtomicInteger();
                    static void record(String name) throws Exception {
                        int most = NOW.incrementAndGet();
                        for (int i = 0; i < 150 && most < 2; i++) {
                            Thread.sleep(10);
                            most = Math.max(most, NOW.get());
                        }
                        Thread.sleep(200);
                        NOW.decrementAndGet();
                        java.nio.file.Files.writeString(java.nio.file.Path.of("build/running-" + name), "" + most);
                    }
                }
                """);
        project.test("test", "AlphaTest", "Running.record(\"alpha\");");
        project.test("test", "BetaTest", "Running.record(\"beta\");");

        project.run("test");
        assertEquals("2", project.read("build/running-alpha"), "the tests of this project run in parallel");

        BuildResult recording = project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        assertEquals("1", project.read("build/running-alpha"));
        assertEquals("1", project.read("build/running-beta"));
        assertTrue(recording.getOutput().contains("The recording of :test turns parallel execution of JUnit Jupiter "
                + "off (" + parallel + "=false)"), recording.getOutput());

        project.run("testGateVerify");
        assertEquals("2", project.read("build/running-alpha"));
        assertEquals(setup(project, "merge"), setup(project, "plan"));
        assertEquals("[\"systemProperty: " + parallel + "=true\"]",
                ((Map<?, ?>) setup(project, "plan").get("discovery")).get("junitOptions"));
    }

    /** Other engines than Jupiter keep their parallel classes, and the recorder reports them. */
    @Test
    void overlappingTestClassesComeWithAdvice() {
        TestProject project = TestProject.java(directory, "");
        project.write("stub/exit-merge", "2");
        project.write("stub/stderr-merge", "Test classes overlapped: demo.AlphaTest, demo.BetaTest");

        String output = project.fail("testGateMergeCoverage", "-PtestGateCollect=true").getOutput();

        String failure = output.substring(output.indexOf("* What went wrong:"));
        assertTrue(failure.contains("Test classes overlapped: demo.AlphaTest, demo.BetaTest"), output);
        assertTrue(failure.contains("only while recording: test JVMs of a recording have the system property "
                + "testgate.record=true"), output);
        assertFalse(project.exists(BASELINE + "coverage.json"));
    }

    private static Map<?, ?> setup(TestProject project, String command) {
        return (Map<?, ?>) ((Map<?, ?>) project.request(command).get("testTasks")).get(":test");
    }
}
