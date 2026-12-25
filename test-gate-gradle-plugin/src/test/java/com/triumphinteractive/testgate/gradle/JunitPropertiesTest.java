package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The JUnit Platform takes its configuration from {@code junit.*} system properties, and a JVM gets system properties
 * from more places than {@code systemProperty}. The engine must hear of each, with the value that the tests see.
 */
class JunitPropertiesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String PROVIDER = """
            class Arguments implements CommandLineArgumentProvider {
                @Internal Closure<List<String>> values
                Iterable<String> asArguments() { values.call() }
            }
            """;
    /** Writes the properties that the test JVM has, for the comparison with what the plugin says. */
    private static final String WRITE_SEEN = """
            java.util.Map<String, String> seen = new java.util.TreeMap<>();
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("junit.")) { seen.put("systemProperty." + name, System.getProperty(name)); }
            }
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/seen.txt"), seen.toString());
            """;

    @TempDir
    Path directory;

    private static Map<?, ?> discovery(TestProject project, String command) {
        Map<?, ?> tasks = (Map<?, ?>) project.request(command).get("testTasks");
        return (Map<?, ?>) ((Map<?, ?>) tasks.get(":test")).get("discovery");
    }

    private static Map<String, String> junit(Map<?, ?> discovery) {
        Map<String, String> result = new TreeMap<>();
        discovery.forEach((name, value) -> {
            if (((String) name).startsWith("systemProperty.")) {
                result.put((String) name, (String) value);
            }
        });
        return result;
    }

    @Test
    void everySourceCountsAndTheLastOneWinsAsInTheJvm() {
        TestProject project = TestProject.java(directory, PROVIDER + """
                test {
                    systemProperty 'junit.a', 'system property'
                    systemProperty 'junit.g', 'system property'
                    systemProperty 'secret.token', 'hunter1'
                    jvmArgs '-Djunit.a=jvm argument', '-Djunit.b=jvm argument', '-Dother.secret=hunter2',
                            '@arguments.txt', "-XX:VMOptionsFile=${file('vm.options')}"
                    jvmArgumentProviders.add(new Arguments(values: {
                        ['-Djunit.b=provider', '-Djunit.c=provider', '-Dpassword=hunter3']
                    }))
                    environment 'JAVA_TOOL_OPTIONS', '-Djunit.c=tool -Djunit.d=tool -Dtool.secret=hunter4'
                    environment 'JDK_JAVA_OPTIONS', '-Djunit.d=jdk -Djunit.e="j d k"'
                    environment '_JAVA_OPTIONS', '-Djunit.g=last'
                }
                """);
        project.write("arguments.txt", "-Djunit.f=file\n-Dfile.secret=hunter5\n");
        project.write("vm.options", "-Djunit.h=options\n");
        project.test("test", "AlphaTest", WRITE_SEEN);

        project.runTwice(VERIFY);

        Map<String, String> expected = new TreeMap<>(Map.of(
                "systemProperty.junit.a", "jvm argument",
                "systemProperty.junit.b", "provider",
                "systemProperty.junit.c", "provider",
                "systemProperty.junit.d", "jdk",
                "systemProperty.junit.e", "j d k",
                "systemProperty.junit.f", "file",
                "systemProperty.junit.g", "last",
                "systemProperty.junit.h", "options"));
        assertEquals(expected, junit(discovery(project, "plan")));
        assertEquals(expected.toString(), project.read("build/seen.txt"));
        assertFalse(project.read("build/stub/plan.json").contains("hunter"));
        assertFalse(project.read("build/test-gate/run.json").contains("hunter"));

        // A recording tells the engine the same, although it adds an argument of its own to the task.
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        assertEquals(discovery(project, "plan"), discovery(project, "merge"));
        assertTrue(project.read("build/seen.txt").contains("junit.jupiter.execution.parallel.enabled=false"));
    }

    /** The variables of the build itself reach the test JVM, and a build from the configuration cache asks again. */
    @Test
    void variablesOfTheEnvironmentOfTheBuildCount() {
        TestProject project = TestProject.java(directory, "");
        project.test("test", "AlphaTest", WRITE_SEEN);
        project.run(VERIFY);
        assertEquals(Map.of(), junit(discovery(project, "plan")));

        project.environment("JAVA_TOOL_OPTIONS", "-Djunit.jupiter.conditions.deactivate=*");
        BuildResult result = project.run(VERIFY);
        assertFalse(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        assertEquals(Map.of("systemProperty.junit.jupiter.conditions.deactivate", "*"),
                junit(discovery(project, "plan")));
        assertEquals("{systemProperty.junit.jupiter.conditions.deactivate=*}", project.read("build/seen.txt"));
    }

    @Test
    void aProviderThatCannotAnswerBeforeThePlanFailsTheBuild() {
        TestProject project = TestProject.java(directory, PROVIDER + """
                def made = layout.buildDirectory.file('made.txt')
                test.jvmArgumentProviders.add(new Arguments(values: {
                    if (!made.get().asFile.exists()) { throw new IllegalStateException('made.txt is not there yet') }
                    ['-Djunit.jupiter.extensions.autodetection.enabled=true']
                }))
                """);
        for (String[] arguments : new String[][] {{VERIFY}, {"testGateMergeCoverage", "-PtestGateCollect=true"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("The test gate must know the junit.* system properties of :test "
                    + "before it decides which tests run, but an argument provider of the task (Arguments) cannot "
                    + "give its arguments yet: made.txt is not there yet."), result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
    }

    /** What a provider says when the tests start is what they get. It must be what the engine was told. */
    @Test
    void aProviderThatAnswersDifferentlyWhenTheTestsStartFailsTheTask() {
        TestProject project = TestProject.java(directory, PROVIDER + """
                def made = layout.buildDirectory.file('made.txt')
                def make = tasks.register('make') {
                    outputs.file(made)
                    doLast { made.get().asFile.text = 'x' }
                    mustRunAfter 'testGatePlan', 'testGatePrepareRecording'
                }
                test.dependsOn make
                test.jvmArgumentProviders.add(new Arguments(values: {
                    made.get().asFile.exists() ? ['-Djunit.jupiter.extensions.autodetection.enabled=true'] : []
                }))
                """);
        for (String[] arguments : new String[][] {{VERIFY}, {"testGateMergeCoverage", "-PtestGateCollect=true"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("The filters or the options of :test changed while the build ran: "
                    + "systemProperty.junit.jupiter.extensions.autodetection.enabled was not set and is true."),
                    result.getOutput());
            assertEquals(java.util.Set.of(), project.reports("test"));
            assertFalse(project.passed());
            project.directory.resolve("build/made.txt").toFile().delete();
        }
    }
}
