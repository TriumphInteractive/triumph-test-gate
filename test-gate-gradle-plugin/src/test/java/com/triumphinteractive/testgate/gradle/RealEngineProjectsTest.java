package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The published plugin, engine, and recorder: one project with a gate, and the projects that it uses or not. */
class RealEngineProjectsTest {

    private static final String VERIFY = ":app:testGateVerify";
    private static final String MERGE = ":app:testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "app/build/test-gate/selection.json";
    private static final String WORD = "base/src/main/java/base/Word.java";
    private static final String GREETING = "lib/src/main/java/lib/Greeting.java";
    private static final String NUMBER = "lib/src/main/java/lib/Number.java";

    @TempDir
    Path directory;

    /**
     * {@code app} has the gate and uses {@code lib}, which uses {@code base}. Nothing uses {@code tools}.
     * {@code GreetingTest} runs code of all three projects, {@code NumberTest} of two, and {@code OwnTest} of one.
     */
    private TestProject recorded() throws Exception {
        return recorded("");
    }

    private TestProject recorded(String script) throws Exception {
        return recorded(script, project -> { });
    }

    private TestProject recorded(String script, Consumer<TestProject> extra) throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'several'
                include 'app', 'lib', 'base', 'tools'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write(".gitignore", "build/\n.gradle/\n");
        project.write("app/build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate' version '%s'
                }
                java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                repositories { %s; mavenCentral() }
                dependencies { implementation project(':lib') }
                """.formatted(TestProject.VERSION, repository) + TestProject.JUNIT + script);
        for (String name : List.of("lib", "base", "tools")) {
            project.write(name + "/build.gradle", """
                    plugins { id 'java-library' }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                    """);
        }
        project.append("lib/build.gradle", "dependencies { implementation project(':base') }\n");
        project.write(WORD, type("base", "Word", "\"one\""));
        project.write(GREETING, type("lib", "Greeting", "Prefix.text() + base.Word.text()"));
        project.write("lib/src/main/java/lib/Prefix.java", type("lib", "Prefix", "\"\""));
        project.write(NUMBER, type("lib", "Number", "\"1\""));
        project.write("lib/src/main/resources/lib.txt", "1\n");
        project.write("lib/src/test/java/lib/LibTest.java", type("lib", "LibTest", "\"no test\""));
        project.write("tools/src/main/java/tools/Tool.java", type("tools", "Tool", "\"tool\""));
        project.write("app/src/main/java/demo/App.java", type("demo", "App", "lib.Greeting.text()"));
        project.write("app/src/main/java/demo/Own.java", type("demo", "Own", "\"own\""));
        test(project, "GreetingTest", "\"one\", App.text()");
        test(project, "NumberTest", "\"1\", lib.Number.text()");
        test(project, "OwnTest", "\"own\", Own.text()");
        extra.accept(project);
        RealEngineClassPathTest.commit(directory);
        project.runTwice(MERGE, COLLECT);
        assertTrue(project.exists("app/.test-gate/baseline/receipt.json"));
        return project;
    }

    private static String type(String packageName, String name, String text) {
        return "package " + packageName + ";\npublic class " + name + " {\n    public static String text() {\n"
                + "        return " + text + ";\n    }\n}\n";
    }

    private static void test(TestProject project, String name, String arguments) {
        project.write("app/src/test/java/demo/" + name + ".java", """
                package demo;
                class %s {
                    @org.junit.jupiter.api.Test
                    void works() throws Exception { org.junit.jupiter.api.Assertions.assertEquals(%s); }
                }
                """.formatted(name, arguments));
    }

    private static Set<String> executed(TestProject project) {
        File reports = project.directory.resolve("app/build/test-results/test").toFile();
        String[] files = reports.list((parent, name) -> name.matches("TEST-.*\\.xml"));
        return files == null ? Set.of() : Stream.of(files)
                .map(name -> name.replaceAll("^TEST-demo\\.|\\.xml$", "")).collect(Collectors.toSet());
    }

    private static void scoped(TestProject project, String... tests) {
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Set.of(tests), executed(project));
    }

    private static void full(TestProject project, String... codes) {
        assertEquals("FULL", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(List.of(codes), RealEngineSelectionTest.codes(project, SELECTION), project.read(SELECTION));
        assertEquals(Set.of("GreetingTest", "NumberTest", "OwnTest"), executed(project));
    }

    /** Each failing test must be among the selected ones, and the others must stay out. */
    @Test
    void editOfALibraryRunsTheTestsThatRunItsCode() throws Exception {
        TestProject project = recorded();
        project.runTwice(VERIFY);
        scoped(project);

        String number = project.read(NUMBER);
        project.write(NUMBER, number.replace("\"1\"", "\"2\""));
        BuildResult red = project.fail(VERIFY);
        scoped(project, "NumberTest");
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.NumberTest"), red.getOutput());
        project.write(NUMBER, number);

        // The library of the library.
        String word = project.read(WORD);
        project.write(WORD, word.replace("one", "two"));
        for (int run = 0; run < 2; run++) {
            red = project.fail(VERIFY);
            scoped(project, "GreetingTest");
            assertTrue(red.getOutput().contains("TEST_FAILED: demo.GreetingTest"), red.getOutput());
        }
        assertTrue(red.getOutput().contains("Reusing configuration cache."), red.getOutput());
        project.write(WORD, word);
        project.run(VERIFY);
        scoped(project);
    }

    @Test
    void aNewClassOfALibrarySelectsTheTestsOfItsUserAndADeletedOneRunsEverything() throws Exception {
        TestProject project = recorded();
        String greeting = project.read(GREETING);
        project.write("lib/src/main/java/lib/Fresh.java", type("lib", "Fresh", "\"new \""));
        project.write(GREETING, greeting.replace("Prefix.text()", "Fresh.text()"));
        BuildResult red = project.fail(VERIFY);
        scoped(project, "GreetingTest");
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.GreetingTest"), red.getOutput());

        // A task can have read the deleted file through a pattern, and nothing shows that any more.
        Files.delete(directory.resolve("lib/src/main/java/lib/Fresh.java"));
        Files.delete(directory.resolve("lib/src/main/java/lib/Prefix.java"));
        project.write(GREETING, greeting.replace("Prefix.text() + ", ""));
        project.run(VERIFY);
        full(project, "UNMAPPED_FILE");
        assertTrue(project.read("app/build/test-gate/receipt.json").contains("PASSED"));
    }

    @Test
    void changedFilesThatNoTestTaskHasToDoWithAreLeftOut() throws Exception {
        TestProject project = recorded();
        project.append("tools/src/main/java/tools/Tool.java", "// changed\n");
        project.write("tools/src/main/java/tools/More.java", type("tools", "More", "\"more\""));
        project.append("lib/src/test/java/lib/LibTest.java", "// changed\n");
        BuildResult result = project.runTwice(VERIFY);
        scoped(project);
        assertEquals(List.of("lib/src/test/java/lib/LibTest.java", "tools/src/main/java/tools/More.java",
                "tools/src/main/java/tools/Tool.java"), project.json(SELECTION).get("ignoredChanges"));
        assertTrue(result.getOutput().contains("  3 changed files belong to no project that a gated test task uses: "),
                result.getOutput());

        // Together with a change that matters, only that one counts.
        String number = project.read(NUMBER);
        project.write(NUMBER, number.replace("\"1\"", "\"2\""));
        project.fail(VERIFY);
        scoped(project, "NumberTest");
        project.write(NUMBER, number);

        // Only source files are left out, and only while they are there: who read a deleted one is not known.
        for (String other : List.of("notes.txt", "tools/notes.txt", "tools/src/main/java/tools/notes.txt",
                "tools/src/main/resources/tool.txt")) {
            project.write(other, "1\n");
            project.run(VERIFY);
            full(project, "UNMAPPED_FILE");
            Files.delete(directory.resolve(other));
        }
        Files.delete(directory.resolve("tools/src/main/java/tools/Tool.java"));
        for (int run = 0; run < 2; run++) {
            project.run(VERIFY);
            full(project, "UNMAPPED_FILE");
        }
    }

    /** The app has the text of a library class as a resource, and a test reads it. The classes do not show a comment. */
    @Test
    void commentInALibrarySourceThatIsAResourceTooRunsEverything() throws Exception {
        TestProject project = recorded(
                "processResources.from(rootProject.file('lib/src/main/java/lib/Number.java'))\n");
        project.run(VERIFY);
        scoped(project);
        project.append(NUMBER, "// changed\n");
        project.runTwice(VERIFY);
        full(project, "UNMAPPED_FILE");

        // The sources of another library are only compiled.
        project.write(NUMBER, project.read(NUMBER).replace("// changed\n", ""));
        project.append(WORD, "// changed\n");
        project.run(VERIFY);
        scoped(project);
    }

    /** The test declares the file by path. Only an order connects it to the task that left the file. */
    @Test
    void aDisabledLooseTaskLeftAnInputOfTheTest() throws Exception {
        TestProject project = recorded("""
                def seed = tasks.register('seed') {
                    def source = rootProject.file('tools/src/main/java/tools/Tool.java')
                    def message = layout.buildDirectory.file('test-data/message.txt')
                    inputs.file(source)
                    outputs.file(message)
                    enabled = !providers.gradleProperty('reuse').present
                    doLast { message.get().asFile.text = source.text }
                }
                test.inputs.file(layout.buildDirectory.file('test-data/message.txt'))
                test.mustRunAfter seed
                if (!providers.gradleProperty('reuse').present) { test.dependsOn seed }
                """, fixture -> test(fixture, "MessageTest", "false, java.nio.file.Files.readString("
                        + "java.nio.file.Path.of(\"build/test-data/message.txt\")).contains(\"changed\")"));
        String[] arguments = {":app:seed", VERIFY, "-Preuse", "-PtestGateMode=shadow"};
        project.run(arguments);
        project.append("tools/src/main/java/tools/Tool.java", "// changed\n");
        project.run(":app:seed");
        BuildResult result = project.fail(arguments);
        assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
        failsOnMessage(project, result);
    }

    /** The compiler inlines a constant into a native header. Its classes are in no source set. */
    @Test
    void aCompilerOutsideTheGraphMakesATestResource() throws Exception {
        String version = "base/src/main/java/base/Protocol.java";
        TestProject project = recorded("""
                def headers = layout.buildDirectory.dir('headers')
                def fixture = tasks.register('compileFixture', JavaCompile) {
                    source = fileTree('fixture')
                    classpath = files('../base/build/libs/base.jar')
                    mustRunAfter ':base:jar'
                    destinationDirectory = layout.buildDirectory.dir('fixture')
                    options.headerOutputDirectory = headers
                }
                processTestResources { dependsOn fixture; from headers }
                """, fixture -> {
                    fixture.write(version, "package base;\npublic class Protocol { public static final int V = 7; }\n");
                    fixture.write("app/fixture/Wire.java", """
                            public class Wire {
                                @java.lang.annotation.Native public static final int V = base.Protocol.V;
                                public native int read();
                            }
                            """);
                    test(fixture, "MessageTest", "true, " + resource("Wire.h") + ".contains(\"Wire_V 7L\")");
                });
        project.write(version, project.read(version).replace("7", "8"));
        failsOnMessage(project, project.fail(VERIFY, "-PtestGateMode=shadow"));
    }

    /** The jar that runs the generator is not the one on the test class path. */
    @Test
    void aLibraryRunsItsOwnGeneratorFromAnotherJar() throws Exception {
        String generator = "base/src/main/java/base/Generator.java";
        TestProject project = recorded("", fixture -> {
            fixture.append("base/build.gradle", """
                    def generatorJar = tasks.register('generatorJar', Jar) {
                        archiveClassifier = 'generator'
                        from compileJava.destinationDirectory
                    }
                    def message = tasks.register('message', JavaExec) {
                        classpath = files(generatorJar)
                        mainClass = 'base.Generator'
                        def output = layout.buildDirectory.file('staging/message.txt')
                        outputs.file(output)
                        args output.get().asFile.absolutePath
                    }
                    processResources.from(message)
                    """);
            fixture.write(generator, """
                    package base;
                    public class Generator {
                        public static void main(String[] args) throws Exception {
                            java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), "one");
                        }
                    }
                    """);
            test(fixture, "MessageTest", "\"one\", " + resource("message.txt"));
        });
        project.write(generator, project.read(generator).replace("one", "two"));
        failsOnMessage(project, project.fail(VERIFY, "-PtestGateMode=shadow"));
    }

    private static String resource(String name) {
        return "new String(getClass().getResourceAsStream(\"/" + name + "\").readAllBytes())";
    }

    private static void failsOnMessage(TestProject project, BuildResult result) {
        assertTrue(result.getOutput().contains("TEST_FAILED: demo.MessageTest"), result.getOutput());
        assertFalse(result.getOutput().contains("MISSED_FAILURE"), result.getOutput());
        assertEquals("FULL", project.json(SELECTION).get("decision"), project.read(SELECTION));
    }

    /** Build logic escalates wherever it is, and so does what no rule and no graph knows in a library. */
    @Test
    void buildFilesAndResourcesOfProjectsRunEverything() throws Exception {
        TestProject project = recorded();
        for (String script : List.of("lib/build.gradle", "base/build.gradle", "tools/build.gradle")) {
            String before = project.read(script);
            project.append(script, "// changed\n");
            project.run(VERIFY);
            // The rule says why it matters, and no graph has the file, as for the build script of the app.
            full(project, "POLICY_PATH", "UNMAPPED_FILE");
            project.write(script, before);
        }
        for (String file : List.of("lib/gradle.properties", "tools/more.versions.toml", "gradle/more.versions.toml")) {
            project.write(file, "# new\n");
            project.run(VERIFY);
            assertEquals("FULL", project.json(SELECTION).get("decision"), file);
            Files.delete(directory.resolve(file));
        }
        project.write("lib/src/main/resources/lib.txt", "2\n");
        project.run(VERIFY);
        full(project, "UNMAPPED_FILE");
    }

    /** The order of the class path decides which of them runs, and neither the graph nor the recording knows it. */
    @Test
    void differentClassesWithOneNameInTwoProjectsAreRefused() throws Exception {
        TestProject project = recorded();
        project.write("base/src/main/java/lib/Number.java", type("lib", "Number", "\"3\""));
        String output = project.fail(VERIFY).getOutput();
        assertTrue(output.contains("Different classes with the same name: "), output);
        for (String library : List.of("base", "lib")) {
            assertTrue(output.contains(directory.toRealPath().resolve(library
                    + "/build/classes/java/main/lib/Number.class").toString()), output);
        }
        assertTrue(output.contains("cannot tell which of the two a test runs"), output);
        assertFalse(project.exists("app/build/test-gate/receipt.json")
                && project.read("app/build/test-gate/receipt.json").contains("PASSED"), output);
    }
}
