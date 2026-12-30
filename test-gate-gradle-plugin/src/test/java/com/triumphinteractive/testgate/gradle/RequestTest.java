package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the engine is told. The stub engine rejects requests that do not follow the contract. */
class RequestTest {

    @TempDir
    Path directory;

    @Test
    void passesTheWholeExtension() {
        TestProject project = TestProject.java(directory, """
                def suffix = 'Test'
                testGate {
                    mode = 'shadow'
                    baseRef = 'origin/develop'
                    baseline {
                        coverageFile = layout.projectDirectory.file('base/c.json')
                        graphFile = layout.projectDirectory.file('base/g.json')
                        receiptFile = layout.projectDirectory.file('base/r.json')
                        requireSealed = false
                    }
                    policy {
                        alwaysFullRun {
                            paths('**/b/**', "**/a/**")
                            escalateOnBootSetTouch = false
                            enforceAppendOnlyTestEdits = false
                        }
                        bodyChanges = 'graph'
                        canaries = ["demo.Beta${suffix}", 'demo.AlphaTest']
                        disabledRules = ['core.locks']
                        ignored = ['notes/**']
                        sourceReadingTests = ['demo.AlphaTest': ["src/${suffix}/*.sql"]]
                    }
                    shadow {
                        killSwitchFile = layout.projectDirectory.file('switch.json')
                        tripOnMissedFailure = false
                        infrastructureFailures = ['demo.NetworkTest']
                    }
                }
                """);
        project.write("base/c.json", "{}");
        project.runTwice("testGateVerify", "-PtestGateForceFull=true");

        String root = project.directory.toString().replace('\\', '/');
        Map<String, Object> plan = project.request("plan");
        assertEquals("shadow", plan.get("mode"));
        assertEquals("origin/develop", plan.get("baseRef"));
        assertEquals(true, plan.get("forceFull"));
        Map<?, ?> baseline = (Map<?, ?>) plan.get("baseline");
        assertEquals(root + "/base/c.json", baseline.get("coverage"));
        assertEquals(null, baseline.get("graph"));
        assertEquals(false, baseline.get("requireSealed"));
        assertEquals(Map.of("alwaysFullRun", List.of("**/a/**", "**/b/**"), "escalateOnBootSetTouch", false,
                "bodyChanges", "graph", "enforceAppendOnlyTestEdits", false, "canaries", List.of("demo.AlphaTest", "demo.BetaTest"),
                "disabledRules", List.of("core.locks"), "ignored", List.of("notes/**"),
                "sourceReadingTests", Map.of("demo.AlphaTest", List.of("src/Test/*.sql"))), plan.get("policy"));

        assertEquals(List.of(root + "/base/c.json", root + "/base/g.json", root + "/base/r.json",
                root + "/switch-audit.log", root + "/switch.json"), project.request("graph").get("gateFiles"));

        Map<String, Object> verify = project.request("verify");
        assertEquals(root + "/switch.json", verify.get("killSwitch"));
        assertEquals(root + "/switch-audit.log", verify.get("auditLog"));
        assertEquals(false, verify.get("tripOnMissedFailure"));
        assertEquals(List.of("demo.NetworkTest"), verify.get("infrastructureFailures"));
        assertEquals(root + "/base/c.json", verify.get("baselineCoverage"));
        assertEquals(null, verify.get("baselineGraph"));
        assertEquals(root + "/build/test-gate/graph.json", verify.get("headGraph"));
        assertEquals(Map.of(":test", root + "/build/test-gate/executions/test.txt"), verify.get("executions"));
        assertEquals(plan.get("toolchain"), verify.get("toolchain"));

        Map<?, ?> toolchain = (Map<?, ?>) plan.get("toolchain");
        assertEquals(Set.of("arch", "gradle", "os", "plugin"), toolchain.keySet());
        // The Java of a task is one of its settings and nowhere else, so another Java is one difference and not two.
        String java = (String) discovery(project).get("java");
        assertTrue(java.startsWith(System.getProperty("java.runtime.version") + " "), java);
    }

