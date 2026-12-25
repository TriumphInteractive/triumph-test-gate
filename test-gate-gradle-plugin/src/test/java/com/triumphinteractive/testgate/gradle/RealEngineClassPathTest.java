package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The published plugin, engine, and recorder with test class paths as ordinary builds have them: the jar of the project
 * in the place of its class directories, licenses in every jar, and a framework that starts from that jar.
 */
class RealEngineClassPathTest {

    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";
    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String SUITE = """
            testing.suites.register('integrationTest', JvmTestSuite) {
                useJUnitJupiter(junitVersion)
                dependencies { implementation project() }
            }
            """;
    private static final String FLOW_TEST = """
            package flow;
            import static org.junit.jupiter.api.Assertions.assertEquals;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            import com.example.shapes.%1$s;
            class %1$sFlowTest {
                @org.junit.jupiter.api.Test
                void area() { assertEquals(%2$s, new %1$s(%3$s).area(), 1e-9); }

                @org.junit.jupiter.api.Test
                void comesFromTheJarOfTheProject() {
                    String place = %1$s.class.getProtectionDomain().getCodeSource().getLocation().getPath();
                    assertTrue(place.endsWith("/build/libs/java-library-app.jar"), place);
                }
            }
            """;

    @TempDir
    Path directory;

