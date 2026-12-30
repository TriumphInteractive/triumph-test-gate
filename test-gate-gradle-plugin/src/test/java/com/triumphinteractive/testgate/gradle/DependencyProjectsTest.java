package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the plugin finds out about the other projects of a build, as the engine gets it. */
class DependencyProjectsTest {

    private static final String GRAPH = ":app:testGateGraph";
    private static final String PLAN = ":app:testGatePlan";
    private static final String VERIFY = ":app:testGateVerify";
    private static final String MERGE = ":app:testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final List<String> OWN = List.of("app/build/classes/java/main");
    private static final List<String> ALL = List.of("app/build/classes/java/main", "base/build/classes/java/main",
            "lib/build/classes/java/main");
    private static final List<String> LIBRARY_TESTS = List.of("base/src/test/java", "base/src/test/resources",
            "lib/src/test/java", "lib/src/test/resources");

    @TempDir
    Path directory;

    /** {@code app} has the gate and uses {@code lib}, which uses {@code base}. Nothing uses {@code tools}. */
    private TestProject build(String script) {
        TestProject project = new TestProject(directory);
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'app', 'lib', 'base', 'tools'\n");
        project.write("app/build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate'
                }
                repositories { maven { url = uri("${rootDir}/stub/repo") } }
                dependencies { implementation project(':lib') }
                """ + TestProject.JUNIT + script);
        project.write("lib/build.gradle",
                "plugins { id 'java-library' }\ndependencies { implementation project(':base') }\n");
        project.write("base/build.gradle", "plugins { id 'java-library' }\n");
        project.write("tools/build.gradle", "plugins { id 'java-library' }\n");
        project.write("base/src/main/java/base/Word.java",
                "package base;\npublic class Word { public static String text() { return \"one\"; } }\n");
        project.write("lib/src/main/java/lib/Greeting.java",
                "package lib;\npublic class Greeting { public static String text() { return base.Word.text(); } }\n");
        project.write("tools/src/main/java/tools/Tool.java", "package tools;\npublic class Tool { }\n");
        project.write("tools/data/value.txt", "1\n");
        project.write("app/src/main/java/demo/App.java",
                "package demo;\npublic class App { public static String text() { return lib.Greeting.text(); } }\n");
        project.write("app/src/test/java/demo/AppTest.java", """
                package demo;
                class AppTest {
                    @org.junit.jupiter.api.Test
                    void works() { org.junit.jupiter.api.Assertions.assertEquals("one", App.text()); }
                }
                """);
        return project;
    }

    private static Map<?, ?> request(TestProject project, String command) {
        return project.json("app/build/stub/" + command + ".json");
    }

    /** Paths of a request relative to the root of the build. */
    private static List<String> relative(TestProject project, Object paths) {
        String root = project.directory.toString().replace('\\', '/') + "/";
        return ((List<?>) paths).stream().map(path -> ((String) path).replace(root, "")).toList();
    }

    private static List<String> layout(TestProject project, String command, String member) {
        return relative(project, ((Map<?, ?>) request(project, command).get("project")).get(member));
    }

    /** What the engine may ignore, or {@code null} if the plugin names nothing. */
    private static List<String> unrelated(TestProject project) {
        Object directories = request(project, "plan").get("unrelatedDirs");
        return directories == null ? null : relative(project, directories);
    }

    /** The entries of the other projects on the class path of the tests, without digests. */
    private static List<String> classPath(TestProject project) {
        Map<?, ?> tasks = (Map<?, ?>) request(project, "plan").get("testTasks");
        return ((List<?>) ((Map<?, ?>) tasks.get(":app:test")).get("classpath")).stream().map(String.class::cast)
                .filter(entry -> entry.startsWith(":")).map(entry -> entry.replaceAll(" [0-9a-f]{64}$", "")).toList();
    }

    /** The library comes as a jar, and brings the library that it uses itself. */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void coversTheProjectsOnTheClassPathOfTheTests(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = build("").gradleVersion(version.isEmpty() ? null : version);
        // Nothing is built yet, and the graph needs the classes of all of them.
        BuildResult first = project.run(GRAPH);
        assertNotNull(first.task(":base:classes"), first.getOutput());
        assertEquals(ALL, layout(project, "graph", "mainClassDirs"));

        BuildResult result = project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of("app/src/main/java", "base/src/main/java", "lib/src/main/java"),
                layout(project, "plan", "mainSourceDirs"));
        assertEquals(List.of("app/src/main/resources", "base/src/main/resources", "lib/src/main/resources"),
                layout(project, "plan", "mainResourceDirs"));
        assertEquals(List.of("app/src/test/java"), layout(project, "plan", "testSourceDirs"));
        assertEquals(List.of(":lib/lib.jar (project)", ":lib/lib.jar!META-INF/MANIFEST.MF",
                ":base/base.jar (project)", ":base/base.jar!META-INF/MANIFEST.MF"), classPath(project));
        assertEquals(List.of("base/src/test/java", "base/src/test/resources", "lib/src/test/java",
                "lib/src/test/resources", "tools"), unrelated(project));
        assertFalse(result.getOutput().contains("Note: every change in"), result.getOutput());

        // The recorder needs the same class directories, and a test task then waits for the graph of them.
        project.runTwice(MERGE, COLLECT);
        assertEquals(ALL, layout(project, "merge", "mainClassDirs"));
        assertTrue(project.exists("app/.test-gate/baseline/receipt.json"));
    }

    @Test
    void coversProjectsThatComeAsClassDirectories() {
        TestProject project = build("""
                configurations.testRuntimeClasspath.attributes {
                    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                            objects.named(LibraryElements, LibraryElements.CLASSES))
                }
                """);
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(null, result.task(":lib:jar"), result.getOutput());
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of(":lib/build:classes/java/main (project)", ":base/build:classes/java/main (project)"),
                classPath(project));
    }

    /** A new dependency is another task graph: the configuration cache must not keep the old answer. */
    @Test
    void aChangedBuildScriptIsAskedAgain() {
        TestProject project = build("");
        project.runTwice(VERIFY);
        project.append("base/build.gradle", "dependencies { implementation project(':tools') }\n");
        project.runTwice(VERIFY);
        assertTrue(layout(project, "plan", "mainClassDirs").contains("tools/build/classes/java/main"));
        assertFalse(unrelated(project).contains("tools"));
        assertTrue(unrelated(project).contains("tools/src/test/java"));
    }

    /** Whoever declares an input there reads it: before the plan, after it, and on the class path. */
    @ParameterizedTest
    @ValueSource(strings = {
            "test.inputs.dir(rootProject.file('tools/data'))",
            "test.inputs.files(rootProject.fileTree('tools') { include '**/*.txt' })",
            "test.classpath += files('../tools/data')",
            "processResources.from(rootProject.file('tools/data'))",
            """
            def fetch = tasks.register('fetch') {
                inputs.file(rootProject.file('tools/data/value.txt'))
                doLast { }
            }
            test.dependsOn fetch"""})
    void aDirectoryThatATaskReadsIsNotUnrelated(String script) {
        TestProject project = build(script + "\n");
        project.runTwice(VERIFY);
        assertEquals(LIBRARY_TESTS, unrelated(project));
    }

    /** What such a project changes besides its classes cannot be told, so the engine must not know it at all. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "dependencies { annotationProcessor project(':lib') } "
                    + "| on the annotation processor path of :app:compileJava",
            "processResources.dependsOn ':lib:jar' "
                    + "| :app:processResources needs it and writes classes or resources"})
    void aProjectThatCanChangeResourcesIsNotCovered(String script, String reason) {
        TestProject project = build(script + "\n");
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(OWN, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of("tools"), unrelated(project));
        for (String library : List.of(":lib", ":base")) {
            assertTrue(result.getOutput().contains("Note: every change in " + library + " (" + reason
                    + ") runs all tests"), result.getOutput());
        }
    }

    /** The compiler puts constants of it into the classes, so it matters, but no test runs its code. */
    @Test
    void aProjectThatIsOnlyCompiledAgainstIsNeitherCoveredNorUnrelated() {
        TestProject project = build("dependencies { compileOnly project(':tools') }\n");
        project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(LIBRARY_TESTS, unrelated(project));
    }

    @Test
    void aProjectWithAUsedOneBelowItIsNotUnrelated() {
        TestProject project = build("dependencies { implementation project(':tools:inner') }\n");
        project.append("settings.gradle", "include 'tools:inner'\n");
        project.write("tools/inner/build.gradle", "plugins { id 'java-library' }\n");
        project.write("tools/inner/src/main/java/inner/Part.java", "package inner;\npublic class Part { }\n");
        project.runTwice(VERIFY);
        assertTrue(layout(project, "plan", "mainClassDirs").contains("tools/inner/build/classes/java/main"));
        assertFalse(unrelated(project).contains("tools"), unrelated(project).toString());
        assertTrue(unrelated(project).contains("tools/inner/src/test/java"), unrelated(project).toString());
    }

    @Test
    void isolatedProjectsAreAllUnknown() {
        TestProject project = build("");
        BuildResult result = project.runTwice(VERIFY, "-Dorg.gradle.unsafe.isolated-projects=true");
        assertEquals(OWN, layout(project, "plan", "mainClassDirs"));
        assertEquals(null, unrelated(project));
        assertEquals(List.of(), classPath(project));
        assertTrue(result.getOutput().contains("It also knows nothing about the code of these projects, so every "
                + "change there runs all tests."), result.getOutput());
    }

    /** Gradle evaluates the other projects while it puts the task graph together, which is too late to ask. */
    @Test
    void configureOnDemandLeavesThemUnknown() {
        TestProject project = build("").withoutConfigurationCache();
        BuildResult result = project.run(PLAN, "--configure-on-demand");
        assertEquals(OWN, layout(project, "plan", "mainClassDirs"));
        assertEquals(null, unrelated(project));
        assertTrue(result.getOutput().contains("Note: every change in other projects (Gradle configures on demand, so "
                + "their tasks are known too late) runs all tests"), result.getOutput());
    }
}
