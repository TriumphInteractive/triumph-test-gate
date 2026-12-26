package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.gradle.tooling.BuildLauncher;
import org.gradle.tooling.CancellationTokenSource;
import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.ProjectConnection;
import org.gradle.util.GradleVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The published plugin, engine, and recorder with several projects and ways to run a build. */
class ProjectShapesTest {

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

    /** Adds files before the recording, which needs a clean working tree. */
    private void commit(Path repository) throws Exception {
        for (List<String> command : List.of(List.of("git", "init", "-q"),
                List.of("git", "-c", "core.autocrlf=false", "add", "-A"),
                List.of("git", "-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "x"))) {
            assertEquals(0, new ProcessBuilder(command).directory(repository.toFile()).inheritIO().start().waitFor());
        }
    }

    private static Object decision(TestProject project, String path) {
        return project.json(path + "build/test-gate/selection.json").get("decision");
    }

    private static void breakCircle(TestProject project) {
        project.write(CIRCLE, project.read(CIRCLE).replace("Math.PI", "3.0"));
    }

    private static final String TEST_OF = """
            package demo;
            class %sTest {
                @org.junit.jupiter.api.Test
                void works() { org.junit.jupiter.api.Assertions.assertEquals(1, %s.value()); }
            }
            """;

    private static String type(String name, String value) {
        return "package demo;\npublic class " + name + " {\n    public static int value() { return " + value + "; }\n}\n";
    }

    @Test
    void changeInTestFixturesSelectsTheirUsers() throws Exception {
        TestProject project = fixture("""
                apply plugin: 'java-test-fixtures'
                dependencies { testImplementation(testFixtures(project(':'))) }
                """);
        project.write("src/testFixtures/java/demo/Helper.java", type("Helper", "1"));
        project.write("src/test/java/demo/HelperTest.java", TEST_OF.formatted("Helper", "Helper"));
        commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertEquals(Set.of(), project.reports("test"));

        project.write("src/testFixtures/java/demo/Helper.java", type("Helper", "2"));
        BuildResult result = project.fail(VERIFY);
        assertTrue(result.getOutput().contains("TEST_FAILED: demo.HelperTest"), result.getOutput());
        assertEquals("SCOPED", decision(project, ""));
        assertEquals(Set.of("demo.HelperTest"), project.reports("test"));
    }

    @Test
    void changeInAnotherProjectRunsEverything() throws Exception {
        TestProject project = fixture("dependencies { implementation project(':lib') }");
        project.append("settings.gradle", "\ninclude 'lib'\n");
        String gated = project.read("build.gradle").replaceAll("(?m)^dependencies \\{ implementation project.*$", "");
        project.write("lib/build.gradle", gated);
        project.write("lib/src/main/java/demo/Part.java", type("Part", "1"));
        project.write("lib/src/test/java/demo/PartTest.java", TEST_OF.formatted("Part", "Part"));
        project.write("src/test/java/demo/WholeTest.java", TEST_OF.formatted("Whole", "Part"));
        commit(directory);
        // Each project records for itself, in one build.
        project.runTwice(MERGE, COLLECT);
        assertTrue(project.exists("lib/.test-gate/baseline/receipt.json"));
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project, ""));
        assertEquals("SCOPED", decision(project, "lib/"));
        // The baselines are the only change.
        commit(directory);
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project, ""));
        assertEquals("SCOPED", decision(project, "lib/"));

        project.write("lib/src/main/java/demo/Part.java", type("Part", "2"));
        BuildResult result = project.fail(VERIFY, "--continue");
        assertTrue(result.getOutput().contains("TEST_FAILED: demo.PartTest"), result.getOutput());
        assertTrue(result.getOutput().contains("TEST_FAILED: demo.WholeTest"), result.getOutput());
        assertEquals("FULL", decision(project, ""));
        assertEquals("SCOPED", decision(project, "lib/"));
    }

    @Test
    void changeInAnIncludedBuildOutsideOfTheRepositoryRunsEverything(@TempDir Path other) throws Exception {
        String included = other.toRealPath().toString().replace('\\', '/');
        Files.writeString(other.resolve("settings.gradle"), "rootProject.name = 'part'");
        Files.writeString(other.resolve("build.gradle"), "plugins { id 'java-library' }\ngroup = 'demo'\n"
                + "java.toolchain.languageVersion = JavaLanguageVersion.of(21)\n");
        Path source = Files.createDirectories(other.resolve("src/main/java/demo")).resolve("Part.java");
        Files.writeString(source, type("Part", "1"));
        TestProject project = fixture("dependencies { implementation 'demo:part' }");
        project.append("settings.gradle", "\nincludeBuild '" + included + "'\n");
        project.write("src/test/java/demo/WholeTest.java", TEST_OF.formatted("Whole", "Part"));
        commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project, ""));

        Files.writeString(source, type("Part", "2"));
        BuildResult result = project.fail(VERIFY);
        assertTrue(result.getOutput().contains("TEST_FAILED: demo.WholeTest"), result.getOutput());
        assertEquals("FULL", decision(project, ""));
        assertTrue(result.getOutput().contains("differs from the baseline: part.jar."), result.getOutput());
    }

    @Test
    void ignoredFailuresAndRepeatedRunsStayRed() throws Exception {
        TestProject project = fixture("test { ignoreFailures = true }");
        project.run(MERGE, COLLECT, "--build-cache");
        breakCircle(project);
        for (String option : List.of("--info", "--rerun", "--rerun-tasks")) {
            BuildResult result = project.fail(VERIFY, "--build-cache", option);
            assertTrue(result.getOutput().contains("TEST_FAILED"), result.getOutput());
            assertEquals("SCOPED", decision(project, ""));
            assertFalse(project.passed());
        }
        project.run("clean");
        BuildResult cached = project.fail(VERIFY, "--build-cache");
        assertEquals(TaskOutcome.FROM_CACHE, cached.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, cached.task(":test").getOutcome());
        assertTrue(cached.getOutput().contains("TEST_FAILED"), cached.getOutput());
    }

    /**
     * The tests can run on another Java than Gradle. And another Java than that of the recording is a reason to run
     * everything, with one reason, and no reason to compare the run with nothing: a test of the baseline that the
     * other Java leaves out fails the gate.
     */
    @Test
    void testsRunOnAnotherJavaVersionThanGradle() throws Exception {
        int current = Runtime.version().feature();
        int other = current == 21 ? 25 : 21;
        TestProject project = fixture("test { javaLauncher = javaToolchains.launcherFor { "
                + "languageVersion = JavaLanguageVersion.of(providers.gradleProperty('tests').getOrElse('" + other
                + "').toInteger()) } }");
        project.append("gradle.properties", "\norg.gradle.java.installations.auto-download=false\n");
        project.write("src/test/java/com/example/shapes/RuntimeTest.java", """
                package com.example.shapes;
                class RuntimeTest {
                    @org.junit.jupiter.api.Test
                    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(
                            named = "java.specification.version", matches = "%d")
                    void runsOnOneJavaOnly() { }
                }
                """.formatted(other));
        commit(directory);
        BuildResult probe = project.runner(MERGE, COLLECT).run();
        assumeTrue(!probe.getOutput().contains("Cannot find a Java installation"), "needs Java " + other);
        assertEquals(TaskOutcome.SUCCESS, probe.task(":" + MERGE).getOutcome(), probe.getOutput());
        Map<?, ?> tasks = (Map<?, ?>) project.json(".test-gate/baseline/coverage.json").get("testTasks");
        Map<?, ?> discovery = (Map<?, ?>) ((Map<?, ?>) tasks.get(":test")).get("discovery");
        assertTrue(((String) discovery.get("java")).startsWith(other + "."), discovery.toString());
        String circle = project.read(CIRCLE);
        breakCircle(project);
        assertTrue(project.fail(VERIFY).getOutput().contains("TEST_FAILED"));
        assertEquals("SCOPED", decision(project, ""));
        project.write(CIRCLE, circle);

        BuildResult skipped = project.fail(VERIFY, "-Ptests=" + current);

        assertEquals("FULL", decision(project, ""));
        // One reason for one difference: the Java of a task is among its settings, and not in the toolchain as well.
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"),
                RealEngineSelectionTest.codes(project, "build/test-gate/selection.json"));
        // Nothing else is wrong with the run: every test passes, and one of the baseline did not run.
        assertFalse(skipped.getOutput().contains("TEST_FAILED"), skipped.getOutput());
        assertTrue(skipped.getOutput().contains("NEW_SKIP: "), skipped.getOutput());
        assertTrue(skipped.getOutput().contains("com.example.shapes.RuntimeTest"), skipped.getOutput());
        assertFalse(project.passed());
    }

    /**
     * Which Java a task has is one of its settings, and nothing of the toolchain, so that a task with a new name is
     * not another toolchain. Two tasks that exchange theirs run everything.
     */
    @Test
    void twoTestTasksThatExchangeTheirJavaRunEverything() throws Exception {
        int other = Runtime.version().feature() == 21 ? 25 : 21;
        TestProject project = fixture("""
                def versions = [%d, %d]
                if (providers.gradleProperty('exchanged').isPresent()) {
                    versions = versions.reverse()
                }
                tasks.register('otherTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform()
                }
                test { javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(versions[0]) } }
                otherTest { javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(versions[1]) } }
                testGate.testTasks = ['test', 'otherTest']
                """.formatted(Runtime.version().feature(), other));
        project.append("gradle.properties", "\norg.gradle.java.installations.auto-download=false\n");
        commit(directory);
        BuildResult probe = project.runner(MERGE, COLLECT).run();
        assumeTrue(!probe.getOutput().contains("Cannot find a Java installation"), "needs Java " + other);
        assertEquals(TaskOutcome.SUCCESS, probe.task(":" + MERGE).getOutcome(), probe.getOutput());
        Map<?, ?> toolchain = (Map<?, ?>) project.json(".test-gate/baseline/coverage.json").get("toolchain");
        assertFalse(toolchain.containsKey("java"), toolchain.toString());
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project, ""));

        project.run(VERIFY, "-Pexchanged");

        assertEquals("FULL", decision(project, ""));
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"),
                RealEngineSelectionTest.codes(project, "build/test-gate/selection.json"));
        assertEquals(toolchain, project.json("build/test-gate/receipt.json").get("toolchain"));
    }

    @Test
    void continuousBuildPlansEveryTime() throws Exception {
        TestProject project = fixture("");
        project.run(MERGE, COLLECT);
        String good = project.read(CIRCLE);
        CancellationTokenSource cancellation = GradleConnector.newCancellationTokenSource();
        Deque<Runnable> steps = new ArrayDeque<>(List.of(() -> breakCircle(project),
                () -> project.write(CIRCLE, good), cancellation::cancel));
        ByteArrayOutputStream output = new ByteArrayOutputStream() {
            private int builds;

            @Override
            public synchronized void write(byte[] bytes, int offset, int length) {
                super.write(bytes, offset, length);
                if (toString(StandardCharsets.UTF_8).split("Waiting for changes to input files", -1).length - 1 > builds) {
                    builds++;
                    Thread.ofPlatform().start(steps.remove());
                }
            }
        };
        // TestKit cannot end a continuous build.
        try (ProjectConnection connection = GradleConnector.newConnector().forProjectDirectory(directory.toFile())
                .useGradleVersion(GradleVersion.current().getVersion()).connect()) {
            BuildLauncher build = connection.newBuild().forTasks(VERIFY).withArguments("--continuous")
                    .withCancellationToken(cancellation.token()).setStandardOutput(output).setStandardError(output);
            build.run();
        }
        String all = output.toString(StandardCharsets.UTF_8);
        assertTrue(steps.isEmpty(), all);
        assertEquals(2, all.lines().filter(line -> line.startsWith("PASSED: 0 test classes")).count(), all);
        assertTrue(all.contains("TEST_FAILED: com.example.shapes.CircleTest"), all);
        assertTrue(project.passed());
    }
}