    private TestProject fixture(String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    static void commit(Path repository) throws Exception {
        for (List<String> command : List.of(List.of("git", "init", "-q"),
                List.of("git", "-c", "core.autocrlf=false", "add", "-A"),
                List.of("git", "-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "x"))) {
            assertEquals(0, new ProcessBuilder(command).directory(repository.toFile()).inheritIO().start().waitFor());
        }
    }

    private static Object decision(TestProject project) {
        return project.json(SELECTION).get("decision");
    }

    private static void writeFlowTests(TestProject project) {
        project.write("src/integrationTest/java/flow/CircleFlowTest.java",
                FLOW_TEST.formatted("Circle", "Math.PI", "1"));
        project.write("src/integrationTest/java/flow/RectangleFlowTest.java",
                FLOW_TEST.formatted("Rectangle", "6.0", "2, 3"));
    }

    /**
     * The recorder knows a class of the project by its bytes, wherever it is loaded from, so the tests of the suite get
     * coverage like any other, and an edit selects those of them that it can reach. What else the jar has is compared
     * with the baseline.
     */
    @Test
    void suiteAgainstTheProjectJarIsRecordedAndSelected() throws Exception {
        TestProject project = fixture(SUITE + """
                jar {
                    from(layout.projectDirectory.files('LICENSE', 'NOTICE')) { into 'META-INF' }
                    manifest { attributes('Implementation-Version': providers.gradleProperty('rev').getOrElse('1.0')) }
                }
                """);
        project.write("LICENSE", "A license.\n");
        project.write("NOTICE", "A notice.\n");
        project.write("src/main/resources/shapes.properties", "unit=cm\n");
        writeFlowTests(project);
        project.write("src/integrationTest/java/flow/VersionFlowTest.java", """
                package flow;
                class VersionFlowTest {
                    @org.junit.jupiter.api.Test
                    void readsTheManifestOfTheJar() {
                        String version = com.example.shapes.Triangle.class.getPackage().getImplementationVersion();
                        org.junit.jupiter.api.Assertions.assertTrue(version.startsWith("1."), version);
                    }
                }
                """);
        commit(directory);

        // The engine accepts a recording only if every test that ran has its coverage.
        project.runTwice(MERGE, COLLECT);
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        assertEquals(Set.of("flow.CircleFlowTest", "flow.RectangleFlowTest", "flow.VersionFlowTest"),
                project.reports("integrationTest"));

        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("integrationTest"));
        assertTrue(project.passed());

        String circle = project.read(CIRCLE);
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED: flow.CircleFlowTest"), red.getOutput());
        assertEquals(Set.of("flow.CircleFlowTest"), project.reports("integrationTest"));
        project.write(CIRCLE, circle);

        // A resource is the same file in the directory and in the jar: the jar adds no reason of its own.
        project.write("src/main/resources/shapes.properties", "unit=mm\n");
        project.run(VERIFY);
        assertFalse(project.read(SELECTION).contains("TEST_CLASSPATH_CHANGED"), project.read(SELECTION));
        project.write("src/main/resources/shapes.properties", "unit=cm\n");

        // The manifest is in the jar only. Nothing knows which tests read it, so all of them run.
        BuildResult other = project.run(VERIFY, "-Prev=1.1");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("The class path of :integrationTest differs from the baseline: "
                + "java-library-app.jar!META-INF/MANIFEST.MF."), project.read(SELECTION));
        assertEquals(3, project.reports("integrationTest").size(), other.getOutput());
        assertTrue(other.getOutput().contains("Note: java-library-app.jar of this project has other content than in "
                + "the baseline, apart from its classes, so all tests run."), other.getOutput());
        assertTrue(project.passed());

        BuildResult wrong = project.fail(VERIFY, "-Prev=2.0");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(wrong.getOutput().contains("TEST_FAILED: flow.VersionFlowTest"), wrong.getOutput());
    }

    /** Libraries of a build with several projects, each with a license and a notice in its jar. */
    @Test
    void buildWithSeveralProjectsAndLicensesInEveryJar() throws Exception {
        TestProject project = fixture(SUITE + """
                dependencies { implementation project(':lib') }
                allprojects {
                    tasks.withType(Jar).configureEach {
                        from(rootProject.layout.projectDirectory.files('LICENSE', 'NOTICE')) { into 'META-INF' }
                    }
                }
                """);
        project.append("settings.gradle", "\ninclude 'lib'\n");
        project.write("lib/build.gradle", """
                plugins { id 'java-library' }
                java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                """);
        project.write("lib/src/main/java/demo/Part.java",
                "package demo;\npublic class Part {\n    public static int value() { return 1; }\n}\n");
        project.write("LICENSE", "A license.\n");
        project.write("NOTICE", "A notice.\n");
        writeFlowTests(project);
        project.write("src/test/java/demo/PartTest.java", """
                package demo;
                class PartTest {
                    @org.junit.jupiter.api.Test
                    void works() { org.junit.jupiter.api.Assertions.assertEquals(1, Part.value()); }
                }
                """);
        commit(directory);

        project.runTwice(MERGE, COLLECT);
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        project.runTwice(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("integrationTest"));
        assertEquals(Set.of(), project.reports("test"));
        assertTrue(project.passed());

        String circle = project.read(CIRCLE);
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED: flow.CircleFlowTest"), red.getOutput());
        assertEquals(Set.of("flow.CircleFlowTest"), project.reports("integrationTest"));
        project.write(CIRCLE, circle);

        // The license is in every jar, and no test is known to read it.
        project.write("LICENSE", "Another license.\n");
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("java-library-app.jar!META-INF/LICENSE"), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("lib.jar"), project.read(SELECTION));
        assertTrue(project.passed());
    }

    /** The first of two files with one name wins, so another order of the directories is another class path. */
    @Test
    void orderOfTheDirectoriesOfTheProjectAndThePropertiesOfThePlatformCount() throws Exception {
        TestProject project = fixture("""
                if (providers.gradleProperty('mainFirst').isPresent()) {
                    test.classpath = files(sourceSets.main.output, test.classpath)
                }
                """);
        project.write("src/test/resources/junit-platform.properties",
                "junit.jupiter.testinstance.lifecycle.default=per_method\n");
        commit(directory);
        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");
        assertTrue(all.size() > 1, all.toString());
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("test"));

