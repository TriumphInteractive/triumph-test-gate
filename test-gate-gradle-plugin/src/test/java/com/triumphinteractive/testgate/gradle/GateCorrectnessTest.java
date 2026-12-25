package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GateCorrectnessTest {
    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";
    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";

    @TempDir
    Path directory;

    private TestProject fixture(String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    private void breakCircle(TestProject project) {
        project.write(CIRCLE, project.read(CIRCLE).replace("Math.PI", "3.0"));
    }

    private void expectRed(TestProject project, String... args) {
        BuildResult result = project.runner(args).run();
        String output = result.getOutput();
        String reports = project.reports("test").toString();
        boolean passed = project.passed();
        BuildResult control = project.fail("test", "--tests", "*CircleTest");
        assertTrue(project.read("build/test-results/test/TEST-com.example.shapes.CircleTest.xml")
                .contains("<failure"), control.getOutput());
        assertTrue(output.contains("BUILD FAILED") && !passed,
                () -> output + "\nreports=" + reports + ", passed=" + passed);
    }

    @Test
    void skippedCompilerCannotHideBrokenSource() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('skipCompile').isPresent()) {
                    compileJava.onlyIf { false }
                }
                """);
        project.run(MERGE, COLLECT);
        breakCircle(project);
        expectRed(project, VERIFY, "-PskipCompile");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "compileTestJava.enabled = false -> :compileTestJava",
            "processResources.onlyIf { false } -> :processResources",
            "def weave = tasks.register('weave') { outputs.dir('build/classes/java/main'); doLast { }; onlyIf { false } }; "
                    + "classes.dependsOn weave -> :weave"})
    void taskThatWritesClassesMustNotBeSkipped(String scenario) {
        String[] parts = scenario.split(" -> ");
        TestProject project = TestProject.java(directory, parts[0]);
        project.write("src/main/resources/a.txt", "a");
        for (int i = 0; i < 2; i++) {
            BuildResult result = project.fail(VERIFY);
            assertTrue(result.getOutput().contains("A condition skipped " + parts[1] + "."), result.getOutput());
            assertNull(result.task(":testGatePlan"));
        }
        BuildResult recording = project.fail(MERGE, COLLECT);
        assertTrue(recording.getOutput().contains("A condition skipped " + parts[1] + "."), recording.getOutput());
        assertFalse(project.exists(".test-gate/baseline/receipt.json"));
    }

    @Test
    void graphWaitsForTasksThatChangeClasses() {
        String weave = "def weave = tasks.register('weave') { mustRunAfter compileJava; "
                + "outputs.dir('build/classes/java/main'); def x = file('build/x'); doLast { x.text = 'x' } }\n";
        TestProject project = TestProject.java(directory, weave + "classes.dependsOn weave");
        BuildResult result = project.run(VERIFY);
        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(":weave") >= 0 && order.indexOf(":weave") < order.indexOf(":testGateGraph"),
                order.toString());

        project.write("build.gradle", project.read("build.gradle").replace("classes.dependsOn", "test.dependsOn"));
        BuildResult unordered = project.fail(VERIFY);
        assertTrue(unordered.getOutput().contains(":weave writes to the classes or resources"), unordered.getOutput());
    }

    @Test
    void taskWithoutWorkIsNotSkipped() {
        TestProject project = TestProject.java(directory, "");
        project.run(VERIFY, "--build-cache");
        BuildResult upToDate = project.run(VERIFY, "--build-cache");
        assertEquals(TaskOutcome.UP_TO_DATE, upToDate.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.NO_SOURCE, upToDate.task(":processResources").getOutcome());
        project.run("clean");
        assertEquals(TaskOutcome.FROM_CACHE, project.run(VERIFY, "--build-cache").task(":compileJava").getOutcome());
        assertTrue(project.passed());
    }

    @Test
    void compilerMustFailOnErrors() {
        BuildResult result = TestProject.java(directory, "compileJava.options.failOnError = false").fail(VERIFY);
        assertTrue(result.getOutput().contains("but its failOnError is false"), result.getOutput());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "test.exclude '**/CircleTest.class'",
            "test.exclude { it.name == 'CircleTest.class' }",
            "test.filter.excludeTestsMatching '*CircleTest'",
            "test.useJUnitPlatform { excludeEngines 'junit-jupiter' }"})
    void everyChangeOfTheDiscoveryRunsEverything(String script) throws Exception {
        TestProject project = fixture("if (providers.gradleProperty('fast').isPresent()) { " + script + " }");
        project.run(MERGE, COLLECT);
        BuildResult result = project.fail(VERIFY, "-Pfast");
        assertTrue(result.getOutput().contains("finds its tests in another way than in the baseline"),
                result.getOutput());
        assertTrue(result.getOutput().contains("TEST_NOT_EXECUTED: com.example.shapes.CircleTest"), result.getOutput());
        project.run(VERIFY);
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
    }

    @ParameterizedTest
    @ValueSource(strings = {VERIFY, MERGE})
    void actionMustNotChangeTheDiscovery(String task) {
        TestProject project = TestProject.java(directory, "test.doFirst { exclude '**/BetaTest.class' }");
        BuildResult result = project.fail(task, "-PtestGateCollect=" + task.equals(MERGE));
        assertTrue(result.getOutput().contains("The filters or the options of :test changed while the build ran"),
                result.getOutput());
    }

    /**
     * The checks of the gate are directly around the tests, so no other action runs between them: one that narrows
     * the task before the tests cannot put it back before the gate looks again.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "test.doFirst { exclude '**/BetaTest.class' }; test.doLast { excludes = [] } "
                    + "| The filters or the options of :test changed while the build ran",
            "test.doFirst { filter.excludeTestsMatching '*BetaTest' }; test.doLast { filter.excludePatterns = [] } "
                    + "| The filters or the options of :test changed while the build ran",
            "gradle.taskGraph.whenReady { test.doFirst { exclude '**/BetaTest.class' }; "
                    + "test.doLast { excludes = [] } } "
                    + "| The filters or the options of :test changed while the build ran"})
    void actionsCannotNarrowATaskAndPutItBack(String script, String message) {
        TestProject project = TestProject.java(directory, script);
        for (String task : List.of(VERIFY, MERGE)) {
            BuildResult result = project.fail(task, "-PtestGateCollect=" + task.equals(MERGE));
            assertTrue(result.getOutput().contains(message), result.getOutput());
            assertFalse(project.exists("build/test-gate/executions/test.txt"));
            assertFalse(project.passed());
            assertFalse(project.exists(".test-gate/baseline/receipt.json"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {VERIFY, MERGE})
    void actionMustNotHideClassesWithAClosure(String task) {
        TestProject project = TestProject.java(directory, "test.doFirst { exclude { it.name == 'BetaTest.class' } }");
        BuildResult result = project.fail(task, "-PtestGateCollect=" + task.equals(MERGE));
        assertTrue(result.getOutput().contains("The classes that :test looks at changed while the build ran"),
                result.getOutput());
    }

    @ParameterizedTest
    @ValueSource(strings = {VERIFY, MERGE})
    void actionMustNotChangeTheClassPath(String task, @TempDir Path outside) throws Exception {
        Path jar = outside.toRealPath().resolve("library.jar");
        Path other = outside.toRealPath().resolve("other.jar");
        jar(jar, "1");
        jar(other, "2");
        TestProject project = TestProject.java(directory, """
                def library = file('%s')
                def other = file('%s')
                dependencies { testRuntimeOnly files(library) }
                test.doFirst { library.bytes = other.bytes }
                """.formatted(jar.toString().replace('\\', '/'), other.toString().replace('\\', '/')));
        BuildResult result = project.fail(task, "-PtestGateCollect=" + task.equals(MERGE));
        assertTrue(result.getOutput().contains("The class path of :test changed while the build ran"),
                result.getOutput());
    }

    @Test
    void helperOfAnExcludedTestDoesNotHideThatTheTestIsBack() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('fast').isPresent()) {
                    test.exclude { it.name == 'CircleTest.class' }
                }
                """);
        String test = "src/test/java/com/example/shapes/CircleTest.java";
        project.write(test, project.read(test).replace("class CircleTest {",
                "class CircleTest {\n    static class Helper { }\n"));
        assertEquals(0, new ProcessBuilder("git", "-c", "core.autocrlf=false", "-c", "user.name=test", "-c",
                "user.email=test@example.com", "commit", "-q", "-a", "-m", "Add a helper")
                .directory(directory.toFile()).inheritIO().start().waitFor());
        project.run(MERGE, COLLECT, "-Pfast");
        assertFalse(project.reports("test").contains("com.example.shapes.CircleTest"));
        breakCircle(project);
        expectRed(project, VERIFY);
    }

    @Test
    void changedLibraryOutsideOfTheRepositoryRunsEverything(@TempDir Path outside) throws Exception {
        String jar = outside.toRealPath().resolve("library.jar").toString().replace('\\', '/');
        jar(Path.of(jar), "1");
        TestProject project = fixture("dependencies { testRuntimeOnly files('" + jar + "') }");
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertFalse(project.read(".test-gate/baseline/coverage.json").contains("test-gate-runtime"));

        jar(Path.of(jar), "2");
        BuildResult result = project.run(VERIFY);
        assertEquals("FULL", project.json("build/test-gate/selection.json").get("decision"));
        assertTrue(result.getOutput().contains("differs from the baseline: library.jar."), result.getOutput());
    }

    private static void jar(Path file, String content) throws Exception {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(file))) {
            jar.putNextEntry(new JarEntry("example.properties"));
            jar.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void classExcludedFromRecordingMustRunWhenFilterIsRemoved() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('fast').isPresent()) {
                    test.exclude '**/CircleTest.class'
                }
                """);
        project.run(MERGE, COLLECT, "-Pfast");
        assertFalse(project.reports("test").contains("com.example.shapes.CircleTest"));
        breakCircle(project);
        expectRed(project, VERIFY);
    }

    @Test
    void skippedRecordingTaskCannotRefreshBaselineWithEmptyInventory() throws Exception {
        TestProject project = fixture("""
                tasks.register('smoke', Test) {
                    useJUnitPlatform()
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    include '**/TriangleTest.class'
                }
                if (providers.gradleProperty('skipTests').isPresent()) {
                    test.onlyIf { false }
                }
                """);
        project.run(MERGE, COLLECT);
        assertFalse(project.reports("test").isEmpty());
        BuildResult second = project.runner(MERGE, COLLECT, "-PskipTests").run();
        assertEquals(TaskOutcome.SKIPPED, second.task(":test").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, second.task(":smoke").getOutcome());
        assertTrue(second.getOutput().contains("BUILD FAILED"),
                () -> second.getOutput() + "\n" + project.read(".test-gate/baseline/coverage.json"));
    }

    @Test
    void gateRunDeletesOnlyTestReports() {
        TestProject project = TestProject.java(directory, "test.reports.junitXml.outputLocation = file('reports')");
        project.write("reports/coverage.xml", "<coverage/>");
        project.write("reports/TEST-old.xml", "<testsuite/>");
        project.run("testGateVerify");
        assertFalse(project.exists("reports/TEST-old.xml"));
        assertTrue(project.exists("reports/coverage.xml"), "the gate deleted coverage.xml");
    }

    @Test
    void recordingKeepsTheClassPathOrder() throws Exception {
        TestProject project = TestProject.java(directory, "test.classpath = files('first.jar') + test.classpath");
        jar(directory.resolve("first.jar"), "1");
        project.write("src/test/resources/example.properties", "2");
        project.test("test", "ResourceTest", """
                try (var in = getClass().getResourceAsStream("/example.properties")) {
                    org.junit.jupiter.api.Assertions.assertEquals('1', (char) in.read());
                }
                """);
        project.run("test");
        BuildResult recorded = project.runner("test", COLLECT).run();
        assertEquals(TaskOutcome.SUCCESS, recorded.task(":test").getOutcome(),
                () -> project.read("build/test-results/test/TEST-demo.ResourceTest.xml"));
    }
}
