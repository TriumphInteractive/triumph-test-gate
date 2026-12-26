package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The published plugin, engine, and recorder on the plain Java fixture. */
class RealEngineTest {

    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";

    @TempDir
    Path directory;

    @Test
    void recordsPlansAndVerifies() throws Exception {
        TestProject project = fixture();

        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        Set<String> all = project.reports("test");
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));

        // Nothing changed, so nothing runs.
        project.run("testGateVerify");
        assertTrue(project.passed());
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertEquals(Set.of(), project.reports("test"));

        String circle = project.read(CIRCLE);
        assertTrue(circle.contains("Math.PI"), circle);
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        BuildResult red = project.fail("testGateVerify");
        assertTrue(red.getOutput().contains("TEST_FAILED"), red.getOutput());
        Set<String> selected = project.reports("test");
        assertTrue(selected.contains("com.example.shapes.CircleTest"), selected.toString());
        assertTrue(selected.size() < all.size(), selected.toString());
        assertFalse(project.passed());
        assertEquals("FAILED", project.json("build/test-gate/receipt.json").get("outcome"));

        project.write(CIRCLE, circle.replace("Math.PI", "(Math.PI)").replaceFirst("(?m)^}\\s*\\z",
                "\n    static int added() {\n        return 1;\n    }\n}\n"));
        project.run("testGateVerify");
        assertTrue(project.passed());
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertTrue(project.run("testGateExplain", "--file", CIRCLE, "--test", "com.example.shapes.CircleTest")
                .getOutput().contains("CircleTest"));

        BuildResult excluded = project.fail("testGateVerify", "-x", "test");
        assertTrue(excluded.getOutput().contains("The test gate needs :test, which -x excludes."),
                excluded.getOutput());

        project.append("build.gradle", "\n// changed\n");
        project.run("testGateVerify");
        assertEquals("FULL", project.json("build/test-gate/selection.json").get("decision"));
        assertEquals(all, project.reports("test"));
        assertTrue(project.passed());
    }

    @Test
    void trippedKillSwitchForcesFullRunsUntilCleared() throws Exception {
        TestProject project = fixture();
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        project.write(".test-gate/killswitch.json", "{}");
        project.run("testGateVerify");
        assertEquals("FULL", project.json("build/test-gate/selection.json").get("decision"));
        project.run("testGateClearKillSwitch", "--reason", "drill");
        assertTrue(project.read(".test-gate/killswitch-audit.log").contains("drill"));
        project.run("testGateVerify");
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
    }

    /** The test reads the text of a source file, which nothing tells the gate. */
    @Test
    void missedFailureNamesTheKillSwitchAndHowToClearIt() throws Exception {
        TestProject project = fixture();
        project.write("src/test/java/com/example/shapes/TextTest.java", """
                package com.example.shapes;
                import org.junit.jupiter.api.Assertions;
                import org.junit.jupiter.api.Test;
                class TextTest {
                    @Test void text() throws Exception {
                        Assertions.assertFalse(java.nio.file.Files.readString(java.nio.file.Path.of("FILE"))
                                .contains("BROKEN"));
                    }
                }
                """.replace("FILE", CIRCLE));
        RealEngineClassPathTest.commit(directory);
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        project.append(CIRCLE, "// BROKEN\n");
        String output = project.fail("testGateVerify", "-PtestGateMode=shadow").getOutput();
        String failure = output.substring(output.indexOf("* What went wrong:"));
        assertTrue(failure.contains("MISSED_FAILURE: com.example.shapes.TextTest failed in :test"), failure);
        assertTrue(failure.contains("The kill-switch is active, so every run is a full run: "
                + project.directory.resolve(".test-gate/killswitch.json")), failure);
        assertTrue(failure.contains("When the cause is fixed: testGateClearKillSwitch --reason "), failure);
        assertFalse(failure.contains("testGateExplain"), failure);
        assertTrue(project.exists(".test-gate/killswitch.json"));

        project.run("testGateClearKillSwitch", "--reason", "drill");
        assertFalse(project.exists(".test-gate/killswitch.json"));
    }

    @Test
    void worksWithGateFilesAtCustomPaths() throws Exception {
        TestProject project = fixture("""
                testGate {
                    baseline {
                        coverageFile = layout.projectDirectory.file('gate/c.json')
                        graphFile = layout.projectDirectory.file('gate/g.json')
                        receiptFile = layout.projectDirectory.file('gate/r.json')
                    }
                    shadow {
                        killSwitchFile = layout.projectDirectory.file('ops/switch.json')
                        auditLogFile = layout.projectDirectory.file('ops/log.txt')
                    }
                }
                """);
        project.write("ops/switch.json", "{}");
        project.run("testGateClearKillSwitch", "--reason", "drill");
        assertTrue(project.exists("ops/log.txt"));
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        // Again, now with an uncommitted baseline.
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        assertTrue(project.exists("gate/r.json"));
        assertFalse(project.exists(".test-gate"));

        String circle = project.read(CIRCLE);
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        assertTrue(project.fail("testGateVerify").getOutput().contains("TEST_FAILED"));
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        project.write(CIRCLE, circle);
        project.run("testGateVerify");
        assertTrue(project.passed());
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));

        project.write("ops/log2.txt", "");
        BuildResult dirty = project.fail("testGateMergeCoverage", "-PtestGateCollect=true");
        assertTrue(dirty.getOutput().contains("A baseline needs a clean working tree"), dirty.getOutput());
    }

    @Test
    void selectedClassWithoutTestsDoesNotFailTheGate() throws Exception {
        TestProject project = fixture();
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        project.write("src/test/java/com/example/shapes/ShapeError.java", """
                package com.example.shapes;
                class ShapeError extends org.opentest4j.AssertionFailedError {
                    private static final long serialVersionUID = 1;
                }
                """);
        BuildResult result = project.run("testGateVerify");
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertEquals(Map.of(":test", List.of("com.example.shapes.ShapeError")),
                project.json("build/test-gate/selection.json").get("selectedTests"));
        assertEquals(project.json("build/test-gate/selection.json").get("planId"),
                project.read("build/test-gate/executions/test.txt"));
        assertEquals(Set.of(), project.reports("test"));
        assertTrue(result.getOutput().contains("Note: "), result.getOutput());
        assertTrue(project.passed());
    }

    /** Gradle reads this, and refuses to load the plugin on an older JVM, before any class of it fails to load. */
    @Test
    void publishedPluginDeclaresTheJavaVersionThatGradleNeeds() throws IOException {
        Path module = Path.of(System.getProperty("testgate.mavenRepo"),
                System.getProperty("testgate.group").replace('.', '/'), "test-gate-gradle-plugin", TestProject.VERSION);
        try (Stream<Path> files = Files.list(module)) {
            List<Path> metadata = files.filter(file -> file.toString().endsWith(".module")).toList();
            assertEquals(1, metadata.size(), metadata.toString());
            String text = Files.readString(metadata.get(0));
            assertTrue(text.contains("\"org.gradle.jvm.version\": 21"), text);
            assertFalse(text.replace("\"org.gradle.jvm.version\": 21", "").contains("org.gradle.jvm.version"), text);
        }
    }

    TestProject fixture() throws IOException, InterruptedException {
        return fixture("");
    }

    TestProject fixture(String script) throws IOException, InterruptedException {
        Path source = Path.of(System.getProperty("testgate.fixture"));
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = directory.resolve(source.relativize(file).toString());
                if (!target.toString().contains(".gradle" + java.io.File.separator)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target);
                }
            }
        }
        TestProject project = TestProject.published(directory);
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        project.write("settings.gradle", "pluginManagement { repositories { " + repository + " } }\n"
                + project.read("settings.gradle"));
        project.write("build.gradle", project.read("build.gradle").replaceFirst("plugins \\{",
                "plugins {\n    id 'com.triumphinteractive.test-gate' version '" + TestProject.VERSION + "'")
                + "\nrepositories { " + repository + " }\n" + script);
        // The baseline stays untracked here, as in projects that keep it as an artifact of the build server.
        project.write(".gitignore", "build/\n.gradle/\n");
        for (List<String> command : List.of(List.of("init", "-q"), List.of("add", "-A"),
                List.of("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", "Baseline"))) {
            List<String> git = new ArrayList<>(List.of("git", "-c", "core.autocrlf=false"));
            git.addAll(command);
            assertEquals(0, new ProcessBuilder(git).directory(directory.toFile()).inheritIO().start().waitFor());
        }
        return project;
    }
}
