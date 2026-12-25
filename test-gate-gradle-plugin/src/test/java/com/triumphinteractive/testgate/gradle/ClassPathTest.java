package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the gate makes of the class path of a test task: directories and the jar of the project, and their order. */
class ClassPathTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SUITE = """
            testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
            """;

    @TempDir
    Path directory;

    private TestProject withSuite(String script) {
        TestProject project = TestProject.java(directory, SUITE + script);
        project.write("src/main/java/demo/Unused.java", "package demo; class Unused { }");
        project.write("src/main/resources/note.txt", "one");
        project.write("LICENSE", "license");
        project.write("NOTICE", "notice");
        project.test("integrationTest", "FlowTest", "new Calculator();");
        return project;
    }

    /** The entries of the class path of a task in the last request of a command, without the libraries. */
    private static List<String> ownEntries(TestProject project, String command, String task) {
        Map<?, ?> setup = (Map<?, ?>) ((Map<?, ?>) project.request(command).get("testTasks")).get(task);
        List<String> result = new ArrayList<>();
        for (Object entry : (List<?>) setup.get("classpath")) {
            String text = (String) entry;
            if (text.endsWith(" (project)") || text.startsWith("sample.jar!")) {
                // The digest of the manifest depends on the version of Gradle that wrote it.
                result.add(text.replaceFirst("(MANIFEST\\.MF|LICENSE|NOTICE|note\\.txt) [0-9a-f]{64}$", "$1 <digest>"));
            }
        }
        return result;
    }

    /**
     * The graph and the recorder know the code of the project by its class directories. A jar with other classes makes
     * the tests run other code. The check does not wait for the task: the plan can give it nothing to do.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "jar { exclude '**/Unused.class' } | demo/Unused.class is not in the jar",
            "jar { eachFile { if (it.path.startsWith('demo/')) { it.path = 'moved/' + it.path } } } "
                    + "| demo/Calculator.class is not in the jar, demo/Unused.class is not in the jar, "
                    + "moved/demo/Calculator.class is only in the jar, moved/demo/Unused.class is only in the jar",
            "jar { from(sourceSets.test.output.classesDirs) } "
                    + "| demo/AlphaTest.class is only in the jar, demo/BetaTest.class is only in the jar",
            // A copy specification of its own: Gradle reads a directory that is named twice in one only once.
            "jar { duplicatesStrategy = DuplicatesStrategy.INCLUDE; "
                    + "from(sourceSets.main.output.classesDirs) { include '**/*.class' } } "
                    + "| demo/Calculator.class is in the jar more than once, "
                    + "demo/Unused.class is in the jar more than once",
            "jar { into('META-INF/versions/21') { from(sourceSets.main.output.classesDirs) "
                    + "{ include '**/Unused.class' } } } "
                    + "| META-INF/versions/21/demo/Unused.class is a class for one version of Java"})
    void classesOfTheProjectJarMustBeTheCompiledClasses(String script, String difference) {
        TestProject project = withSuite(script);
        // Nothing to do for the suite: its jar is looked at all the same.
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        for (String[] arguments : List.of(new String[] {MERGE, COLLECT}, new String[] {VERIFY})) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("The test gate cannot follow :integrationTest: its class path has "
                    + "sample.jar of this project, and the classes in that jar are not the compiled classes of the "
                    + "project: " + difference + ". "), result.getOutput());
            assertEquals(Set.of(), project.reports("integrationTest"));
            assertEquals(Set.of(), project.reports("test"), "no test may run before the class paths are known");
            assertFalse(project.passed());
            assertFalse(project.exists(".test-gate/baseline/receipt.json"));
        }
    }

    /**
     * Licenses, a manifest, and filtered or left out resources are ordinary. They are compared with the baseline,
     * entry by entry, and a copy of a file in the directories is not among them.
     */
    @Test
    void otherContentOfTheProjectJarIsComparedEntryByEntry() {
        TestProject project = withSuite("""
                jar {
                    from(rootProject.files('LICENSE', 'NOTICE')) { into 'META-INF' }
                    manifest { attributes('Implementation-Version': providers.gradleProperty('rev').getOrElse('1.0')) }
                    if (providers.gradleProperty('filtered').isPresent()) {
                        filesMatching('note.txt') { filter { it.replace('one', 'two') } }
                    }
                    if (providers.gradleProperty('withoutNote').isPresent()) {
                        exclude 'note.txt'
                    }
                }
                """);
        project.run(MERGE, COLLECT);
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        Object recorded = ((Map<?, ?>) project.request("merge").get("testTasks")).get(":integrationTest");
        List<String> plain = List.of("build:classes/java/integrationTest (project)",
                "build:resources/integrationTest (project)", "sample.jar (project)",
                "sample.jar!META-INF/LICENSE <digest>", "sample.jar!META-INF/MANIFEST.MF <digest>",
                "sample.jar!META-INF/NOTICE <digest>");
        assertEquals(plain, ownEntries(project, "merge", ":integrationTest"));

        // The suite has nothing to do, and is described all the same.
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        assertEquals(SKIPPED, project.run(VERIFY).task(":integrationTest").getOutcome());
        assertEquals(recorded, ((Map<?, ?>) project.request("plan").get("testTasks")).get(":integrationTest"));

        // An edit of a resource is the same in the directory and in the jar: no difference from here.
        project.write("src/main/resources/note.txt", "one and more");
        project.run(VERIFY);
        assertEquals(recorded, ((Map<?, ?>) project.request("plan").get("testTasks")).get(":integrationTest"));

        project.run(VERIFY, "-Prev=2.0");
        Object otherManifest = ((Map<?, ?>) project.request("plan").get("testTasks")).get(":integrationTest");
        assertNotEquals(recorded, otherManifest);
        assertEquals(plain, ownEntries(project, "plan", ":integrationTest"));

        project.run(VERIFY, "-Pfiltered");
        List<String> filtered = new ArrayList<>(plain);
        filtered.add("sample.jar!note.txt <digest>");
        assertEquals(filtered, ownEntries(project, "plan", ":integrationTest"));

        project.run(VERIFY, "-PwithoutNote");
        List<String> without = new ArrayList<>(plain);
        without.add("sample.jar!note.txt absent");
        assertEquals(without, ownEntries(project, "plan", ":integrationTest"));
    }

    /** The engine names the entry. The plugin adds what to do about a jar that is different in every build. */
    @Test
    void changedContentOfTheProjectJarComesWithAdvice() {
        TestProject project = withSuite("");
        String advice = "Note: sample.jar of this project has other content than in the baseline, apart from its "
                + "classes, so all tests run. A value that is new in every build, such as a build time or a commit in "
                + "the manifest, does that in every run.";
        assertFalse(project.run(VERIFY).getOutput().contains("Note: sample.jar"));

        project.write("stub/plan.json", """
                {"decision": "FULL", "selectedTests": {}, "escalations": [
                    {"code": "TEST_CLASSPATH_CHANGED", "subject": ":integrationTest", "path": [], "message":
                     "The class path of :integrationTest differs from the baseline: sample.jar!META-INF/MANIFEST.MF."}
                ]}
                """);
        assertTrue(project.run(VERIFY).getOutput().contains(advice));
        assertTrue(project.run("testGatePlan").getOutput().contains(advice));

        // A library that differs is no reason for it.
        project.write("stub/plan.json", project.read("stub/plan.json").replace("sample.jar!META-INF/MANIFEST.MF",
                "junit-jupiter-api-6.0.3.jar"));
        assertFalse(project.run(VERIFY).getOutput().contains("Note: sample.jar"));
    }

    @Test
    void aProjectJarThatIsNotThereFailsTheRun() {
        TestProject project = withSuite("jar { doLast { it.archiveFile.get().asFile.delete() } }");
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        for (String[] arguments : List.of(new String[] {MERGE, COLLECT}, new String[] {VERIFY})) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("its class path has sample.jar of this project, but there is no "
                    + "such file"), result.getOutput());
            assertFalse(project.passed());
        }
    }

    /**
     * A directory outside of the project has no path that is the same on every machine, so its name comes from its
     * source set and from what it holds. With the last part of its path alone, two resource directories would be one
     * entry, and nobody would see them change places.
     */
    @Test
    void directoriesOutsideOfTheProjectAreToldApart() {
        TestProject project = TestProject.java(directory.resolve("app"), """
                def mainResources = file('../out/main/resources')
                def testResources = file('../out/test/resources')
                sourceSets.main.output.resourcesDir = mainResources
                sourceSets.test.output.resourcesDir = testResources
                def ordered = providers.gradleProperty('mainFirst').isPresent()
                        ? [mainResources, testResources] : [testResources, mainResources]
                test.classpath = files(sourceSets.test.output.classesDirs, sourceSets.main.output.classesDirs,
                        configurations.testRuntimeClasspath, ordered)
                """);
        project.write("src/main/resources/target.txt", "main");
        project.write("src/test/resources/target.txt", "test");
        project.test("test", "AlphaTest", """
                try (java.io.InputStream in = getClass().getResourceAsStream("/target.txt")) {
                    java.nio.file.Files.write(java.nio.file.Path.of("build/target.txt"), in.readAllBytes());
                }
                """);
        project.runTwice(VERIFY);
        assertEquals(List.of("build:classes/java/test (project)", "build:classes/java/main (project)",
                "outside:test:resources:resources (project)", "outside:main:resources:resources (project)"),
                ownEntries(project, "plan", ":test"));
        assertEquals("test", project.read("build/target.txt"));

        project.run(VERIFY, "-PmainFirst");
        assertEquals(List.of("build:classes/java/test (project)", "build:classes/java/main (project)",
                "outside:main:resources:resources (project)", "outside:test:resources:resources (project)"),
                ownEntries(project, "plan", ":test"));
        assertEquals("main", project.read("build/target.txt"));
    }

    @Test
    void twoDirectoriesOutsideOfTheProjectWithOneNameAreRejected() {
        TestProject project = TestProject.java(directory.resolve("app"), """
                test.testClassesDirs = files(sourceSets.test.output.classesDirs, '../out/a/classes', '../out/b/classes')
                """);
        for (String[] arguments : List.of(new String[] {VERIFY}, new String[] {"testGatePlan"},
                new String[] {MERGE, COLLECT})) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("apart on a class path: both are outside of root project 'sample' "
                    + "and would be called 'outside:classes'."), result.getOutput());
            assertFalse(project.passed());
        }
    }

    /** The first of two files with one name wins, so the directories of the project keep their place in the list. */
    @Test
    void orderOfTheDirectoriesOfTheProjectIsCompared() {
        TestProject project = TestProject.java(directory, """
                if (providers.gradleProperty('mainFirst').isPresent()) {
                    test.classpath = files(sourceSets.main.output, test.classpath)
                }
                """);
        project.write("src/main/resources/target.txt", "main");
        project.write("src/test/resources/target.txt", "test");
        project.run(MERGE, COLLECT);
        assertEquals(List.of("build:classes/java/test (project)", "build:resources/test (project)",
                "build:classes/java/main (project)", "build:resources/main (project)"),
                ownEntries(project, "merge", ":test"));
        project.run(VERIFY);
        assertEquals(project.request("merge").get("testTasks"), project.request("plan").get("testTasks"));

        project.run(VERIFY, "-PmainFirst");
        assertEquals(List.of("build:classes/java/main (project)", "build:resources/main (project)",
                "build:classes/java/test (project)", "build:resources/test (project)"),
                ownEntries(project, "plan", ":test"));
    }
}