        project.run(VERIFY, "-PmainFirst");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("The class path of :test differs from the baseline: the order."),
                project.read(SELECTION));
        assertEquals(all, project.reports("test"));

        // The JUnit Platform reads this file from the class path. It is a resource that no test is known to read.
        project.write("src/test/resources/junit-platform.properties",
                "junit.jupiter.testinstance.lifecycle.default=per_class\n");
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("junit-platform.properties"), project.read(SELECTION));
        assertEquals(all, project.reports("test"));
    }

    /**
     * Two places that decide what the tests see and that no source file stands for: a jar that the manifest of a
     * library names, and a line in an argument file of the test JVM. Git ignores both here, so only the plugin can
     * tell the engine that they changed.
     */
    @Test
    void jarThatAManifestNamesAndLineOfAnArgumentFileCount() throws Exception {
        TestProject project = fixture("""
                dependencies { testRuntimeOnly files('vendor/library.jar') }
                test.jvmArgs '@extra.args'
                """);
        project.write(".gitignore", "build/\n.gradle/\nvendor/\nextra.args\n");
        ClassPathTest.archive(project, "vendor/library.jar", "support.jar", java.util.Map.of());
        ClassPathTest.archive(project, "vendor/support.jar", null, java.util.Map.of("value.txt", "works"));
        String option = "-Djunit.jupiter.conditions.deactivate=*";
        project.write("extra.args", "# " + option + "\n");
        commit(directory);
        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");
        project.runTwice(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("test"));

        project.write("extra.args", option + "\n");
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("TEST_DISCOVERY_CHANGED"), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("file extra.args: " + option), project.read(SELECTION));
        assertEquals(all, project.reports("test"));
        project.write("extra.args", "# " + option + "\n");

        ClassPathTest.archive(project, "vendor/support.jar", null, java.util.Map.of("value.txt", "broken"));
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertTrue(project.read(SELECTION).contains("The class path of :test differs from the baseline: "
                + "library.jar -> support.jar."), project.read(SELECTION));
        assertFalse(project.read(SELECTION).contains("UNMAPPED_FILE"), project.read(SELECTION));
        assertEquals(all, project.reports("test"));
    }

    /**
     * Spring Boot starts the application of the suite from the jar of the project. The agent of the recorder separates
     * what runs while the context starts from what a test calls, also for classes that come from that jar.
     */
    @Test
    void springBootSuiteAgainstTheProjectJar() throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        String boot = System.getProperty("testgate.springBoot");
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'boot'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write("build.gradle", """
                plugins {
                    id 'java'
                    id 'org.springframework.boot' version '%1$s'
                    id 'com.triumphinteractive.test-gate.spring-boot' version '%2$s'
                }
                java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                repositories { %3$s; mavenCentral() }
                dependencies {
                    implementation platform('org.springframework.boot:spring-boot-dependencies:%1$s')
                    implementation 'org.springframework.boot:spring-boot-starter'
                    testImplementation 'org.springframework.boot:spring-boot-starter-test'
                    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
                }
                test { useJUnitPlatform() }
                // An ordinary task that writes into the resources of the project, and a condition for one build of
                // this test. The engine compares every file of a resource directory with the baseline, also a
                // generated one, so the file must be the same in every build: without the time of the build.
                springBoot {
                    buildInfo {
                        if (!providers.gradleProperty('time').isPresent()) {
                            excludes = ['time']
                        }
                    }
                }
                if (providers.gradleProperty('time').isPresent()) {
                    testGate.policy.ignored = ['build/bootBuildInfo/**']
                }
                if (providers.gradleProperty('noInfo').isPresent()) {
                    tasks.named('bootBuildInfo') { onlyIf { false } }
                }
                testing.suites.register('integrationTest', JvmTestSuite) {
                    useJUnitJupiter('%4$s')
                    dependencies {
                        implementation project()
                        implementation platform('org.springframework.boot:spring-boot-dependencies:%1$s')
                        implementation 'org.springframework.boot:spring-boot-starter-test'
                    }
                }
                """.formatted(boot, TestProject.VERSION, repository, System.getProperty("testgate.junit")));
        project.write(".gitignore", "build/\n.gradle/\n");
        project.write("src/main/java/demo/App.java", """
                package demo;
                @org.springframework.boot.autoconfigure.SpringBootApplication
                public class App { }
                """);
        String greeter = "src/main/java/demo/Greeter.java";
        project.write(greeter, service("Greeter", "hello"));
        project.write("src/main/java/demo/Other.java", service("Other", "other"));
        project.write("src/test/java/demo/GreeterTest.java", """
                package demo;
                class GreeterTest {
                    @org.junit.jupiter.api.Test
                    void says() { org.junit.jupiter.api.Assertions.assertEquals("hello", new Greeter().say()); }
                }
                """);
        for (String name : List.of("Greeter", "Other")) {
            project.write("src/integrationTest/java/flow/" + name + "FlowTest.java", """
                    package flow;
                    import static org.junit.jupiter.api.Assertions.assertEquals;
                    import static org.junit.jupiter.api.Assertions.assertTrue;
                    @org.springframework.boot.test.context.SpringBootTest(classes = demo.App.class)
                    class %1$sFlowTest {
                        @org.springframework.beans.factory.annotation.Autowired
                        demo.%1$s bean;

                        @org.junit.jupiter.api.Test
                        void says() {
                            assertEquals("%2$s", bean.say());
                            String place = demo.%1$s.class.getProtectionDomain().getCodeSource().getLocation().getPath();
                            assertTrue(place.endsWith("/build/libs/boot-plain.jar"), place);
                        }
                    }
                    """.formatted(name, name.equals("Greeter") ? "hello" : "other"));
        }
        commit(directory);

        project.run(MERGE, COLLECT);
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        assertEquals(Set.of("flow.GreeterFlowTest", "flow.OtherFlowTest"), project.reports("integrationTest"));
        project.run(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("integrationTest"));

        // With the time of the build in it, the file is another one in every build, and below META-INF: a full run,
        // also for a project that says that no test depends on the file.
        project.run(VERIFY, "-Ptime");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("POLICY_PATH"), RealEngineSelectionTest.codes(project, SELECTION));
        assertTrue(project.read(SELECTION).contains("build/bootBuildInfo/META-INF/build-info.properties matches the "
                + "rule core:meta-inf"), project.read(SELECTION));
        assertTrue(project.passed());

        // The context creates every bean, and only the tests of this one call the changed method.
        project.write(greeter, service("Greeter", "bye"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED: flow.GreeterFlowTest"), red.getOutput());
        assertEquals(Set.of("flow.GreeterFlowTest"), project.reports("integrationTest"));
        assertEquals(Set.of("demo.GreeterTest"), project.reports("test"));

        // The file that bootBuildInfo left would be tested as if this build had written it.
        BuildResult skipped = project.fail(VERIFY, "-PnoInfo");
        assertTrue(skipped.getOutput().contains("A condition skipped :bootBuildInfo, and :processResources reads what "
                + "it left from an earlier build: "), skipped.getOutput());
        assertTrue(skipped.getOutput().contains("build-info.properties. testGatePlan cannot go on"),
                skipped.getOutput());

        // Without that file the condition does no harm, and the run goes on to the red test.
        try (Stream<Path> files = Files.walk(directory.resolve("build/bootBuildInfo"))) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
        BuildResult without = project.fail(VERIFY, "-PnoInfo");
        assertTrue(without.getOutput().contains("TEST_FAILED: flow.GreeterFlowTest"), without.getOutput());
        assertFalse(without.getOutput().contains("A condition skipped"), without.getOutput());
    }

    private static String service(String name, String word) {
        return """
                package demo;
                @org.springframework.stereotype.Service
                public class %s {
                    public String say() {
                        return "%s";
                    }
                }
                """.formatted(name, word);
    }
}