    @Test
    void usesSafeDefaults() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        Map<String, Object> plan = project.request("plan");
        assertEquals("authoritative", plan.get("mode"));
        assertEquals(false, plan.get("forceFull"));
        assertEquals(true, ((Map<?, ?>) plan.get("baseline")).get("requireSealed"));
        Map<?, ?> policy = (Map<?, ?>) plan.get("policy");
        assertEquals(true, policy.get("escalateOnBootSetTouch"));
        assertEquals("recorded", policy.get("bodyChanges"));
        assertEquals(false, policy.get("enforceAppendOnlyTestEdits"));
        assertEquals(true, project.request("verify").get("tripOnMissedFailure"));
        assertTrue(((String) plan.get("killSwitch")).endsWith("/.test-gate/killswitch.json"));
    }

    /** The engine compares the settings of a task as text, so two patterns must not read like one with a comma. */
    @Test
    void listsOfPatternsAreUnambiguous() {
        TestProject project = TestProject.java(directory, """
                test.filter {
                    if (providers.gradleProperty('one').isPresent()) {
                        excludeTestsMatching '*GammaTest, *DeltaTest'
                    } else {
                        excludeTestsMatching '*GammaTest'
                        excludeTestsMatching '*DeltaTest'
                    }
                }
                test.useJUnitPlatform { includeTags 'fast', 'a "b"' }
                """);
        project.run("testGatePlan");
        Map<?, ?> two = discovery(project);
        assertEquals("[\"*DeltaTest\",\"*GammaTest\"]", two.get("filter.excludePatterns"));
        assertEquals("[\"a \\\"b\\\"\",\"fast\"]", two.get("includeTags"));
        assertEquals("[]", two.get("includes"));

        project.run("testGatePlan", "-Pone");
        assertEquals("[\"*GammaTest, *DeltaTest\"]", discovery(project).get("filter.excludePatterns"));
    }

    private static Map<?, ?> discovery(TestProject project) {
        Map<?, ?> tasks = (Map<?, ?>) project.request("plan").get("testTasks");
        return (Map<?, ?>) ((Map<?, ?>) tasks.get(":test")).get("discovery");
    }

    /** An edit of the build script is a full run until the next baseline, so the mode can come from outside. */
    @Test
    void modeCanComeFromAGradleProperty() {
        TestProject project = TestProject.java(directory, "");
        project.runTwice("testGateVerify", "-PtestGateMode=shadow");
        assertEquals("shadow", project.request("plan").get("mode"));

        BuildResult unknown = project.fail("testGateVerify", "-PtestGateMode=fast");
        assertTrue(unknown.getOutput().contains("-PtestGateMode is 'fast', but must be one of "
                + "[authoritative, preflight, shadow]"), unknown.getOutput());

        project.environment("ORG_GRADLE_PROJECT_testGateMode", "preflight").run("testGateVerify");
        assertEquals("preflight", project.request("plan").get("mode"));
        project.environment("ORG_GRADLE_PROJECT_testGateMode", "shadow");

        project.append("build.gradle", "testGate.mode = 'shadow'\n");
        project.run("testGateVerify", "-PtestGateMode=shadow");
        assertEquals("shadow", project.request("plan").get("mode"));
        BuildResult conflict = project.fail("testGateVerify", "-PtestGateMode=authoritative");
        assertTrue(conflict.getOutput().contains("-PtestGateMode=authoritative has no effect: the build script sets "
                + "testGate.mode to 'shadow'"), conflict.getOutput());
        assertFalse(project.exists("build/test-gate/selection.json"));
    }

    @Test
    void describesJavaGroovyAndKotlinSourceSets() {
        // Kotlin registers a source directory set named "kotlin" and adds its class directory. No Kotlin code needed.
        TestProject project = TestProject.java(directory, """
                sourceSets.each { set ->
                    def kotlin = objects.sourceDirectorySet('kotlin', 'Kotlin')
                    kotlin.srcDir("src/${set.name}/kotlin")
                    set.extensions.add(SourceDirectorySet, 'kotlin', kotlin)
                    set.output.classesDirs.from("build/classes/kotlin/${set.name}")
                }
                """);
        project.build("id 'groovy'\nid 'java-test-fixtures'\nid 'com.triumphinteractive.test-gate'",
                project.read("build.gradle").replaceFirst("(?s).*?\\R}\\R.*?\\R", ""));
        project.write("build/classes/kotlin/main/demo/K.class", "");
        project.write("build/classes/kotlin/test/demo/KTest.class", "");
        project.write("src/testFixtures/java/demo/Fixture.java", "package demo; public class Fixture { }");
        project.write("grails-app/views/index.gsp", "");
        project.run("testGateGraph");

        Map<?, ?> layout = (Map<?, ?>) project.request("graph").get("project");
        String root = project.directory.toString().replace('\\', '/') + "/";
        Function<Object, List<String>> relative = paths ->
                ((List<?>) paths).stream().map(path -> ((String) path).replace(root, "")).toList();
        assertEquals(root, layout.get("repoRoot") + "/");
        assertEquals(List.of("build/classes/java/main", "build/classes/java/testFixtures",
                "build/classes/kotlin/main"), relative.apply(layout.get("mainClassDirs")));
        assertEquals(List.of("build/classes/java/test", "build/classes/kotlin/test"),
                relative.apply(((Map<?, ?>) layout.get("testClassDirs")).get(":test")));
        assertEquals(List.of("src/main/groovy", "src/main/java", "src/main/kotlin", "src/testFixtures/groovy",
                "src/testFixtures/java", "src/testFixtures/kotlin"), relative.apply(layout.get("mainSourceDirs")));
        assertEquals(List.of("src/test/groovy", "src/test/java", "src/test/kotlin"),
                relative.apply(layout.get("testSourceDirs")));
        assertEquals(List.of("grails-app/views", "src/main/resources", "src/testFixtures/resources"),
                relative.apply(layout.get("mainResourceDirs")));
        assertEquals(List.of("src/test/resources"), relative.apply(layout.get("testResourceDirs")));
        assertEquals(List.of(), layout.get("adapters"));
    }

    @Test
    void addsPrecompiledGrailsViews() {
        TestProject project = TestProject.java(directory, "");
        project.write("buildSrc/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n");
        project.write("buildSrc/src/main/java/org/grails/gradle/plugin/views/gsp/FakeViewCompiler.java", """
                package org.grails.gradle.plugin.views.gsp;
                public abstract class FakeViewCompiler extends org.gradle.api.tasks.compile.AbstractCompile {
                    @org.gradle.api.tasks.TaskAction void compile() throws java.io.IOException {
                        java.io.File file = getDestinationDirectory().file("gsp_index.class").get().getAsFile();
                        file.getParentFile().mkdirs();
                        java.nio.file.Files.writeString(file.toPath(), "");
                    }
                }
                """);
        project.build("id 'java'\nid 'com.triumphinteractive.test-gate.grails'", TestProject.JUNIT + """
                tasks.register('compileGroovyPages', org.grails.gradle.plugin.views.gsp.FakeViewCompiler) {
                    destinationDirectory = layout.buildDirectory.dir('gsp-classes/main')
                    source 'grails-app/views'
                    classpath = files()
                }
                """);
        project.write("grails-app/views/index.gsp", "x");
        BuildResult result = project.run("testGateGraph");
        assertTrue(result.task(":compileGroovyPages") != null, result.getOutput());
        Map<?, ?> layout = (Map<?, ?>) project.request("graph").get("project");
        assertTrue(layout.get("mainClassDirs").toString().contains("/build/gsp-classes/main"), layout.toString());
        assertEquals(List.of("grails", "spring-boot"), layout.get("adapters"));
    }

    /** Looking for compiled views must not create the other compile tasks of a project. */
    @ParameterizedTest
    @ValueSource(strings = {"com.triumphinteractive.test-gate", "com.triumphinteractive.test-gate.grails"})
    void createsNoCompileTaskThatItDoesNotNeed(String plugin) {
        TestProject project = TestProject.java(directory, "");
        project.build("id 'java-library'\nid '" + plugin + "'", TestProject.JUNIT + """
                tasks.register('compileOther', JavaCompile) { throw new GradleException('compileOther was created') }
                tasks.register('compileOtherViews', JavaCompile) {
                    throw new GradleException('compileOtherViews was created')
                }
                """);
        // The second one has the name of a compiler of views, so a Grails project looks at it.
        if (plugin.endsWith(".grails")) {
            assertTrue(project.fail("testGateVerify").getOutput().contains("compileOtherViews was created"));
            project.write("build.gradle", project.read("build.gradle").replace("compileOtherViews", "compileMore"));
        }
        project.runTwice("testGateVerify");
        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
    }

    /**
     * The engine reads what an annotation of a library is composed of, and for that it gets the files that the tests
     * of each task run with, as they are when the plan is made.
     */
    @Test
    void sendsTheClassPathOfEachTestTaskInOrder() {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                // What the test JVM of each task gets, written by the task itself.
                tasks.withType(Test).configureEach { task ->
                    def seen = layout.buildDirectory.file("classpath-${task.name}.txt")
                    doFirst { seen.get().asFile.text = classpath.files.join('\\n') }
                }
                """);
        project.test("integrationTest", "FlowTest", "new Calculator();");

        project.runTwice("testGateVerify");

        Map<?, ?> sent = (Map<?, ?>) project.request("plan").get("testClasspath");
        assertEquals(Set.of(":test", ":integrationTest"), sent.keySet());
        for (String task : List.of("test", "integrationTest")) {
            List<String> seen = project.read("build/classpath-" + task + ".txt").lines()
                    .map(file -> file.replace('\\', '/')).toList();
            assertEquals(seen, sent.get(":" + task), task);
            assertTrue(seen.size() > 3, seen.toString());
        }
        String root = project.directory.toString().replace('\\', '/');
        assertTrue(((List<?>) sent.get(":test")).contains(root + "/build/classes/java/main"), sent.toString());
        assertTrue(((List<?>) sent.get(":integrationTest")).contains(root + "/build/libs/sample.jar"), sent.toString());
        // A recording has other files on these class paths, and its engine command does not select anything.
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        assertFalse(project.request("merge").containsKey("testClasspath"));
    }

    @Test
    void findsTheRepositoryRootAboveTheProject() {
        TestProject project = TestProject.java(directory.resolve("service"), "");
        project.write("../.git", "gitdir: elsewhere");
        project.directory.resolve(".git").toFile().delete();
        project.run("testGateGraph");
        Map<?, ?> layout = (Map<?, ?>) project.request("graph").get("project");
        assertEquals(layout.get("repoRoot") + "/service", layout.get("projectDir"));
    }

    @Test
    void explainsAndClears() {
        TestProject project = TestProject.java(directory, "");
        assertTrue(project.run("testGateExplain", "--file", "src\\main\\A.java", "--test", "demo.AlphaTest")
                .getOutput().contains("explained src/main/A.java and demo.AlphaTest"));
        assertTrue(project.run("testGateExplain", "--test=demo.AlphaTest").getOutput()
                .contains("explained null and demo.AlphaTest"));
        assertTrue(project.fail("testGateExplain").getOutput().contains("needs --file, --test, or both"));

        project.write(".test-gate/killswitch.json", "{}");
        assertTrue(project.fail("testGateClearKillSwitch").getOutput().contains("needs --reason"));
        assertTrue(project.fail("testGateClearKillSwitch", "--reason", " ").getOutput().contains("needs --reason"));
        assertTrue(project.exists(".test-gate/killswitch.json"));
        project.run("testGateClearKillSwitch", "--reason", "added the missing edge");
        assertFalse(project.exists(".test-gate/killswitch.json"));
        assertEquals("added the missing edge\n", project.read(".test-gate/killswitch-audit.log"));
    }

    @Test
    void failsWithoutTestTasks() {
        TestProject project = new TestProject(directory);
        project.build("id 'com.triumphinteractive.test-gate'", "");
        BuildResult result = project.fail("testGateVerify");
        assertTrue(result.getOutput().contains("has no Test task to control"), result.getOutput());
    }

    @Test
    void versionAlignmentOfOtherPluginsDoesNotReachTheEngine() {
        TestProject project = TestProject.java(directory, """
                configurations.all {
                    resolutionStrategy.eachDependency {
                        if (it.requested.name.startsWith('test-gate-')) { it.useVersion('0.0.0') }
                    }
                }
                """);
        project.run("testGateGraph");
    }
}
