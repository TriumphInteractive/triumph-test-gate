package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A test that compiles its own version of a project class, with the published plugin, engine, and recorder. */
class CompiledVersionTest {

    private static final String MERGE = "testGateMergeCoverage";
    private static final String VERIFY = "testGateVerify";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String COUNT = "src/main/java/demo/Count.java";

    @TempDir
    Path directory;

    /**
     * The text has a field whose type is a class that no class file of the test refers to and that never runs in it.
     * So only the rule that such a test runs each time can find what a change of that class does to it.
     */
    @Test
    void aTestThatCompilesAVersionOfAProjectClassRunsEachTime() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                dependencies { testImplementation 'org.apache.groovy:groovy:5.0.1' }
                test { useJUnitPlatform() }
                """);
        project.write(RealEngineResultsTest.WORD_TEST, """
                package demo;
                import groovy.lang.GroovyClassLoader;
                class WordTest {
                    @org.junit.jupiter.api.Test
                    void upgrades() throws Exception {
                        try (GroovyClassLoader old = new GroovyClassLoader(getClass().getClassLoader())) {
                            Class<?> word = old.parseClass("package demo; class Word { Count counter }");
                            Class<?> counter = word.getDeclaredField("counter").getType();
                            org.junit.jupiter.api.Assertions.assertEquals(1, counter.getDeclaredMethods().length);
                        }
                    }
                }
                """);
        RealEngineClassPathTest.commit(directory);

        project.run(MERGE, "-PtestGateCollect=true");
        Map<String, Object> coverage = project.json(".test-gate/baseline/coverage.json");
        assertEquals(List.of("demo.WordTest"), coverage.get("compilingTests"));
        assertEquals(List.of("demo/WordTest"), ((Map<?, ?>) coverage.get("testCoverage")).get("demo.WordTest"));

        // Nothing changed, and the test still runs.
        BuildResult unchanged = project.run(VERIFY);
        selected(project, "demo.WordTest");
        assertEquals("COMPILES_PROJECT_CLASS", RealEngineResultsTest.reason(project, "demo.WordTest"));
        assertTrue(unchanged.getOutput().contains("SCOPED: 1 of 2 test classes"), unchanged.getOutput());
        assertTrue(project.passed());

        project.write(COUNT, project.read(COUNT).replace("text.length()", "text.length() + 0"));
        project.run(VERIFY);
        selected(project, "demo.CountTest", "demo.WordTest");
        assertTrue(project.passed());

        project.write(COUNT, project.read(COUNT).replace("public int", "public void clear() { }\n    public int"));
        BuildResult red = project.fail(VERIFY);
        selected(project, "demo.CountTest", "demo.WordTest");
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordTest failed in :test."), red.getOutput());
    }

    private static void selected(TestProject project, String... tests) {
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of(tests)), project.json(SELECTION).get("selectedTests"));
    }
}
