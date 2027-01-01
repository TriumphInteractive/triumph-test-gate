package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the plugin finds out about the other projects of a build, as the engine gets it. */
class DependencyProjectsTest {

    static final String GRAPH = ":app:testGateGraph";
    static final String PLAN = ":app:testGatePlan";
    static final String VERIFY = ":app:testGateVerify";
    static final String MERGE = ":app:testGateMergeCoverage";
    static final String COLLECT = "-PtestGateCollect=true";
    static final List<String> OWN = List.of("app/build/classes/java/main");
    static final List<String> ALL = List.of("app/build/classes/java/main", "base/build/classes/java/main",
            "lib/build/classes/java/main");
    static final List<String> LIBRARIES = List.of("base/src/main/java", "lib/src/main/java");
    static final List<String> LIBRARY_TESTS = List.of("base/src/test/java", "lib/src/test/java");
    static final List<String> UNRELATED = List.of("base/src/test/java", "lib/src/test/java",
            "tools/src/main/java", "tools/src/test/java");

    /** Lets the tests use the class directories of other projects in the place of their jars. */
    static final String CLASS_DIRECTORIES = """
            configurations.testRuntimeClasspath.attributes {
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                        objects.named(LibraryElements, LibraryElements.CLASSES))
            }
            """;

    @TempDir
    Path directory;

    private TestProject build(String script) {
        return build(directory, script);
    }

    /** {@code app} has the gate and uses {@code lib}, which uses {@code base}. Nothing uses {@code tools}. */
    static TestProject build(Path directory, String script) {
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

    static Map<?, ?> request(TestProject project, String command) {
        return project.json("app/build/stub/" + command + ".json");
    }

    /** Paths of a request relative to the root of the build. */
    static List<String> relative(TestProject project, Object paths) {
        String root = project.directory.toString().replace('\\', '/') + "/";
        return ((List<?>) paths).stream().map(path -> ((String) path).replace(root, "")).toList();
    }

    static List<String> layout(TestProject project, String command, String member) {
        return relative(project, ((Map<?, ?>) request(project, command).get("project")).get(member));
    }

    static List<String> planned(TestProject project, String member) {
        Object directories = request(project, "plan").get(member);
        return directories == null ? List.of() : relative(project, directories);
    }

    /** Where the engine may leave out an edit of a source file. */
    static List<String> unrelated(TestProject project) {
        return planned(project, "unrelatedSourceDirs");
    }

    /** Where every edit runs everything, although the graph has the classes. */
    static List<String> notFollowed(TestProject project) {
        return planned(project, "notFollowedDirs");
    }

    /** The entries of the other projects on the class path of the tests, without digests. */
    static List<String> classPath(TestProject project) {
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
        assertEquals(List.of("base/build/classes/java/main", "lib/build/classes/java/main"),
                layout(project, "graph", "dependencyClassDirs"));

        BuildResult result = project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of("app/src/main/java", "base/src/main/java", "lib/src/main/java"),
                layout(project, "plan", "mainSourceDirs"));
        assertEquals(List.of("app/src/main/resources", "base/src/main/resources", "lib/src/main/resources"),
                layout(project, "plan", "mainResourceDirs"));
        assertEquals(List.of("app/src/test/java"), layout(project, "plan", "testSourceDirs"));
        assertEquals(List.of(":lib/lib.jar (project)", ":lib/lib.jar!META-INF/MANIFEST.MF",
                ":base/base.jar (project)", ":base/base.jar!META-INF/MANIFEST.MF"), classPath(project));
        assertEquals(UNRELATED, unrelated(project));
        // The compilers read the sources of the libraries, and that is no reason.
        assertEquals(List.of(), notFollowed(project));
        assertEquals(LIBRARIES, planned(project, "dependencySourceDirs"));
        assertFalse(result.getOutput().contains("Note: every change in"), result.getOutput());

        // The recorder needs the same class directories, and a test task then waits for the graph of them.
        project.runTwice(MERGE, COLLECT);
        assertEquals(ALL, layout(project, "merge", "mainClassDirs"));
        assertTrue(project.exists("app/.test-gate/baseline/receipt.json"));
    }

