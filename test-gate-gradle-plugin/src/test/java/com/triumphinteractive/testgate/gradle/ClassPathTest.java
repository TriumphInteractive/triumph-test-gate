package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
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

    static void archive(TestProject project, String path, String classPath, Map<String, String> entries)
            throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (classPath != null) {
            manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        }
        Path file = project.directory.resolve(path);
        Files.createDirectories(file.getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static List<String> entriesOf(TestProject project, String command, String start) {
        Map<?, ?> setup = (Map<?, ?>) ((Map<?, ?>) project.request(command).get("testTasks")).get(":test");
        return ((List<?>) setup.get("classpath")).stream().map(String.class::cast)
                .filter(entry -> entry.startsWith(start)).toList();
    }

    /**
     * The manifest of a jar can name more files for the class path, and the JVM loads from them. They are compared
     * like the jar itself; one that is not there is nothing until it is.
     */
    @Test
    void filesThatTheManifestOfALibraryNamesAreOnTheClassPath() throws IOException {
        TestProject project = TestProject.java(directory, "dependencies { testRuntimeOnly files('vendor/library.jar') }");
        archive(project, "vendor/library.jar", "support.jar missing.jar", Map.of());
        archive(project, "vendor/support.jar", "deep/more.jar", Map.of("value.txt", "works"));
        archive(project, "vendor/deep/more.jar", null, Map.of("more.txt", "more"));
        project.test("test", "AlphaTest", """
                try (java.io.InputStream in = getClass().getResourceAsStream("/value.txt")) {
                    org.junit.jupiter.api.Assertions.assertEquals("works", new String(in.readAllBytes()));
                }
                org.junit.jupiter.api.Assertions.assertNotNull(getClass().getResource("/more.txt"));
                """);
        project.run(MERGE, COLLECT);
        List<String> recorded = entriesOf(project, "merge", "library.jar");
        assertEquals(3, recorded.size(), recorded.toString());
        assertTrue(recorded.get(0).matches("library\\.jar [0-9a-f]{64}"), recorded.toString());
        assertTrue(recorded.get(1).matches("library\\.jar -> support\\.jar [0-9a-f]{64}"), recorded.toString());
        assertTrue(recorded.get(2).matches("library\\.jar -> support\\.jar -> more\\.jar [0-9a-f]{64}"),
                recorded.toString());
        project.runTwice(VERIFY);
        assertEquals(recorded, entriesOf(project, "plan", "library.jar"));
        assertTrue(project.passed());

        archive(project, "vendor/support.jar", "deep/more.jar", Map.of("value.txt", "broken"));
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("Reusing configuration cache."), red.getOutput());
        assertTrue(red.getOutput().contains("failed: demo.AlphaTest"), red.getOutput());
        List<String> changed = entriesOf(project, "plan", "library.jar");
        assertEquals(recorded.get(0), changed.get(0));
        assertNotEquals(recorded.get(1), changed.get(1));
        assertEquals(recorded.get(2), changed.get(2));

        // A file that was not there counts once it is.
        archive(project, "vendor/missing.jar", null, Map.of());
        project.fail(VERIFY);
        assertEquals(4, entriesOf(project, "plan", "library.jar").size());
    }

    /**
     * A reference in a manifest is a URL, and the JVM resolves it with the URL handler of the platform: on Windows a
     * backslash is a slash there. The test itself shows what the JVM of this platform loads, and the class path of
     * the gate has the same files.
     */
    @Test
    void aReferenceWithABackslashIsFollowedWhereTheJvmFollowsIt() throws IOException {
        boolean windows = java.io.File.separatorChar == '\\';
        TestProject project = TestProject.java(directory, "dependencies { testRuntimeOnly files('vendor/library.jar') }");
        archive(project, "vendor/library.jar", "lib\\support.jar", Map.of());
        archive(project, "vendor/lib/support.jar", null, Map.of("value.txt", "works"));
        project.test("test", "AlphaTest", """
                try (java.io.InputStream in = getClass().getResourceAsStream("/value.txt")) {
                    org.junit.jupiter.api.Assertions.assertEquals("%s",
                            in == null ? "nothing" : new String(in.readAllBytes()));
                }
                """.formatted(windows ? "works" : "nothing"));
        project.run(MERGE, COLLECT);
        List<String> recorded = entriesOf(project, "merge", "library.jar");
        assertEquals(windows ? 2 : 1, recorded.size(), recorded.toString());
        project.runTwice(VERIFY);
        assertTrue(project.passed());
        // The engine looks for annotations in the same files.
        List<?> sent = (List<?>) ((Map<?, ?>) project.request("plan").get("testClasspath")).get(":test");
        assertEquals(windows, TestProject.names(sent).contains("support.jar"), sent.toString());

        archive(project, "vendor/lib/support.jar", null, Map.of("value.txt", "broken"));
        if (windows) {
            BuildResult red = project.fail(VERIFY);
            assertTrue(red.getOutput().contains("failed: demo.AlphaTest"), red.getOutput());
            assertNotEquals(recorded, entriesOf(project, "plan", "library.jar"));
        } else {
            project.run(VERIFY);
            assertEquals(recorded, entriesOf(project, "plan", "library.jar"));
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
