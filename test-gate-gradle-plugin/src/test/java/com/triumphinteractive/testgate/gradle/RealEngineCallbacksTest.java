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
 * testGate.policy.perCallCallbacks from the build script to the recorder and to the engine, with both for real: the
 * recorder leaves a listed callback with its tests, and the engine binds the list to the baseline and to the plan.
 */
class RealEngineCallbacksTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String COVERAGE = ".test-gate/baseline/coverage.json";
    private static final String RESERVED = "policy.perCallCallbacks";
    private static final String CONTRACT = "org.springframework.util.StringValueResolver";
    private static final String ENTRY = CONTRACT + ".resolveStringValue";
    private static final String CALLBACK = "resolveStringValue(Ljava/lang/String;)Ljava/lang/String;";
    private static final String SHOUT = "src/main/java/demo/Shout.java";

    @TempDir
    Path directory;

    private static String shout(String result) {
        return """
                package demo;
                @org.springframework.stereotype.Component
                public class Shout implements org.springframework.util.StringValueResolver {
                    @Override
                    public String resolveStringValue(String text) { return %s; }
                }
                """.formatted(result);
    }

    private TestProject project() throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        String boot = System.getProperty("testgate.springBoot");
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'callbacks'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write("build.gradle", """
                plugins {
                    id 'java'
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
                def contracts = providers.gradleProperty('contracts').orNull
                testGate.policy.perCallCallbacks = contracts == null ? ['%4$s'] : contracts.tokenize(';')
                """.formatted(boot, TestProject.VERSION, repository, ENTRY));
        project.write(".gitignore", "build/\n.gradle/\n");
        project.write("src/main/java/demo/App.java", """
                package demo;
                @org.springframework.boot.autoconfigure.SpringBootApplication
                public class App { }
                """);
        // A method that a type of a library declares and that returns a value: the recorder takes it for something
        // that the library may keep, unless the build says that it is asked each time.
        project.write(SHOUT, shout("text.toUpperCase()"));
        project.write("src/main/java/demo/Other.java", """
                package demo;
                @org.springframework.stereotype.Component
                public class Other {
                    public String say() { return "other"; }
                }
                """);
        project.write("src/test/java/demo/ShoutTest.java", """
                package demo;
                @org.springframework.boot.test.context.SpringBootTest(classes = App.class)
                class ShoutTest {
                    @org.springframework.beans.factory.annotation.Autowired
                    Shout shout;

                    @org.junit.jupiter.api.Test
                    void shouts() {
                        org.junit.jupiter.api.Assertions.assertEquals("HELLO", shout.resolveStringValue("hello"));
                    }
                }
                """);
        project.write("src/test/java/demo/OtherTest.java", """
                package demo;
                @org.springframework.boot.test.context.SpringBootTest(classes = App.class)
                class OtherTest {
                    @org.springframework.beans.factory.annotation.Autowired
                    Other other;

                    @org.junit.jupiter.api.Test
                    void says() { org.junit.jupiter.api.Assertions.assertEquals("other", other.say()); }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        return project;
    }

    private static Object decision(TestProject project) {
        return project.json(SELECTION).get("decision");
    }

    private static List<String> codes(TestProject project) {
        return RealEngineSelectionTest.codes(project, SELECTION);
    }

    private static boolean inBootSet(TestProject project) {
        Object ofTask = ((Map<?, ?>) project.json(COVERAGE).get("bootMethods")).get(":test");
        Object methods = ((Map<?, ?>) ofTask).get("demo/Shout");
        assertTrue(methods instanceof List<?> list && list.contains("<init>()V"), String.valueOf(methods));
        return ((List<?>) methods).contains(CALLBACK);
    }

    private static boolean bound(TestProject project, String file) {
        return ((Map<?, ?>) project.json(file).get("toolchain")).containsKey(RESERVED);
    }

    @Test
    void aListedCallbackStaysWithItsTestsAndTheListIsBoundToTheBaseline() throws Exception {
        TestProject project = project();

        // Listed: the method is no callback for the recorder, so the two test classes that share the context do not
        // put it into the boot set, and the engine names the list in the toolchain of the baseline.
        project.run(MERGE, COLLECT);
        assertEquals(Set.of("demo.OtherTest", "demo.ShoutTest"), project.reports("test"));
        assertFalse(inBootSet(project), project.read(COVERAGE));
        assertTrue(bound(project, COVERAGE));
        Map<String, Object> policy = Map.of("perCallCallbacks", List.of(ENTRY));
        Map<String, Object> merge = project.json("build/tmp/testGateMergeCoverage/request.json");
        assertEquals(policy, merge.get("policy"));
        assertFalse(((Map<?, ?>) merge.get("toolchain")).containsKey(RESERVED));
        project.runTwice(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Set.of(), project.reports("test"));
        assertTrue(bound(project, SELECTION));
        assertTrue(bound(project, "build/test-gate/receipt.json"));
        assertTrue(project.passed());
        assertEquals(List.of(ENTRY), ((Map<?, ?>) project.json("build/tmp/testGatePlan/request.json").get("policy"))
                .get("perCallCallbacks"));
        assertEquals(policy, project.json("build/tmp/testGateVerify/request.json").get("policy"));

        // Another list than that of the recording: the recorder decided with the old one what belongs to a test.
        for (String other : List.of(CONTRACT + ".*", "")) {
            project.run(VERIFY, "-Pcontracts=" + other);
            assertEquals("FULL", decision(project), project.read(SELECTION));
            assertEquals(List.of("TOOLCHAIN_MISMATCH"), codes(project), project.read(SELECTION));
            assertEquals(Set.of("demo.OtherTest", "demo.ShoutTest"), project.reports("test"));
            assertTrue(project.passed());
        }

        // An entry that is no name: the engine says so with exit code 4, which is this one line, before any test.
        for (String malformed : List.of(CONTRACT + ".class", "resolveStringValue")) {
            BuildResult refused = project.fail(VERIFY, "-Pcontracts=" + malformed);
            String expected = "Configuration error (policy.perCallCallbacks): Invalid callback '" + malformed
                    + "'. Give a binary type name and a method name or *, for example a.b.Type.method or a.b.Type.*.";
            assertTrue(refused.getOutput().contains(expected), refused.getOutput());
            assertFalse(refused.getOutput().contains("exit code"), refused.getOutput());
            assertEquals(null, refused.task(":test"));
            assertFalse(project.exists(SELECTION));
            assertFalse(project.passed());
        }

        // The edit of the listed callback selects the test class that called it, and that test finds it.
        project.write(SHOUT, shout("text"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", decision(project), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of("demo.ShoutTest")), project.json(SELECTION).get("selectedTests"));
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.ShoutTest"), red.getOutput());
        assertEquals(Set.of("demo.ShoutTest"), project.reports("test"));

        // Without the entry, the same method is a callback in test classes that share a context, so it belongs to
        // the boot set, and the same edit runs everything. The list is what made the difference above.
        project.write(SHOUT, shout("text.toUpperCase()"));
        project.run(MERGE, COLLECT, "-Pcontracts=");
        assertTrue(inBootSet(project), project.read(COVERAGE));
        assertFalse(bound(project, COVERAGE));
        assertFalse(project.json("build/tmp/testGateMergeCoverage/request.json").containsKey("policy"));
        project.run(VERIFY, "-Pcontracts=");
        assertEquals("SCOPED", decision(project), project.read(SELECTION));

        // A list that is added after the recording does not narrow anything either.
        project.run(VERIFY);
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("TOOLCHAIN_MISMATCH"), codes(project), project.read(SELECTION));

        project.write(SHOUT, shout("text"));
        BuildResult full = project.fail(VERIFY, "-Pcontracts=");
        assertEquals("FULL", decision(project), project.read(SELECTION));
        assertEquals(List.of("BOOT_METHOD_CHANGED"), codes(project), project.read(SELECTION));
        assertTrue(full.getOutput().contains("TEST_FAILED: demo.ShoutTest"), full.getOutput());
        assertEquals(Set.of("demo.OtherTest", "demo.ShoutTest"), project.reports("test"));
    }
}