    @Test
    void coversProjectsThatComeAsClassDirectories() {
        TestProject project = build(CLASS_DIRECTORIES);
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(null, result.task(":lib:jar"), result.getOutput());
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of(":lib/build:classes/java/main (project)", ":base/build:classes/java/main (project)"),
                classPath(project));
    }

    /**
     * In a parallel build only a task of the same project may resolve a configuration. The Groovy compiler makes a new
     * one, like this, whenever somebody asks for its inputs.
     */
    @Test
    void aParallelBuildReadsTheInputsOfOtherProjects() {
        TestProject project = build("");
        project.write("gradle.properties", "org.gradle.parallel=true\n");
        project.append("lib/build.gradle", """
                compileJava.inputs.files({
                    configurations.detachedConfiguration(dependencies.project(path: ':base'))
                } as java.util.concurrent.Callable)
                """);
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(List.of(), notFollowed(project), result.getOutput());
        assertEquals(UNRELATED, unrelated(project));
        assertFalse(result.getOutput().contains("Note: every change in"), result.getOutput());

        // Without the answer of a project, its tasks may read everything.
        project.append("lib/build.gradle", """
                tasks.named { it == 'testGateReadInputs-app' }.configureEach { enabled = !project.hasProperty('blind') }
                compileJava.finalizedBy tasks.register('late') { inputs.file('build.gradle') }
                """);
        result = project.run(VERIFY, "-Pblind");
        assertEquals(List.of(), unrelated(project));
        assertTrue(notFollowed(project).containsAll(LIBRARIES), result.getOutput());
        assertTrue(result.getOutput().contains("Note: every change in :base runs all tests: it is not known what :lib:"),
                result.getOutput());

        project.withoutConfigurationCache().run(VERIFY);
        assertEquals(List.of(), notFollowed(project));
    }

    /**
     * The configuration cache stores an input that refers to its own task only with this task. One that runs before the
     * plan tells what it reads. For any other one of an unknown type nobody can.
     */
    @Test
    void anInputCanReferToItsTask() {
        TestProject project = build("");
        project.write("buildSrc/src/main/java/demo/ListTask.java", """
                package demo;
                import org.gradle.api.DefaultTask;
                import org.gradle.api.file.*;
                import org.gradle.api.provider.Property;
                import org.gradle.api.tasks.*;
                public abstract class ListTask extends DefaultTask {
                    @Input public abstract Property<String> getWord();
                    @Internal public abstract ConfigurableFileCollection getAll();
                    @InputFiles public FileCollection getChosen() {
                        return getAll().filter(file -> file.getName().contains(getWord().get()));
                    }
                    @TaskAction void list() { }
                }
                """);
        project.append("lib/build.gradle", """
                def list = tasks.register('list', demo.ListTask) {
                    word = providers.gradleProperty('word').orElse('nothing')
                    all.from(fileTree('src/main/java'))
                }
                jar.dependsOn list
                """);
        project.runTwice(VERIFY);
        assertEquals(List.of(), notFollowed(project));
        BuildResult result = project.runTwice(VERIFY, "-Pword=Greeting");
        assertEquals(List.of("lib/src/main/java"), notFollowed(project));
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: :lib:list reads its "
                + "sources."), result.getOutput());

        project.write("lib/build.gradle", project.read("lib/build.gradle").replace("jar.dependsOn list",
                "compileJava.finalizedBy list"));
        result = project.runTwice(VERIFY);
        assertEquals(LIBRARIES, notFollowed(project));
        assertEquals(List.of(), unrelated(project));
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: it is not known what "
                + ":lib:list reads, because a condition skipped it or it can run after testGatePlan."),
                result.getOutput());
    }

    /** The plan waits for this task, and what looks at the inputs in the other project does not. */
    @Test
    void whatRunsRightBeforeThePlanIsHeardToo() {
        TestProject project = build("""
                test.dependsOn ':lib:seed'
                testGatePlan.dependsOn ':lib:seed'
                """);
        project.append("lib/build.gradle", """
                tasks.register('seed') {
                    mustRunAfter 'testGateReadInputs-app'
                    inputs.file(rootProject.file('tools/src/main/java/tools/Tool.java'))
                    doLast { }
                }
                """);
        project.runTwice(VERIFY);
        assertEquals(List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java"), unrelated(project));
        assertEquals(List.of(), notFollowed(project));
    }

    /** The condition can read the inputs, and a test can see whether the task ran. */
    @ParameterizedTest
    @CsvSource({"onlyIf { false }, false", "enabled = false, true"})
    void aTaskThatAConditionSkipsMayHaveReadAnything(String skip, boolean harmless) {
        TestProject project = build("""
                testClasses.dependsOn tasks.register('seed') {
                    inputs.file(rootProject.file('tools/src/main/java/tools/Tool.java'))
                    %s
                    doLast { }
                }
                """.formatted(skip));
        project.runTwice(VERIFY);
        assertEquals(harmless ? UNRELATED : List.of(), unrelated(project));
        assertEquals(harmless ? List.of() : LIBRARIES, notFollowed(project));
    }

    /** What an earlier build left can be older or newer than the sources, and nobody looks at the inputs any more. */
    @ParameterizedTest
    @ValueSource(strings = {"test.dependsOn seed; testGatePlan.dependsOn seed", "test.dependsOn seed"})
    void aDisabledTaskThatLeftSomethingMayHaveReadAnything(String order) throws Exception {
        TestProject project = build("""
                def seed = tasks.register('seed') {
                    def source = rootProject.file('tools/src/main/java/tools/Tool.java')
                    def message = layout.buildDirectory.file('test-data/message.txt')
                    inputs.file(source)
                    outputs.file(message)
                    enabled = !providers.gradleProperty('reuse').present
                    doLast { message.get().asFile.text = source.text }
                }
                test.inputs.files(layout.buildDirectory.file('test-data/message.txt'))
                """ + order + "\n");
        project.runTwice(VERIFY, "-Preuse");
        assertEquals(UNRELATED, unrelated(project));
        project.run(VERIFY);
        assertEquals(List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java"), unrelated(project));
        BuildResult result = project.runTwice(VERIFY, "-Preuse");
        assertEquals(List.of(), unrelated(project));
        assertEquals(LIBRARIES, notFollowed(project));
        assertTrue(result.getOutput().contains(":app:seed"), result.getOutput());
        // The configuration cache must not remember that the file was there.
        Files.delete(directory.resolve("app/build/test-data/message.txt"));
        project.run(VERIFY, "-Preuse");
        assertEquals(UNRELATED, unrelated(project));
    }

    /** A resource task reads what a disabled task left, through a directory and an order alone. */
    @Test
    void aDisabledLooseTaskLeftAnInputOfAnotherTask() throws Exception {
        TestProject project = build("""
                def seed = tasks.register('seed') {
                    inputs.file('../tools/src/main/java/tools/Tool.java')
                    outputs.file('build/staging/message.txt')
                    enabled = false
                }
                processTestResources { from 'build/staging'; mustRunAfter seed }
                """);
        project.write("app/build/staging/message.txt", "left by seed");
        project.runTwice(":app:seed", VERIFY);
        assertEquals(List.of(), unrelated(project));
        assertEquals(LIBRARIES, notFollowed(project));
        Files.delete(directory.resolve("app/build/staging/message.txt"));
        project.run(":app:seed", VERIFY);
        assertEquals(UNRELATED, unrelated(project));
        assertEquals(List.of(), notFollowed(project));
    }

    /** A library often has such a task, and many builds switch it off on the machines of the developers. */
    @Test
    void aDisabledTaskThatNobodyNeedsReadsNothing() {
        TestProject project = build("");
        project.append("lib/build.gradle", """
                java { withSourcesJar() }
                sourcesJar.enabled = providers.gradleProperty('release').present
                """);
        project.runTwice(VERIFY, ":lib:assemble", "-Prelease");
        assertEquals(List.of("lib/src/main/java"), notFollowed(project));
        // It has left its archive.
        BuildResult result = project.runTwice(VERIFY, ":lib:assemble");
        assertEquals(TaskOutcome.SKIPPED, result.task(":lib:sourcesJar").getOutcome());
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** The marker is no input of the build script, so the configuration cache keeps the condition and asks it again. */
    @Test
    void aConditionIsAskedAgainWithTheConfigurationCache() {
        TestProject project = build("""
                testClasses.dependsOn tasks.register('seed') {
                    def marker = file('marker.txt')
                    inputs.file(marker)
                    inputs.file(rootProject.file('tools/src/main/java/tools/Tool.java'))
                    onlyIf { marker.text == 'run' }
                    doLast { }
                }
                """);
        project.write("app/marker.txt", "run");
        project.run(VERIFY);
        for (boolean run : List.of(true, false, true, false)) {
            project.write("app/marker.txt", run ? "run" : "skip");
            BuildResult result = project.run(VERIFY);
            assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(run ? TaskOutcome.SUCCESS : TaskOutcome.SKIPPED, result.task(":app:seed").getOutcome());
            assertEquals(run ? List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java") : List.of(),
                    unrelated(project));
            assertEquals(run ? List.of() : LIBRARIES, notFollowed(project));
        }
    }

    /** A comment in a file that is no source of the compiler decides whether it has any. */
    @ParameterizedTest
    @CsvSource({"tools/src/main/java/tools/Tool.java, base/src/test/java;lib/src/test/java;tools/src/test/java, ''",
            "lib/src/main/java/lib/Greeting.java, base/src/test/java;lib/src/test/java;tools/src/main/java;"
                    + "tools/src/test/java, lib/src/main/java"})
    void whatACompilerReadsBesidesItsSourcesCounts(String marker, String unrelated, String notFollowed) {
        TestProject project = build("""
                def fixture = tasks.register('compileFixture', JavaCompile) {
                    def marker = rootProject.file('%s')
                    inputs.file(marker)
                    source = files('fixture').asFileTree.matching { include { marker.text.contains('fixture') } }
                    classpath = files()
                    destinationDirectory = layout.buildDirectory.dir('fixture')
                }
                processTestResources.from(fixture)
                """.formatted(marker));
        project.write("app/fixture/Fixture.java", "class Fixture { }\n");
        String source = project.read(marker);
        for (boolean idle : List.of(false, true)) {
            project.write(marker, source + (idle ? "" : "// with the fixture\n"));
            project.run(VERIFY);
            assertEquals(!idle, project.exists("app/build/fixture/Fixture.class"));
            assertEquals(List.of(unrelated.split(";")), unrelated(project));
            assertEquals(notFollowed.isEmpty() ? List.of() : List.of(notFollowed), notFollowed(project));
        }
    }

    /** What a task makes with a library can be a resource, and the resource says nothing about the library. */
    @ParameterizedTest
    @CsvSource({"app, processResources.from(message)",
            "app, classes.dependsOn message; processResources { from 'build/staging'; mustRunAfter message }",
            "app, test.dependsOn message",
            "lib, processResources.from(message)",
            "lib, classes.dependsOn message; processResources { from 'build/staging'; mustRunAfter message }"})
    void aTaskThatReadsWhatALibraryBuildsCountsHoweverItIsConnected(String owner, String order) {
        TestProject project = build("");
        project.append(owner + "/build.gradle", """
                def message = tasks.register('message') {
                    inputs.files(%s)
                    def text = layout.buildDirectory.file('staging/message.txt')
                    outputs.file(text)
                    doLast { text.get().asFile.text = 'made with the library' }
                }
                %s
                """.formatted(owner.equals("app") ? "configurations.runtimeClasspath" : "compileJava", order));
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(LIBRARIES, notFollowed(project), result.getOutput());
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: "), result.getOutput());
    }

    /** Another build has made the jar, and nothing here says that the task needs that project. */
    @Test
    void aProjectWhoseOldJarATaskReadsIsNotUnrelated() {
        TestProject project = build("""
                classes.dependsOn tasks.register('message') {
                    inputs.files('../tools/build/libs/tools.jar')
                    doLast { }
                }
                """);
        project.run(":tools:jar");
        project.runTwice(VERIFY);
        assertEquals(LIBRARY_TESTS, unrelated(project));
        assertEquals(List.of(), notFollowed(project));
    }

    /** These run in every complete build beside the gate, and nothing that they make is for the tests. */
    @Test
    void theOtherTasksOfACompleteBuildAreNoReason() {
        TestProject project = build("");
        project.write("app/build.gradle", project.read("app/build.gradle").replace("id 'java-library'",
                "id 'java-library'; id 'application'; id 'war'") + "application.mainClass = 'demo.App'\n");
        BuildResult result = project.runTwice(VERIFY, "build");
        assertNotNull(result.task(":app:distZip"), result.getOutput());
        assertNotNull(result.task(":app:war"), result.getOutput());
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** An unused compiler that a condition skips may have no destination. */
    @Test
    void aLooseCompilerWithoutADestinationIsNoReasonOnItsOwn() {
        TestProject project = build("""
                tasks.register('compileUnused', JavaCompile) {
                    source = files()
                    classpath = files()
                    onlyIf { false }
                }
                """);
        BuildResult result = project.runTwice(":app:compileUnused", VERIFY);
        assertEquals(TaskOutcome.SKIPPED, result.task(":app:compileUnused").getOutcome());
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** A library can give its plain jar the name of the disabled application archive. */
    @Test
    void aDisabledArchiveNamesTheRuntimeJar() {
        TestProject project = build("");
        project.append("lib/build.gradle", """
                assemble.dependsOn tasks.register('bootJar', Jar) {
                    archiveClassifier = ''
                    enabled = false
                }
                """);
        BuildResult result = project.runTwice("build", VERIFY);
        assertEquals(TaskOutcome.SKIPPED, result.task(":lib:bootJar").getOutcome());
        assertTrue(project.exists("lib/build/libs/lib.jar"));
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** Only a writer that the reader waits for can replace a disabled one. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSecondWriterOfTheSameFile(boolean before) {
        TestProject project = build("""
                def message = layout.buildDirectory.file('staging/message.txt')
                tasks.register('old') {
                    inputs.file('../tools/src/main/java/tools/Tool.java')
                    outputs.file(message)
                    enabled = false
                }
                def fresh = tasks.register('fresh') {
                    inputs.property('text', 'new')
                    outputs.file(message)
                    doLast { message.get().asFile.text = 'new' }
                }
                processTestResources { from 'build/staging'; mustRunAfter 'old' }
                """ + (before ? "processTestResources.dependsOn fresh\n" : "fresh.configure { mustRunAfter test }\n"));
        project.write("app/build/staging/message.txt", "old");
        BuildResult result = project.runTwice(":app:old", VERIFY, ":app:fresh");
        assertEquals(before ? List.of() : LIBRARIES, notFollowed(project), result.getOutput());
    }
}
