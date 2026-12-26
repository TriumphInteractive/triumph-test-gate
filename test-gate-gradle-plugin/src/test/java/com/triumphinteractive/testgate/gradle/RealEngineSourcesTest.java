package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine compares every file below the source and resource directories that the plugin names with the baseline,
 * whatever Git knows about the file. These builds show that the directories which the plugin sends are the ones that
 * decide: a directory that Git ignores, a checkout with other line endings, the source set of another test task, and
 * a directory of generated sources below the build directory.
 */
class RealEngineSourcesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";

    @TempDir
    Path directory;

    private static TestProject fixture(Path directory, String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    private static void git(Path repository, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=test", "-c",
                "user.email=test@example.com"));
        command.addAll(List.of(arguments));
        assertEquals(0, new ProcessBuilder(command).directory(repository.toFile()).inheritIO().start().waitFor(),
                command.toString());
    }

    private static String decision(TestProject project) {
        return (String) project.json(SELECTION).get("decision");
    }

    @Test
    void summaryNamesTheIgnoredChangeButGitAttributesAlwaysRunEverything() throws Exception {
        TestProject project = fixture(directory, "testGate.policy.ignored = ['scratch/**', '**/.gitattributes']");
        project.run(MERGE, COLLECT);
        project.write("scratch/data.txt", "example\n");
        String summary = project.runTwice(VERIFY).getOutput();
        assertEquals("SCOPED", decision(project));
        assertEquals(List.of("scratch/data.txt"), project.json(SELECTION).get("ignoredChanges"));
        assertTrue(summary.contains("policy.ignored leaves out 1 changed file: scratch/data.txt"), summary);
        project.write("scratch/.gitattributes", "*.txt text eol=lf\n");
        summary = project.run(VERIFY).getOutput();
        assertTrue(summary.contains("Reusing configuration cache."), summary);
        assertEquals("FULL", decision(project));
        assertEquals(List.of("UNMAPPED_FILE"), RealEngineSelectionTest.codes(project, SELECTION));
        assertEquals(List.of("scratch/data.txt"), project.json(SELECTION).get("ignoredChanges"));
        assertTrue(summary.contains("scratch/.gitattributes changed."), summary);
        assertTrue(summary.contains("policy.ignored leaves out 1 changed file: scratch/data.txt"), summary);
    }

    /**
     * Local settings in a resource directory that Git ignores as a whole take part in the tests, and no commit says
     * what they were. The baseline does, so an edit and a deletion are changes like any other.
     */
    @Test
    void fileInAResourceDirectoryThatGitIgnoresAsAWholeIsComparedWithTheBaseline() throws Exception {
        TestProject project = fixture(directory, "");
        project.write(".gitignore", "build/\n.gradle/\nsrc/test/resources/\n");
        RealEngineClassPathTest.commit(directory);
        String local = "src/test/resources/settings.properties";
        project.write(local, "mode=dev\n");
        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");

        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        Map<?, ?> recorded = (Map<?, ?>) project.json(".test-gate/baseline/coverage.json").get("sourceFiles");
        assertEquals(Map.of(local, recorded.get(local)), project.json(SELECTION).get("localFiles"));
        assertEquals(Set.of(), project.reports("test"));
        assertEquals(false, project.json("build/test-gate/receipt.json").get("dirty"));
        // A release has more in it than its commit, and the check of the receipt says so.
        String checked = project.run("testGateCheckReceipt").getOutput();
        assertTrue(checked.contains("Note: The run had 1 file in the source directories that the commit does not "
                + "contain: " + local), checked);

        project.write(local, "mode=live\n");
        BuildResult changed = project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("UNMAPPED_FILE"), RealEngineSelectionTest.codes(project, SELECTION));
        assertTrue(changed.getOutput().contains("Nothing is known about what depends on " + local), changed.getOutput());
        assertTrue(changed.getOutput().contains("policy.ignored may name it only if"), changed.getOutput());
        assertEquals(all, project.reports("test"));
        assertTrue(project.passed());

        Files.delete(project.directory.resolve(local));
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("UNMAPPED_FILE"), RealEngineSelectionTest.codes(project, SELECTION));
        assertEquals(all, project.reports("test"));
        assertTrue(project.passed());
    }

    /**
     * A baseline is recorded on one machine and used on others. A checkout that converts the line endings has other
     * bytes in every source file, and they are still the files of the commit: nothing changed, and a real edit
     * selects its tests.
     */
    @Test
    void baselineRecordedWithLineFeedsStaysScopedInACheckoutWithOtherLineEndings() throws Exception {
        Path origin = Files.createDirectories(directory.resolve("origin"));
        TestProject recorded = fixture(origin, "");
        assertFalse(recorded.read(CIRCLE).contains("\r"), "the fixture is recorded with line feeds");
        recorded.run(MERGE, COLLECT);
        // The baseline travels with the commits.
        git(origin, "-c", "core.autocrlf=false", "add", "-A");
        git(origin, "commit", "-q", "-m", "Baseline of the gate");

        Path clone = directory.resolve("clone");
        git(directory, "clone", "-q", "-c", "core.autocrlf=true", origin.toString(), clone.toString());
        TestProject project = TestProject.published(clone);
        assertTrue(project.read(CIRCLE).contains("\r\n"), "the checkout has other line endings");
        assertTrue(project.read(".test-gate/baseline/coverage.json").contains("\r\n"));

        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("test"));
        assertTrue(project.passed());

        project.write(CIRCLE, project.read(CIRCLE).replace("Math.PI", "3.0"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED"), red.getOutput());
        assertTrue(project.reports("test").contains("com.example.shapes.CircleTest"));
        assertFalse(project.reports("test").contains("com.example.shapes.UnitsTest"));
    }

    /**
     * A test class that moves to the source set of another test task runs there. The run is complete, and the engine
     * compares the class with what the baseline counted for it in the task that lost it, so that a test cannot get
     * lost on the way.
     */
    @Test
    void testClassThatMovesToAnotherSuiteIsComparedWithItsEarlierResults() throws Exception {
        TestProject project = fixture(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) {
                    useJUnitJupiter(junitVersion)
                    dependencies { implementation project() }
                }
                """);
        project.write("src/integrationTest/java/flow/CircleFlowTest.java", """
                package flow;
                class CircleFlowTest {
                    @org.junit.jupiter.api.Test
                    void area() {
                        org.junit.jupiter.api.Assertions.assertEquals(Math.PI, new com.example.shapes.Circle(1).area(), 1e-9);
                    }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        assertTrue(project.reports("test").contains("com.example.shapes.UnitsTest"));
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));

        Path from = project.directory.resolve("src/test/java/com/example/shapes/UnitsTest.java");
        Path to = project.directory.resolve("src/integrationTest/java/com/example/shapes/UnitsTest.java");
        Files.createDirectories(to.getParent());
        Files.move(from, to);
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(RealEngineSelectionTest.codes(project, SELECTION).contains("TEST_WEAKENED"),
                project.read(SELECTION));
        assertFalse(project.reports("test").contains("com.example.shapes.UnitsTest"));
        assertEquals(Set.of("com.example.shapes.UnitsTest", "flow.CircleFlowTest"),
                project.reports("integrationTest"));
        assertTrue(project.passed());

        // The same move, and the test does not run in its new place.
        Files.writeString(to, Files.readString(to).replace("@Test", "@org.junit.jupiter.api.Disabled @Test"));
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("NEW_SKIP: "), lost.getOutput());
        assertTrue(lost.getOutput().contains("com.example.shapes.UnitsTest"), lost.getOutput());
        assertFalse(project.passed());
    }

    /**
     * Sources that a task generates below the build directory are sources of the project, and Git ignores them. A
     * generated file whose text is new in every build and whose classes are the same changes nothing. Other code in
     * it selects the tests of that code, and a generated test with another assertion is a weakened test.
     */
    @Test
    void generatedSourcesBelowTheBuildDirectoryAreComparedByTheirClasses() throws Exception {
        TestProject project = fixture(directory, """
                def word = providers.gradleProperty('word').getOrElse('one')
                def check = providers.gradleProperty('check').getOrElse('assertEquals(4, "word".length())')
                def production = layout.buildDirectory.dir('generated/sources/words')
                def tests = layout.buildDirectory.dir('generated/sources/checks')
                def generate = tasks.register('generateSources') {
                    inputs.property('word', word)
                    inputs.property('check', check)
                    outputs.dir(production)
                    outputs.dir(tests)
                    outputs.upToDateWhen { false }
                    doLast {
                        def stamp = "// Generated at ${System.nanoTime()}\\n"
                        def words = production.get().file('com/example/shapes/Words.java').asFile
                        words.parentFile.mkdirs()
                        words.text = stamp + "package com.example.shapes;\\npublic class Words {\\n" +
                                "    public static String word() { return \\"" + word + "\\"; }\\n}\\n"
                        def checks = tests.get().file('com/example/shapes/GeneratedCheckTest.java').asFile
                        checks.parentFile.mkdirs()
                        checks.text = stamp + "package com.example.shapes;\\n" +
                                "import static org.junit.jupiter.api.Assertions.*;\\nclass GeneratedCheckTest {\\n" +
                                "    @org.junit.jupiter.api.Test\\n    void checks() { " + check + "; }\\n}\\n"
                    }
                }
                sourceSets.main.java.srcDir production
                sourceSets.test.java.srcDir tests
                compileJava.dependsOn generate
                compileTestJava.dependsOn generate
                """);
        project.write("src/test/java/com/example/shapes/WordsTest.java", """
                package com.example.shapes;
                class WordsTest {
                    @org.junit.jupiter.api.Test
                    void says() { org.junit.jupiter.api.Assertions.assertEquals("one", Words.word()); }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        assertTrue(project.reports("test").containsAll(Set.of("com.example.shapes.WordsTest",
                "com.example.shapes.GeneratedCheckTest")), project.reports("test").toString());
        String words = "build/generated/sources/words/com/example/shapes/Words.java";
        String before = project.read(words);

        // Written again with another time in the first line, and compiled to the same classes.
        project.run(VERIFY);
        assertFalse(before.equals(project.read(words)));
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("test"));
        assertTrue(((Map<?, ?>) project.json(SELECTION).get("localFiles")).containsKey(words));
        assertTrue(project.passed());

        BuildResult red = project.fail(VERIFY, "-Pword=two");
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED: com.example.shapes.WordsTest"), red.getOutput());
        assertEquals(Set.of("com.example.shapes.WordsTest"), project.reports("test"));

        project.run(VERIFY, "-Pcheck=assertTrue(true)");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("TEST_WEAKENED"), RealEngineSelectionTest.codes(project, SELECTION));
        assertTrue(project.passed());
    }
}
