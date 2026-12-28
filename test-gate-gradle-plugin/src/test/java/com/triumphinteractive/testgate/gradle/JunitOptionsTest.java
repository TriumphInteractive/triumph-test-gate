package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The JUnit Platform takes its configuration from {@code junit.*} system properties, and a JVM gets system properties
 * from more places than {@code systemProperty}. The engine must hear of each place that mentions one, as it stands and
 * as it is when the plan is made.
 */
class JunitOptionsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String ALL = "-Djunit.jupiter.conditions.deactivate=*";
    /** Writes the properties that the test JVM has, for the comparison with what the plugin says. */
    private static final String WRITE_SEEN = """
            java.util.Set<String> seen = new java.util.TreeSet<>();
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("junit.")) { seen.add(name + "=" + System.getProperty(name)); }
            }
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/seen.txt"), String.join("\\n", seen));
            """;

    @TempDir
    Path directory;

    private static Map<?, ?> discovery(TestProject project, String command) {
        Map<?, ?> tasks = (Map<?, ?>) project.request(command).get("testTasks");
        return (Map<?, ?>) ((Map<?, ?>) tasks.get(":test")).get("discovery");
    }



    /** The options as the engine gets them, or an empty list if the task has none. */
    private static List<?> options(TestProject project, String command) {
        Object options = discovery(project, command).get("junitOptions");
        return options == null ? List.of()
                : (List<?>) CanonicalJson.parseObject("{\"options\":" + options + "}").get("options");
    }

    @Test
    void everyPlaceIsListedAsItStandsAndNothingElseIsKept() {
        TestProject project = TestProject.java(directory, """
                test {
                    systemProperty 'junit.a', 'system property'
                    systemProperty 'secret.token', 'hunter1'
                    jvmArgs '-Djunit.b=jvm argument', '-Dother.secret=hunter2', '@arguments.txt',
                            "-XX:VMOptionsFile=${file('vm.options')}"
                }
                """);
        String here = project.directory.toString().replace('\\', '/');
        project.write("arguments.txt", "-Djunit.f=file -Dline.secret=hunter5\n-Dfile.secret=hunter3\n"
                + "# -Djunit.g=comment\n-Djunit.f=file\n\"-Dj\\unit.i=escaped\"\n"
                + "\"-Dju\\\r\n   nit.j=one, \\\n    two\" -Dsecret=\"-Djunit.fake=hunter6\"\n");
        project.write("vm.options", "-Djunit.h='vm options' -Dsecret=hunter7\n");
        project.write("jdk.args", "-Djunit.e=jdk\n");
        String tool = "\"-Djunit.c=tool options\" -Dtool.secret=hunter4";
        String jdk = "-Djunit.d=\"j d k\" @" + here + "/jdk.args";
        project.environment("JAVA_TOOL_OPTIONS", tool);
        project.environment("JDK_JAVA_OPTIONS", jdk);
        project.environment("_JAVA_OPTIONS", "-Djunit.a='last value'");
        project.test("test", "AlphaTest", WRITE_SEEN);

        project.runTwice(VERIFY);

        // In a fixed order, with both occurrences of f. Only options that actually set a property count.
        List<String> expected = List.of(
                "environment JAVA_TOOL_OPTIONS: -Djunit.c=tool options",
                "environment JDK_JAVA_OPTIONS: -Djunit.d=j d k",
                "file jdk.args: -Djunit.e=jdk",
                "systemProperty: junit.a=system property",
                "systemProperty: junit.b=jvm argument",
                "file arguments.txt: -Djunit.f=file",
                "file arguments.txt: -Djunit.f=file",
                "file arguments.txt: -Djunit.i=escaped",
                "file arguments.txt: -Djunit.j=one, two",
                "file vm.options: -Djunit.h=vm options",
                "environment _JAVA_OPTIONS: -Djunit.a=last value");
        assertEquals(expected, options(project, "plan"));
        // Each property that the tests see is mentioned.
        assertEquals("junit.a=last value\njunit.b=jvm argument\njunit.c=tool options\njunit.d=j d k\n"
                + "junit.e=jdk\njunit.f=file\njunit.h=vm options\njunit.i=escaped\njunit.j=one, two",
                project.read("build/seen.txt"));
        assertFalse(project.read("build/stub/plan.json").contains("hunter"));
        assertFalse(project.read("build/test-gate/run.json").contains("hunter"));

        // A recording tells the engine the same, although it adds an argument of its own to the task.
        project.run(MERGE, COLLECT);
        assertEquals(expected, options(project, "merge"));
        assertFalse(project.read("build/stub/merge.json").contains("hunter"));
        assertFalse(project.read("build/test-gate/run.json").contains("hunter"));
        assertTrue(project.read("build/seen.txt").contains("junit.jupiter.execution.parallel.enabled=false"));
    }

    @Test
    void anOptedInPropertyCannotBeAddedAfterPlanning() {
        TestProject project = TestProject.java(directory, """
                testGate.comparedSystemProperties = ['spring.profiles.active']
                test.doFirst { systemProperty 'spring.profiles.active', 'late' }
                """);
        for (int i = 0; i < 2; i++) {
            String failure = project.fail(VERIFY).getOutput();
            assertTrue(failure.contains("systemProperty.spring.profiles.active was not set"), failure);
            if (i > 0) {
                assertTrue(failure.contains("Reusing configuration cache."), failure);
            }
        }
    }

    @Test
    void engineMessagesDoNotRepeatTheJvmStartupBanner() {
        TestProject project = TestProject.java(directory, "");
        project.environment("JAVA_TOOL_OPTIONS", "-Dsecret=synthetic-private -Dname=J\u00f6rg -Djunit.x=ok");
        project.environment("JDK_JAVA_OPTIONS", "-Dother=synthetic-private");
        project.environment("_JAVA_OPTIONS", "-Dlast=synthetic-private");
        String output = project.runTwice("testGatePlan").getOutput();
        assertFalse(output.contains("synthetic-private"), output);
        project.write("stub/exit-plan", "3");
        String failure = TestProject.failure(project.fail("testGatePlan"));
        assertTrue(failure.contains("JAVA_TOOL_OPTIONS"), failure);
        assertTrue(failure.contains("JDK_JAVA_OPTIONS"), failure);
        assertTrue(failure.contains("JVM options from _JAVA_OPTIONS"), failure);
        assertTrue(failure.contains("scripted failure"), failure);
        assertFalse(failure.contains("synthetic-private"), failure);
    }

    @Test
    void aBrokenArgumentProviderCannotPutTheOtherOptionsInTheGateFailure() {
        TestProject project = TestProject.java(directory, """
                test.jvmArgumentProviders.add({
                    throw new IllegalArgumentException('-Dsecret=synthetic-private')
                } as CommandLineArgumentProvider)
                """);
        String output = project.fail(VERIFY).getOutput();
        assertTrue(output.contains("cannot ask an argument provider of :test"), output);
        assertFalse(output.contains("synthetic-private"), output);
    }

    @Test
    void aTaskWithoutJunitOptionsHasNoEntry() {
        TestProject project = TestProject.java(directory, """
                test {
                    systemProperty 'other', 'x'
                    jvmArgs '-Xmx256m', '@arguments.txt'
                    environment 'OTHER', 'value'
                }
                """);
        project.write("arguments.txt", "-Dother.b=y\n");
        project.runTwice(VERIFY);
        assertFalse(discovery(project, "plan").containsKey("junitOptions"));
        assertTrue(project.passed());
    }

    /**
     * A file that a task of the build writes is read when the plan runs, after that task, and not when the build is
     * configured, where the configuration cache would keep what an earlier build left.
     */
    @Test
    void aFileThatATaskWritesIsReadWhenThePlanRuns() {
        TestProject project = TestProject.java(directory, """
                def options = layout.buildDirectory.file('junit.args')
                def all = providers.gradleProperty('all').isPresent()
                def writeOptions = tasks.register('writeOptions') {
                    inputs.property('all', all)
                    outputs.file(options)
                    doLast { options.get().asFile.text = all ? '%s' : '' }
                }
                test {
                    dependsOn writeOptions
                    jvmArgs '@build/junit.args'
                }
                testGatePlan.dependsOn writeOptions
                testGatePrepareRecording.dependsOn writeOptions
                """.formatted(ALL));
        project.test("test", "AlphaTest", WRITE_SEEN);
        // The plan gives the task nothing to do, so nothing but the plan itself looks at the file.
        project.plan(Map.of());

        project.run(VERIFY);
        assertEquals(List.of(), options(project, "plan"));
        // The first build with the property configures the build while the file still has nothing in it.
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.run(VERIFY, "-Pall");
            assertEquals(run == 1, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(SKIPPED, result.task(":test").getOutcome());
            assertEquals(List.of("file build/junit.args: " + ALL), options(project, "plan"));
        }
        project.run(VERIFY);
        assertEquals(List.of(), options(project, "plan"));

        project.run(MERGE, COLLECT, "-Pall");
        assertEquals(List.of("file build/junit.args: " + ALL), options(project, "merge"));
        assertEquals("junit.jupiter.conditions.deactivate=*\njunit.jupiter.execution.parallel.enabled=false",
                project.read("build/seen.txt"));
    }

    @Test
    void anArgumentFileThatIsNotThereWhenThePlanRunsFailsTheBuild() {
        TestProject project = TestProject.java(directory, "test.jvmArgs '@build/later.args'");
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("later.args, which jvmArgs of :test names: there is no such file. "
                    + "It must know the junit.* options in that file before the tests are planned. If a task writes "
                    + "the file, let testGatePlan, testGatePrepareRecording, testGatePreparePart, testGateListTests, "
                    + "and testGateMergeParts depend on that task."),
                    result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
    }

    /** What the file says when the tests start is what they get. It must be what the engine was told. */
    @Test
    void anArgumentFileThatChangesAfterThePlanFailsTheTask() {
        TestProject project = TestProject.java(directory, """
                def change = tasks.register('change') {
                    def file = layout.projectDirectory.file('extra.args').asFile
                    doLast { file.text = '%s' }
                    mustRunAfter 'testGatePlan', 'testGatePrepareRecording'
                }
                test {
                    dependsOn change
                    jvmArgs '@extra.args'
                }
                """.formatted(ALL));
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            project.write("extra.args", "");
            // Also for a task that the plan gives nothing to do: the plan may be wrong about it.
            project.plan(Map.of());
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("The filters or the options of :test changed while the build ran: "
                    + "junitOptions was not set and is [\"file extra.args: " + ALL + "\"]."), result.getOutput());
            assertTrue(result.getOutput().contains("A task that writes an argument file of the tests must run before "
                    + "the tasks that describe the tests: let testGatePlan, testGatePrepareRecording, "
                    + "testGatePreparePart, testGateListTests, and testGateMergeParts depend on it."),
                    result.getOutput());
            assertEquals(java.util.Set.of(), project.reports("test"));
            assertFalse(project.passed());
        }
    }

    @Test
    void removingACommentSignAddsTheOption() {
        TestProject project = TestProject.java(directory, "test.jvmArgs '@extra.args'");
        project.plan(Map.of());
        project.write("extra.args", "# " + ALL + "\n");
        project.run(VERIFY);
        assertEquals(List.of(), options(project, "plan"));

        project.write("extra.args", ALL + "\n");
        BuildResult result = project.run(VERIFY);
        assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        assertEquals(List.of("file extra.args: " + ALL), options(project, "plan"));
    }

    /**
     * Gradle asks an argument provider when the tests start, so a plan cannot know what it will say. It may say
     * anything but this.
     */
    @Test
    void anArgumentProviderMayNotSetJunitOptions() {
        TestProject project = TestProject.java(directory, """
                def extra = providers.gradleProperty('extra').orElse('-Dother=x')
                test.jvmArgumentProviders.add({ [extra.get()] } as CommandLineArgumentProvider)
                """);
        project.write("extra.args", "");
        project.plan(Map.of());
        project.runTwice(VERIFY);
        assertTrue(project.passed());

        for (String option : List.of(ALL, "@extra.args")) {
            for (String[] arguments : new String[][] {{VERIFY, "-Pextra=" + option},
                    {MERGE, COLLECT, "-Pextra=" + option}}) {
                BuildResult result = project.fail(arguments);
                assertTrue(result.getOutput().contains(") gives the test JVM '" + option + "'. The test gate must "
                        + "know the junit.* system properties and the argument files of a task when it plans the "
                        + "tests, and Gradle asks a provider only when the tests start. Set the property with "
                        + "systemProperty, or name the file with jvmArgs."), result.getOutput());
                assertEquals(java.util.Set.of(), project.reports("test"));
                assertFalse(project.passed());
            }
        }
    }

    /** The plan reads these variables from the environment of the build. A task with another value would differ. */
    @Test
    void aTaskMayNotHaveItsOwnJvmOptionsWithJunitOptions() {
        TestProject project = TestProject.java(directory, """
                if (providers.gradleProperty('own').isPresent()) {
                    test.environment 'JAVA_TOOL_OPTIONS', '%s'
                }
                test.environment 'OTHER', 'x'
                """.formatted(ALL));
        project.plan(Map.of());
        project.runTwice(VERIFY);
        for (String[] arguments : new String[][] {{VERIFY, "-Pown"}, {MERGE, COLLECT, "-Pown"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains(":test has its own value of the environment variable "
                    + "JAVA_TOOL_OPTIONS, and junit.* system properties or an argument file are in that value or in "
                    + "the value of the build."), result.getOutput());
            assertEquals(java.util.Set.of(), project.reports("test"));
            assertFalse(project.passed());
        }
    }

    /** The variables of the build itself reach the test JVM, and a build from the configuration cache asks again. */
    @Test
    void variablesOfTheEnvironmentOfTheBuildCount() {
        TestProject project = TestProject.java(directory, "");
        project.test("test", "AlphaTest", WRITE_SEEN);
        project.run(VERIFY);
        assertEquals(List.of(), options(project, "plan"));

        project.environment("JAVA_TOOL_OPTIONS", ALL);
        BuildResult result = project.run(VERIFY);
        assertFalse(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        assertEquals(List.of("environment JAVA_TOOL_OPTIONS: " + ALL), options(project, "plan"));
        assertEquals("junit.jupiter.conditions.deactivate=*", project.read("build/seen.txt"));
    }

    /**
     * Reading the environment of a test task while the build is configured would fix all of it in the configuration
     * cache: the tests of a later build would get the variables of the build that filled the cache.
     */
    @Test
    void theEnvironmentOfTheTestsIsThatOfTheirOwnBuild() {
        TestProject project = TestProject.java(directory, "");
        project.test("test", "AlphaTest", """
                java.nio.file.Files.writeString(java.nio.file.Path.of("build/probe.txt"), System.getenv("PROBE"));
                """);
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            project.environment("PROBE", "one");
            project.run(arguments);
            assertEquals("one", project.read("build/probe.txt"));
            project.environment("PROBE", "two");
            BuildResult result = project.run(arguments);
            assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals("two", project.read("build/probe.txt"));
        }
    }
}
