package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.NO_SOURCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A change of the test setup alone, with the sources at the commit of the recording. */
class RealEngineSetupTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";

    @TempDir
    Path directory;

    private TestProject project(String script) throws IOException {
        TestProject project = TestProject.published(directory);
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        project.write("settings.gradle", "pluginManagement { repositories { " + repository + " } }\n"
                + "rootProject.name = 'setup'\n");
        project.write(".gitignore", "build/\n.gradle/\n");
        project.write("build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate' version '%s'
                }
                repositories { %s; mavenCentral() }
                testing.suites.test.useJUnitJupiter('%s')
                """.formatted(TestProject.VERSION, repository, System.getProperty("testgate.junit")) + script);
        return project;
    }

    private static BuildResult fullAndRed(TestProject project, String... arguments) {
        BuildResult result = project.fail(arguments);
        assertTrue(result.getOutput().contains("TEST_FAILED"), result.getOutput());
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"), RealEngineSelectionTest.codes(project, SELECTION));
        assertFalse(project.passed());
        return result;
    }

    @Test
    void aRecordingPolicyRequiresAnEngineThatCanBindIt() throws Exception {
        TestProject project = project("""
                testGate.policy.perCallCallbacks = [providers.gradleProperty('contract').getOrElse('a.b.Type.method')]
                """);
        project.test("test", "CallbacksTest", """
                if (Boolean.getBoolean("testgate.record")) {
                    org.junit.jupiter.api.Assertions.assertEquals("a.b.Type.method",
                            System.getProperty("testgate.perCallCallbacks"));
                }
                """);
        RealEngineClassPathTest.commit(directory);
        // Until the engine with RecordingPolicy is merged, the strict request reader must refuse the option.
        // Then record, verify SCOPED twice, and require FULL (TOOLCHAIN_MISMATCH) with -Pcontract=a.b.Type.*.
        String failure = project.fail(MERGE, COLLECT).getOutput();
        assertTrue(failure.contains("Unknown members") && failure.contains("policy"), failure);
        assertFalse(project.exists(".test-gate/baseline/coverage.json"));
    }

    @Test
    void aSuiteCanRunTestClassesCompiledByAnotherProject() throws Exception {
        TestProject project = project("""
                evaluationDependsOn(':shared')
                def suite = project(':shared').sourceSets.test
                test {
                    testClassesDirs = suite.output.classesDirs
                    classpath = files(suite.output, sourceSets.main.output, suite.runtimeClasspath)
                }
                """);
        project.append("settings.gradle", "include 'shared'\n");
        project.write("shared/build.gradle", """
                plugins { id 'java-library' }
                repositories { mavenCentral() }
                testing.suites.test.useJUnitJupiter('%s')
                if (providers.gradleProperty('skip').present) { compileTestJava.enabled = false }
                """.formatted(System.getProperty("testgate.junit")));
        project.write("shared/src/test/java/demo/SharedTest.java", """
                package demo;
                class SharedTest {
                    @org.junit.jupiter.api.Test void works() {}
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.runTwice(":testGateVerify");
        assertTrue(project.reports("test").contains("demo.SharedTest"));
        assertTrue(project.passed());
        String output = project.fail(":testGateVerify", "-Pskip").getOutput();
        assertTrue(output.contains("A condition skipped :shared:compileTestJava"), output);
    }

    @Test
    void optedInSystemPropertyChangesTheVerdict() throws Exception {
        TestProject project = project("""
                testGate.comparedSystemProperties = ['spring.profiles.active']
                test {
                    systemProperty 'spring.profiles.active', providers.gradleProperty('profile').getOrElse('one')
                    systemProperty 'junit.demo', 'on'
                    systemProperty 'demo.token', 'synthetic-private'
                }
                """);
        project.test("test", "ProfileTest", """
                org.junit.jupiter.api.Assertions.assertEquals("one", System.getProperty("spring.profiles.active"));
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        String output = project.runTwice(VERIFY, "--info").getOutput();
        assertEquals("SCOPED", project.json(SELECTION).get("decision"));
        List<String> notes = output.lines().filter(line -> line.contains("Test system properties not compared")).toList();
        assertEquals(List.of("Test system properties not compared: [demo.token]"), notes);
        for (String file : List.of(".test-gate/baseline/coverage.json", "build/test-gate/run.json",
                "build/tmp/testGatePlan/request.json", "build/tmp/testGateMergeCoverage/request.json")) {
            String text = project.read(file);
            assertTrue(text.contains("spring.profiles.active"), file);
            assertFalse(text.contains("synthetic-private"), file);
        }
        fullAndRed(project, VERIFY, "-Pprofile=two");
        assertTrue(fullAndRed(project, VERIFY, "-Pprofile=two").getOutput().contains("Reusing configuration cache."));
    }

    @Test
    void secondPatternInAQuotedOptionEnablesAFailingTest() throws Exception {
        TestProject project = project("test.jvmArgs '@build/extra.args'");
        project.write("src/test/java/demo/StatusTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                class StatusTest {
                    @Test void ready() {}
                    @Test @Disabled void deferred() { Assertions.fail("now enabled"); }
                }
                """);
        String line = "\"-Djunit.jupiter.conditions.deactivate=NoCondition, %s\" -Dsecret=\"%s\"\n";
        project.write("build/extra.args", line.formatted("OtherCondition", "synthetic secret"));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write("build/extra.args", line.formatted("OtherCondition", "another secret"));
        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"));
        project.write("build/extra.args", line.formatted("org.junit.*DisabledCondition", "another secret"));
        fullAndRed(project, VERIFY);
        assertTrue(project.fail(VERIFY).getOutput().contains("Reusing configuration cache."));
        for (String file : List.of(".test-gate/baseline/coverage.json", "build/test-gate/run.json", SELECTION)) {
            assertFalse(project.read(file).contains("secret"), file);
        }
    }

    @Test
    void aNamedModuleIsNoLongerNamedOnTheClassPath() throws Exception {
        TestProject project = project("""
                test.modularity.inferModulePath = !providers.gradleProperty('classpathOnly').present
                """);
        project.write("src/test/java/module-info.java", "open module demo.tests { requires org.junit.jupiter.api; }");
        project.test("test", "ModuleTest", "org.junit.jupiter.api.Assertions.assertTrue(getClass().getModule().isNamed());");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        fullAndRed(project, VERIFY, "-PclasspathOnly");
        assertTrue(project.fail(VERIFY, "-PclasspathOnly").getOutput().contains("Reusing configuration cache."));
    }

    @Test
    void workerLimitsKeepTheSelectionButTheDefaultCharsetCanChangeTestResults() throws Exception {
        TestProject project = project("""
                test {
                    defaultCharacterEncoding = providers.gradleProperty('encoding').getOrElse('UTF-8')
                    if (providers.gradleProperty('workers').present) {
                        maxHeapSize = '384m'
                        maxParallelForks = 2
                        forkEvery = 1
                    }
                }
                """);
        project.test("test", "CharsetTest", """
                org.junit.jupiter.api.Assertions.assertEquals(java.nio.charset.StandardCharsets.UTF_8,
                        java.nio.charset.Charset.defaultCharset());
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.runTwice(VERIFY, "-Pworkers");
        assertEquals("SCOPED", project.json(SELECTION).get("decision"));
        String output = fullAndRed(project, VERIFY, "-Pencoding=US-ASCII").getOutput();
        assertTrue(output.contains("defaultCharacterEncoding = 'UTF-8'"), output);
    }

    @Test
    void explicitDependencyCannotSupplyStaleTestData() throws Exception {
        TestProject project = project("""
                def data = layout.buildDirectory.dir('test-data')
                def skip = providers.gradleProperty('skip').present
                def stage = tasks.register('stageTestData', Sync) {
                    from 'build/inputs'
                    into data
                    onlyIf { !skip }
                }
                test.classpath += files(data)
                test.dependsOn stage
                testGatePlan.dependsOn stage
                testGatePrepareRecording.dependsOn stage
                def report = tasks.register('optionalReport') {
                    outputs.file(layout.buildDirectory.file('report.txt'))
                    onlyIf { false }
                }
                test.dependsOn report
                testGatePlan.dependsOn report
                testGatePrepareRecording.dependsOn report
                """);
        project.test("test", "DataTest", """
                try (var data = getClass().getResourceAsStream("/value.txt")) {
                    org.junit.jupiter.api.Assertions.assertEquals("works", new String(data.readAllBytes()));
                }
                """);
        project.write("build/inputs/value.txt", "works");
        project.write("build/report.txt", "stale, outside the class path");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.runTwice(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"));
        project.write("build/inputs/value.txt", "broken");
        for (String[] args : new String[][] {{VERIFY, "-Pskip"}, {MERGE, COLLECT, "-Pskip"}}) {
            for (int run = 0; run < 2; run++) {
                String output = project.fail(args).getOutput();
                assertTrue(output.contains("A condition skipped :stageTestData"), output);
                assertTrue(output.contains("builtBy"), output);
                assertEquals(run == 1, output.contains("Reusing configuration cache."), output);
            }
        }
        assertTrue(project.fail(VERIFY).getOutput().contains("TEST_FAILED"));
    }

    @Test
    void receiptMustCoverEveryTaskOfTheCheckingBuildButMayCoverMore() throws Exception {
        TestProject project = project("""
                testing.suites.register('integrationTest', JvmTestSuite) { useJUnitJupiter('%s') }
                if (providers.gradleProperty('units').present) {
                    testGate.testTasks = ['test']
                }
                """.formatted(System.getProperty("testgate.junit")));
        project.test("test", "UnitTest", "");
        project.test("integrationTest", "IntegrationTest", "");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY, "-Punits");
        assertTrue(RealEngineSelectionTest.codes(project, SELECTION).contains("TEST_TASK_MISSING"));
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        for (int run = 0; run < 2; run++) {
            String failure = project.fail("testGateCheckReceipt").getOutput();
            assertTrue(failure.contains("missing from the checked plan: [\":integrationTest\"]"), failure);
            assertFalse(failure.contains("Receipt accepted:"), failure);
            assertEquals(run == 1, failure.contains("Reusing configuration cache."));
        }
        String output = project.runTwice("testGateCheckReceipt", "-Punits").getOutput();
        assertTrue(output.contains("Test tasks covered by this receipt: [\":test\"]"), output);
        project.run(VERIFY);
        String all = project.runTwice("testGateCheckReceipt", "-Punits").getOutput();
        assertTrue(all.contains("Test tasks covered by this receipt: [\":integrationTest\",\":test\"]"), all);
    }

    @Test
    void emptySuiteReportsTheSetupProblemIfThereIsOne() throws Exception {
        TestProject project = project("""
                testing.suites {
                    integrationTest(JvmTestSuite) {
                        useJUnitJupiter('%s')
                        if (providers.gradleProperty('provider').present) {
                            targets.all {
                                testTask.configure {
                                    jvmArgumentProviders.add({ ['-Djunit.x=1'] } as CommandLineArgumentProvider)
                                }
                            }
                        }
                    }
                }
                """.formatted(System.getProperty("testgate.junit")));
        project.test("test", "UnitTest", "");
        RealEngineClassPathTest.commit(directory);
        assertEquals(NO_SOURCE, project.runTwice(VERIFY).task(":integrationTest").getOutcome());
        assertTrue(project.passed());
        for (int run = 0; run < 2; run++) {
            BuildResult failure = project.fail(VERIFY, "-Pprovider");
            assertEquals(NO_SOURCE, failure.task(":integrationTest").getOutcome());
            assertTrue(failure.getOutput().contains("An argument provider of :integrationTest"), failure.getOutput());
            assertEquals(run == 1, failure.getOutput().contains("Reusing configuration cache."));
        }
    }
}
