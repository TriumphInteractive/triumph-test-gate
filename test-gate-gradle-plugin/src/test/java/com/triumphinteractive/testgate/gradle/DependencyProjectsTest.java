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

    private static final String GRAPH = ":app:testGateGraph";
    private static final String PLAN = ":app:testGatePlan";
    private static final String VERIFY = ":app:testGateVerify";
    private static final String MERGE = ":app:testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final List<String> OWN = List.of("app/build/classes/java/main");
    private static final List<String> ALL = List.of("app/build/classes/java/main", "base/build/classes/java/main",
            "lib/build/classes/java/main");
    private static final List<String> LIBRARIES = List.of("base/src/main/java", "lib/src/main/java");
    private static final List<String> LIBRARY_TESTS = List.of("base/src/test/java", "lib/src/test/java");
    private static final List<String> UNRELATED = List.of("base/src/test/java", "lib/src/test/java",
            "tools/src/main/java", "tools/src/test/java");

    /** Lets the tests use the class directories of other projects in the place of their jars. */
    private static final String CLASS_DIRECTORIES = """
            configurations.testRuntimeClasspath.attributes {
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                        objects.named(LibraryElements, LibraryElements.CLASSES))
            }
            """;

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

    private static List<String> planned(TestProject project, String member) {
        Object directories = request(project, "plan").get(member);
        return directories == null ? List.of() : relative(project, directories);
    }

    /** Where the engine may leave out an edit of a source file. */
    private static List<String> unrelated(TestProject project) {
        return planned(project, "unrelatedSourceDirs");
    }

    /** Where every edit runs everything, although the graph has the classes. */
    private static List<String> notFollowed(TestProject project) {
        return planned(project, "notFollowedDirs");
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

    /** The second consumer packages its own classes and compiles its tests against them. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void twoApplicationsUseTheSameLibrary(boolean both) {
        TestProject project = build("");
        project.append("settings.gradle", "include 'app2'\n");
        project.write("app2/build.gradle", both ? project.read("app/build.gradle") : """
                plugins { id 'java-library' }
                dependencies { implementation project(':lib') }
                """);
        project.write("app2/src/main/java/Second.java", "class Second { lib.Greeting word; }\n");
        if (both) {
            project.write("app2/src/test/java/SecondTest.java",
                    "class SecondTest { @org.junit.jupiter.api.Test void works() { new Second(); } }\n");
        }
        BuildResult result = project.runTwice("build", both ? "testGateVerify" : VERIFY);
        assertNotNull(result.task(":app2:jar"));
        assertEquals(List.of(), notFollowed(project), result.getOutput());
        assertFalse(result.getOutput().contains("Note: every change in"), result.getOutput());
    }

    /** Only the documentation archive uses the old pages. */
    @Test
    void aLooseArchiveReadsTheOutputOfDisabledJavadoc() {
        TestProject project = build("");
        project.append("lib/build.gradle", "java { withJavadocJar() }\njavadoc.enabled = false\n");
        project.write("lib/build/docs/javadoc/index.html", "old");
        BuildResult result = project.runTwice("build", VERIFY);
        assertEquals(TaskOutcome.SKIPPED, result.task(":lib:javadoc").getOutcome());
        assertNotNull(result.task(":lib:javadocJar"));
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** Both kinds of output checks survive two reads from the configuration cache. */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1"})
    void checksLooseOutputsOnEarlierGradleVersions(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = build("""
                tasks.register('seed') {
                    inputs.file('../tools/src/main/java/tools/Tool.java')
                    outputs.file('build/staging/message.txt')
                    enabled = false
                }
                test { inputs.files('build/staging/message.txt'); mustRunAfter 'seed' }
                """).gradleVersion(version);
        String[] arguments = {":lib:compileTestJava", ":app:seed", VERIFY};
        project.run(arguments);
        project.write("app/build/staging/message.txt", "old");
        BuildResult result = project.run(arguments);
        assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        assertEquals(LIBRARIES, notFollowed(project), result.getOutput());
        result = project.run(arguments);
        assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        assertEquals(List.of(), unrelated(project));
    }

    /** The Groovy compiler follows that of Java, and the library runs its own tests. */
    @Test
    void theTestsOfALibraryInACompleteBuildAreNoReason() {
        TestProject project = build("");
        project.append("lib/build.gradle", """
                apply plugin: 'groovy'
                dependencies { testImplementation localGroovy() }
                """ + TestProject.JUNIT);
        project.write("lib/src/test/java/lib/LibraryTest.java", """
                package lib;
                class LibraryTest {
                    @org.junit.jupiter.api.Test void works() { Greeting.text(); }
                }
                """);
        BuildResult result = project.runTwice("build", VERIFY);
        assertNotNull(result.task(":lib:test"));
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** The compiler of the tests of the library can make more than the classes of those tests. */
    @ParameterizedTest
    @ValueSource(strings = {
            "processTestResources { from '../lib/build/headers'; mustRunAfter ':lib:compileTestJava' }",
            "test { inputs.file('../lib/build/headers/Wire.h'); mustRunAfter ':lib:compileTestJava' }"})
    void anInputFromALooseTestCompilerCounts(String script) {
        TestProject project = build(script + "\n");
        project.append("lib/build.gradle", """
                compileTestJava.options.headerOutputDirectory = layout.buildDirectory.dir('headers')
                """);
        project.write("lib/src/test/java/Wire.java", "public class Wire { public native int read(); }\n");
        BuildResult result = project.runTwice(":lib:compileTestJava", VERIFY);
        assertTrue(project.exists("lib/build/headers/Wire.h"));
        assertEquals(LIBRARIES, notFollowed(project), result.getOutput());
    }

    /** A convention applies Groovy even where there are only Java sources and no Groovy dependency. */
    @Test
    void anIdleGroovyCompilerInACompleteBuildReadsNothing() {
        TestProject project = build("");
        project.write("build.gradle", "configure([project(':tools')]) { apply plugin: 'groovy' }\n");
        BuildResult result = project.runTwice("build", VERIFY);
        assertEquals(TaskOutcome.NO_SOURCE, result.task(":tools:compileGroovy").getOutcome());
        assertEquals(List.of(), notFollowed(project), result.getOutput());
    }

    /** Whatever Gradle finds out by inputs and outputs is no condition. */
    @Test
    void aTaskWithNothingToDoIsHeard() {
        TestProject project = build("");
        project.append("settings.gradle", "buildCache { local { directory = file('cache') } }\n");
        project.write("gradle.properties", "org.gradle.caching=true\n");
        // Its compiler for Groovy has no source, and it has no Groovy either.
        project.write("base/build.gradle", "plugins { id 'groovy'; id 'java-library' }\n");
        project.run(VERIFY);
        project.run(":lib:clean");
        BuildResult result = project.run(VERIFY);
        assertEquals(TaskOutcome.FROM_CACHE, result.task(":lib:compileJava").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, result.task(":base:compileJava").getOutcome());
        assertEquals(TaskOutcome.NO_SOURCE, result.task(":base:compileGroovy").getOutcome());
        assertEquals(TaskOutcome.NO_SOURCE, result.task(":app:processResources").getOutcome());
        assertEquals(List.of(), notFollowed(project), result.getOutput());
        assertTrue(unrelated(project).containsAll(UNRELATED), result.getOutput());
    }

    /** The task that writes the resource only reads a directory of its own project. */
    @Test
    void anUndeclaredUseBehindAnotherTaskIsFound() {
        TestProject project = build("""
                def message = tasks.register('message') {
                    mustRunAfter ':lib:jar'
                    inputs.file('../lib/build/libs/lib.jar')
                    def text = layout.buildDirectory.file('staging/message.txt')
                    outputs.file(text)
                    doLast { text.get().asFile.text = 'made with the library' }
                }
                processResources.from(message)
                """);
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(LIBRARIES, notFollowed(project));
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: :app:message reads what "
                + ":lib builds"), result.getOutput());
    }

    /** The class path names a link, or a directory with a link to a package, and the compiler names its directory. */
    @ParameterizedTest
    @ValueSource(strings = {"", "/lib"})
    void classesThatASkippedCompilerLeftAreFoundBehindALink(String inner) throws Exception {
        TestProject project = build("");
        project.write("app/build.gradle", project.read("app/build.gradle").replace("implementation project(':lib')",
                "implementation files('../alias').builtBy(':lib:compileJava'); implementation project(':base')"));
        project.append("lib/build.gradle", """
                def skip = providers.gradleProperty('skip').present
                compileJava.onlyIf { !skip }
                """);
        Files.createDirectories(directory.resolve("lib/build/classes/java/main" + inner));
        Files.createDirectories(directory.resolve("alias" + inner).getParent());
        try (TestLinks links = new TestLinks()) {
            links.add(directory.resolve("alias" + inner), directory.resolve("lib/build/classes/java/main" + inner));
            project.run(VERIFY);
            BuildResult result = project.fail(VERIFY, "-Pskip");
            assertTrue(result.getOutput().contains("A condition skipped :lib:compileJava, and :app:compileJava "
                    + "reads what it left"),
                    result.getOutput());
        }
    }

    /** A new dependency is another task graph: the configuration cache must not keep the old answer. */
    @Test
    void aChangedBuildScriptIsAskedAgain() {
        TestProject project = build("");
        project.runTwice(VERIFY);
        project.append("base/build.gradle", "dependencies { implementation project(':tools') }\n");
        project.runTwice(VERIFY);
        assertTrue(layout(project, "plan", "mainClassDirs").contains("tools/build/classes/java/main"));
        assertEquals(List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java"), unrelated(project));
    }

    /**
     * Whoever declares an input there reads it: the tests, what builds their class path, a task without outputs
     * before the classes, a task after the plan, and one that only comes after another task.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "test.inputs.dir(rootProject.file('tools/src/main/java'))",
            "test.inputs.files(rootProject.fileTree('tools') { include '**/*.java' })",
            "test.classpath += files('../tools/src/main/java')",
            "processResources.from(rootProject.file('tools/src/main/java'))",
            "testClasses.dependsOn seed",
            "test.dependsOn seed",
            "compileJava.finalizedBy seed"})
    void aDirectoryThatATaskReadsIsNotUnrelated(String script) {
        TestProject project = build("""
                def seed = tasks.register('seed') {
                    inputs.file(rootProject.file('tools/src/main/java/tools/Tool.java'))
                    doLast { }
                }
                """ + script + "\n");
        project.runTwice(VERIFY);
        assertEquals(List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java"), unrelated(project));
    }

    /**
     * Nothing says that the tests need such a task, and it can still run before them and leave something. This is known
     * only when the task graph is ready.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "test.mustRunAfter ':tools:seed'", "test.shouldRunAfter ':tools:seed'"})
    void aProjectWithAnotherScheduledTaskIsNotUnrelated(String order) {
        TestProject project = build(order + "\n");
        project.append("tools/build.gradle", "tasks.register('seed') { doLast { } }\n");
        project.runTwice(VERIFY, ":tools:seed");
        assertEquals(LIBRARY_TESTS, unrelated(project));
        project.runTwice(VERIFY, ":lib:compileTestJava");
        assertEquals(List.of("base/src/test/java", "tools/src/main/java", "tools/src/test/java"), unrelated(project));
        project.runTwice(VERIFY);
        assertEquals(UNRELATED, unrelated(project));
    }

    /** The tests are not scheduled then, and what they depend on counts all the same. */
    @Test
    void aPlanAloneKnowsWhatTheTestsDependOn() {
        TestProject project = build("test.dependsOn ':tools:seed'\n");
        project.append("tools/build.gradle", """
                tasks.register('seed') {
                    inputs.dir(rootProject.file('lib/src/main/java'))
                    doLast { }
                }
                """);
        project.runTwice(PLAN);
        assertEquals(LIBRARY_TESTS, unrelated(project));
        assertEquals(List.of("lib/src/main/java"), notFollowed(project));
    }

    /** Gradle itself never asks for the dependencies of the tests in such a build. */
    @Test
    void dependenciesThatCannotBeFoundLeaveTheOtherProjectsUnknown() {
        TestProject project = build("test.dependsOn { throw new IllegalStateException('not known') }\n");
        BuildResult result = project.runTwice(PLAN);
        assertEquals(OWN, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of(), unrelated(project));
        assertTrue(result.getOutput().contains("Note: every change in other projects runs all tests: Gradle does not "
                + "say what the tests use of them ("), result.getOutput());
    }

    /** A finalizer brings its project along, with everything that it needs. */
    @Test
    void theProjectOfAFinalizerIsNotUnrelated() {
        TestProject project = build("compileJava.finalizedBy ':tools:seed'\n");
        project.append("tools/build.gradle", "tasks.register('seed') { doLast { } }\n");
        project.runTwice(VERIFY);
        assertEquals(LIBRARY_TESTS, unrelated(project));
    }

    /**
     * Nothing tells when such a report runs and who finds its result, for example through a file tree over an output
     * that is still empty when the plan is made. One that needs the tests comes after them.
     */
    @ParameterizedTest
    @CsvSource({"true, ''", "false, dependsOn ':app:test'"})
    void aLooseTaskThatReadsSourcesCountsUnlessItWaitsForTheTests(boolean counts, String order) {
        TestProject project = build("");
        project.append("lib/build.gradle", """
                compileJava.finalizedBy tasks.register('report') {
                    inputs.dir('src/main/java')
                    outputs.dir(layout.buildDirectory.dir('report'))
                    %s
                    def report = layout.buildDirectory.file('report/index.txt')
                    doLast { report.get().asFile.text = 'report' }
                }
                """.formatted(order));
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(counts ? List.of("lib/src/main/java") : List.of(), notFollowed(project));
        assertEquals(counts, result.getOutput().contains(
                "Note: every change in :lib runs all tests: :lib:report reads its sources."), result.getOutput());
    }

    /** What such a project changes besides its classes cannot be told. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "dependencies { annotationProcessor project(':lib') } "
                    + "| the annotation processors of :app:compileJava use it",
            "processResources.dependsOn ':lib:jar' "
                    + "| :app:processResources needs it and writes classes or resources",
            "compileJava { mustRunAfter ':lib:jar'; "
                    + "options.annotationProcessorPath = files('../lib/build/libs/lib.jar') } "
                    + "| an annotation processor path has a file that this build makes",
            "processResources { mustRunAfter ':lib:jar'; from '../lib/build/libs/lib.jar' } "
                    + "| :app:processResources reads what :lib builds"})
    void aProjectThatCanChangeResourcesIsNotFollowed(String script, String reason) {
        TestProject project = build(script + "\n");
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(LIBRARIES, notFollowed(project));
        for (String library : List.of(":lib", ":base")) {
            assertTrue(result.getOutput().contains("Note: every change in " + library + " runs all tests: " + reason),
                    result.getOutput());
        }
    }

    /** The resource has the text of the source, and the classes say nothing about a comment in it. */
    @Test
    void aLibraryWhoseSourcesAreCopiedIsNotFollowed() {
        TestProject project = build("processResources.from(rootProject.file('lib/src/main/java/lib/Greeting.java'))\n");
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(List.of("lib/src/main/java"), notFollowed(project));
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: :app:processResources reads "
                + "its sources."), result.getOutput());
    }

    /** Every Grails plugin has this task. What the tests find of it is in the jar, which the gate compares. */
    @Test
    void theTagLibraryIndexOfGrailsIsNoOtherReader() {
        TestProject project = build("");
        project.write("buildSrc/src/main/java/org/grails/gradle/plugin/views/gsp/GenerateTagLibraryIndexTask.java", """
                package org.grails.gradle.plugin.views.gsp;
                public abstract class GenerateTagLibraryIndexTask extends org.gradle.api.DefaultTask { }
                """);
        project.append("lib/build.gradle", """
                def index = tasks.register('index', org.grails.gradle.plugin.views.gsp.GenerateTagLibraryIndexTask) {
                    def file = layout.buildDirectory.file('index/tags.properties')
                    inputs.dir('src/main/java')
                    outputs.file(file)
                    doLast { file.get().asFile.text = 'tags=stars' }
                }
                jar.from(index)
                """);
        project.runTwice(VERIFY);
        assertEquals(List.of(), notFollowed(project));
        assertTrue(classPath(project).contains(":lib/lib.jar!tags.properties"), classPath(project).toString());
    }

    /** Every Grails build has these tasks. The pages are compiled, and the name is for an archive. */
    @Test
    void whatGrailsMakesWithTheClassesOfAPluginIsNoReason() {
        TestProject project = build("");
        for (String type : List.of("scaffolding.GenerateScaffoldedViewsTask", "run.FindMainClassTask")) {
            String name = type.replaceAll(".*\\.", "");
            project.write("buildSrc/src/main/java/org/grails/gradle/plugin/" + type.replace('.', '/') + ".java", """
                    package org.grails.gradle.plugin.%s;
                    public abstract class %s extends org.gradle.api.DefaultTask { }
                    """.formatted(type.replaceAll("\\..*", ""), name));
        }
        String tasks = """
                def views = tasks.register('views', org.grails.gradle.plugin.scaffolding.GenerateScaffoldedViewsTask) {
                    inputs.files(sourceSets.main.runtimeClasspath)
                    doLast { }
                }
                def name = tasks.register('name', org.grails.gradle.plugin.run.FindMainClassTask) {
                    inputs.files(sourceSets.main.runtimeClasspath)
                    doLast { }
                }
                """;
        project.append("app/build.gradle", tasks + "testClasses.dependsOn views\n");
        project.append("lib/build.gradle", tasks + "jar.dependsOn views\n");
        project.runTwice(VERIFY, ":app:name", ":lib:name");
        assertEquals(List.of(), notFollowed(project));
        project.append("lib/build.gradle", "jar.dependsOn name\n");
        project.runTwice(VERIFY);
        assertEquals(LIBRARIES, notFollowed(project));
    }

    /** The tests need the compiler of the library only, so the gate must not wait for more than that. */
    @ParameterizedTest
    @ValueSource(strings = {"classes.dependsOn ':app:test'", "classes.mustRunAfter ':app:test'",
            "jar.mustRunAfter ':app:test'"})
    void aLibraryTaskAfterTheTestsThatTheyDoNotNeedIsNoCircle(String script) {
        TestProject project = build(CLASS_DIRECTORIES);
        project.append("lib/build.gradle", script + "\n");
        project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of(), notFollowed(project));
        project.runTwice(MERGE, COLLECT);
    }

    /** What reads the file for one of them decides nothing about the other. */
    @Test
    void projectsThatShareASourceDirectoryAreNotFollowed() {
        TestProject project = build("");
        project.write("common/Shared.java", "class Shared { }\n");
        project.append("lib/build.gradle", "sourceSets.main.java.srcDir '../common'\n");
        project.append("base/build.gradle", "sourceSets.main.java.srcDir '../common'\n");
        BuildResult result = project.runTwice(VERIFY);
        assertEquals(List.of("base/src/main/java", "common", "lib/src/main/java"), notFollowed(project));
        assertTrue(result.getOutput().contains("Note: every change in :lib runs all tests: it shares sources with "
                + ":base."), result.getOutput());
    }

    /** The compiler puts constants of it into the classes, so it matters, but no test runs its code. */
    @Test
    void aProjectThatIsOnlyCompiledAgainstIsNeitherCoveredNorUnrelated() {
        TestProject project = build("dependencies { compileOnly project(':tools') }\n");
        project.runTwice(VERIFY);
        assertEquals(ALL, layout(project, "plan", "mainClassDirs"));
        assertEquals(LIBRARY_TESTS, unrelated(project));
    }

    /** Such a directory has more than sources, for example the build script. */
    @Test
    void aWholeProjectDirectoryIsNotUnrelated() {
        TestProject project = build("");
        project.append("tools/build.gradle", "sourceSets.main.java.srcDirs = ['.']\n");
        project.runTwice(VERIFY);
        assertEquals(List.of("base/src/test/java", "lib/src/test/java", "tools/src/test/java"), unrelated(project));
    }

    @Test
    void isolatedProjectsAreAllUnknown() {
        TestProject project = build("");
        BuildResult result = project.runTwice(VERIFY, "-Dorg.gradle.unsafe.isolated-projects=true");
        assertEquals(OWN, layout(project, "plan", "mainClassDirs"));
        assertEquals(List.of(), unrelated(project));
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
        assertEquals(List.of(), unrelated(project));
        assertTrue(result.getOutput().contains("Note: every change in other projects runs all tests: Gradle "
                + "configures on demand, so their tasks are known too late."), result.getOutput());
    }
}
