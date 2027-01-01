package com.triumphinteractive.testgate.gradle;

import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.ALL;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.CLASS_DIRECTORIES;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.COLLECT;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.LIBRARIES;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.LIBRARY_TESTS;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.MERGE;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.OWN;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.PLAN;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.UNRELATED;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.VERIFY;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.classPath;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.layout;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.notFollowed;
import static com.triumphinteractive.testgate.gradle.DependencyProjectsTest.unrelated;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Split out from {@link DependencyProjectsTest} so parallel test forks balance evenly. */
class DependencyProjectsTasksTest {

    @TempDir
    Path directory;

    private TestProject build(String script) {
        return DependencyProjectsTest.build(directory, script);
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
