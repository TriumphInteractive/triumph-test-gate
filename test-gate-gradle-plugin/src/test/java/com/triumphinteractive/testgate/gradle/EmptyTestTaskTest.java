package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** With the engine: a test task without classes, and one whose classes are not compiled yet on a clean checkout. */
class EmptyTestTaskTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";

    @TempDir
    Path directory;

    private TestProject fixture(String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    /** A source set without sources, whose compiler has had its turn, and a pattern that matches no class. */
    @Test
    void tasksWithoutTestsWorkWithANote() throws Exception {
        TestProject project = fixture("""
                sourceSets { spare }
                tasks.register('spareTest', Test) {
                    testClassesDirs = sourceSets.spare.output.classesDirs
                    classpath = sourceSets.spare.runtimeClasspath
                    useJUnitPlatform()
                }
                tasks.register('misspelled', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    include '**/*IntegrationTests.class'
                    useJUnitPlatform()
                }
                """);
        for (String[] arguments : new String[][] {{MERGE, COLLECT}, {VERIFY}}) {
            BuildResult result = project.runTwice(arguments);
            assertTrue(result.getOutput().contains("Note: :spareTest has no class file, so it has no tests."),
                    result.getOutput());
            assertTrue(result.getOutput().contains("Note: the include and exclude patterns of :misspelled leave out "
                    + "every class file in its class directories ("), result.getOutput());
            assertEquals(2, result.getOutput().split("Note: ", -1).length - 1, result.getOutput());
        }
        assertTrue(project.passed());
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
    }

    /** Both the baseline and the plans come from clean checkouts, and the plan must have the test all the same. */
    @Test
    void cleanCheckoutSelectsTheTestsOfPlainDirectories() throws Exception {
        TestProject project = fixture("""
                tasks.register('it', Test) {
                    testClassesDirs = files('shared/build/classes/java/test')
                    classpath = testClassesDirs + sourceSets.test.runtimeClasspath
                    useJUnitPlatform()
                    dependsOn ':shared:compileTestJava'
                }
                """);
        project.append("settings.gradle", "\ninclude 'shared'\n");
        project.write("shared/build.gradle", "plugins { id 'java-library' }\n"
                + "java.toolchain.languageVersion = JavaLanguageVersion.of(21)\n"
                + "dependencies { testImplementation project(':') }\n" + TestProject.JUNIT);
        project.write("shared/src/test/java/shared/FlowTest.java", """
                package shared;
                class FlowTest {
                    @org.junit.jupiter.api.Test
                    void area() {
                        org.junit.jupiter.api.Assertions.assertTrue(new com.example.shapes.Circle(1).area() > 3.1);
                    }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        BuildResult recording = project.run(MERGE, COLLECT);
        assertEquals(SUCCESS, recording.task(":it").getOutcome());

        String circle = project.read(CIRCLE);
        assertTrue(circle.contains("Math.PI"), circle);
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        for (boolean clean : new boolean[] {true, false}) {
            if (clean) {
                delete("build");
                delete("shared/build");
            }
            BuildResult red = project.fail(VERIFY);
            assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
            assertEquals(List.of("shared.FlowTest"), ((Map<?, ?>) project.json("build/test-gate/selection.json")
                    .get("selectedTests")).get(":it"));
            assertTrue(red.getOutput().contains("TEST_FAILED: shared.FlowTest"), red.getOutput());
            assertFalse(project.passed());
        }
    }

    private void delete(String path) throws Exception {
        try (Stream<Path> files = Files.walk(directory.resolve(path))) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
