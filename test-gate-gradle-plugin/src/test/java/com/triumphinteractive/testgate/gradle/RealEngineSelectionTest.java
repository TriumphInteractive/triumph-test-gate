package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Cases in which the plugin and the real engine have to agree on more than the shape of a request: what the plugin
 * sends decides what the engine can know, and what the engine answers has to reach the user.
 */
class RealEngineSelectionTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";

    @TempDir
    Path directory;

    private TestProject fixture(String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    static List<String> codes(TestProject project, String selection) {
        return ((List<?>) project.json(selection).get("escalations")).stream()
                .map(reason -> (String) ((Map<?, ?>) reason).get("code")).distinct().toList();
    }

    private static String annotation(String packageName, String name, String meta) {
        return """
                package %s;
                import java.lang.annotation.ElementType;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;
                import java.lang.annotation.Target;
                @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
                @Retention(RetentionPolicy.RUNTIME)
                %s
                public @interface %s {
                }
                """.formatted(packageName, meta, name);
    }

    /**
     * An annotation of a library on a test class can make the class a bean of a framework, so the engine reads what
     * the annotation is composed of from the class path that the plugin sends. One that it can read and that carries
     * nothing of a framework leaves the plan scoped. One that is not on the class path of the tests runs everything.
     */
    @Test
    void libraryAnnotationOnATestClassIsReadFromTheClassPathOfTheTests() throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'labelled'
                include 'app', 'labels', 'notes'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write(".gitignore", "build/\n.gradle/\n");
        for (String library : List.of("labels", "notes")) {
            project.write(library + "/build.gradle", """
                    plugins { id 'java-library' }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                    """);
        }
        project.write("labels/src/main/java/labels/Group.java", annotation("labels", "Group", ""));
        project.write("labels/src/main/java/labels/Label.java", annotation("labels", "Label", "@Group"));
        project.write("notes/src/main/java/notes/Note.java", annotation("notes", "Note", ""));
        project.write("app/build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate' version '%s'
                }
                java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                repositories { %s; mavenCentral() }
                dependencies {
                    testImplementation project(':labels')
                    // Known to the compiler only: the tests run without it.
                    testCompileOnly project(':notes')
                }
                """.formatted(TestProject.VERSION, repository) + TestProject.JUNIT);
        project.write("app/src/main/java/demo/Word.java", """
                package demo;
                public class Word {
                    public String say() { return "word"; }
                }
                """);
        String test = """
                package demo;
                %s
                class %s {
                    @org.junit.jupiter.api.Test
                    void says() { org.junit.jupiter.api.Assertions.assertEquals("word", new Word().say()); }
                }
                """;
        project.write("app/src/test/java/demo/WordTest.java", test.formatted("", "WordTest"));
        project.write("app/src/test/java/demo/OtherTest.java", test.formatted("", "OtherTest"));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        project.write("app/src/test/java/demo/LabelledTest.java", test.formatted("@labels.Label", "LabelledTest"));
        project.runTwice(VERIFY);
        assertEquals("SCOPED", project.json("app/" + SELECTION).get("decision"), project.read("app/" + SELECTION));
        assertEquals(Map.of(":app:test", List.of("demo.LabelledTest")),
                project.json("app/" + SELECTION).get("selectedTests"));

        project.write("app/src/test/java/demo/NotedTest.java", test.formatted("@notes.Note", "NotedTest"));
        BuildResult full = project.run(VERIFY);
        assertEquals("FULL", project.json("app/" + SELECTION).get("decision"));
        assertEquals(List.of("FRAMEWORK_CLASS_CHANGED"), codes(project, "app/" + SELECTION));
        assertTrue(full.getOutput().contains("demo.NotedTest was added, was deleted, or changed its shape, and "
                + "frameworks can see it through notes.Note, which is not on the class path of the tests that the gate "
                + "was given."), full.getOutput());
    }

    /**
     * A file that Git ignores in a resource directory takes part in the tests, and no commit says what it was. The
     * baseline does, so a run notices when the file is gone.
     */
    @Test
    void ignoredFileInTheTestResourcesThatDisappearsGivesAFullRun() throws Exception {
        TestProject project = fixture("");
        project.write(".gitignore", "build/\n.gradle/\n*.local\n");
        RealEngineClassPathTest.commit(directory);
        String local = "src/test/resources/settings.local";
        project.write(local, "mode=dev\n");
        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");

        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Set.of(local), ((Map<?, ?>) project.json(SELECTION).get("ignoredFiles")).keySet());
        assertEquals(false, project.json("build/test-gate/receipt.json").get("dirty"));
        // A release has more in it than its commit, and the check of the receipt says so.
        String checked = project.run("testGateCheckReceipt").getOutput();
        assertTrue(checked.contains("Note: The run had 1 file that Git ignores in the source directories, which the "
                + "commit does not contain: " + local), checked);

        Files.delete(project.directory.resolve(local));
        BuildResult full = project.run(VERIFY);
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        assertEquals(List.of("UNMAPPED_FILE"), codes(project, SELECTION));
        assertTrue(full.getOutput().contains(local + " is ignored by Git, but it is in a source directory and was "
                + "deleted since the baseline."), full.getOutput());
        assertEquals(all, project.reports("test"));
        assertTrue(project.passed());
    }

    /**
     * The baseline has no results under the new name of a test task. The run is a full one, and the engine compares
     * the new task with the one that is gone, so a test that got lost with the new name fails the gate.
     */
    @Test
    void renamedTestTaskRunsEverythingAndStillMissesALostTest() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('renamed').isPresent()) {
                    tasks.register('unitTest', Test) {
                        testClassesDirs = sourceSets.test.output.classesDirs
                        classpath = sourceSets.test.runtimeClasspath
                        useJUnitPlatform()
                        if (providers.gradleProperty('lost').isPresent()) {
                            filter { excludeTestsMatching 'com.example.shapes.CircleTest.describesItself' }
                        }
                    }
                    testGate.testTasks = ['unitTest']
                }
                """);
        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");
        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));

        project.runTwice(VERIFY, "-Prenamed");
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        // Nothing else: the toolchain names every Java that runs tests and not the task that it runs, so the baseline
        // stays usable and the engine can compare the task with the one that it replaces.
        assertEquals(Set.of("NEW_TEST_TASK", "TEST_TASK_MISSING"), Set.copyOf(codes(project, SELECTION)));
        assertEquals(all, project.reports("unitTest"));
        assertTrue(project.passed());

        BuildResult lost = project.fail(VERIFY, "-Prenamed", "-Plost");
        // The class still runs, with one test less than under the old name of the task.
        assertTrue(lost.getOutput().contains("FEWER_TESTS: "), lost.getOutput());
        assertTrue(lost.getOutput().contains("com.example.shapes.CircleTest"), lost.getOutput());
        assertEquals(all, project.reports("unitTest"));
        assertFalse(project.passed());
    }

    /**
     * A setting that the engine cannot work with ends it with exit code 4 and one line that names the option. That
     * line is the failure of the task, without anything of the plugin around it.
     */
    @Test
    void configurationErrorOfTheEngineIsTheFailureOfTheTask() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('rule').isPresent()) {
                    testGate.policy.disabledRules = [providers.gradleProperty('rule').get()]
                }
                """);
        project.run(MERGE, COLLECT);

        String output = project.fail(VERIFY, "-Prule=core.no-such-rule").getOutput();

        String failure = output.substring(output.indexOf("* What went wrong:"), output.indexOf("* Try:"));
        assertTrue(failure.contains("> Configuration error (policy.disabledRules): "), failure);
        assertTrue(failure.contains("core.no-such-rule"), failure);
        assertFalse(failure.contains("exit code"), failure);
        assertFalse(failure.contains("The test gate failed"), failure);
        assertFalse(project.exists(SELECTION));
        assertFalse(project.exists("build/test-gate/receipt.json"));
    }
}
