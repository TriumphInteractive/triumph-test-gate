package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.loader.tools.BuildPropertiesWriter;
import org.springframework.boot.loader.tools.BuildPropertiesWriter.ProjectDetails;

/**
 * Files that a build writes anew each time it runs, into a resource directory that Git ignores. The inventory has
 * them, and what differs in them from one build to the next must not make every run a complete one.
 */
class GeneratedFilesTest {

    /** Where {@code springBoot { buildInfo() }} writes, a directory that it adds to the resources. */
    private static final String BUILD_INFO = "build/bootBuildInfo/META-INF/build-info.properties";
    /** A file of another generator, about which the gate knows nothing. */
    private static final String STAMP = "build/generated/resources/META-INF/stamp.properties";
    private static final String SERVICES = "src/main/resources/META-INF/services/p.Service";

    private static Path template;

    @TempDir
    Path temp;

    private EngineProject project;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        new EngineProject(template).createWithBaseline();
    }

    @BeforeEach
    void copyTemplate() throws Exception {
        project = EngineProject.copyOf(template, temp.toRealPath().resolve("repo"));
        project.mainResourceDirs.add("build/bootBuildInfo");
        project.mainResourceDirs.add("build/generated/resources");
    }

    /** With the writer that the task {@code bootBuildInfo} of Spring Boot uses. */
    private void writeBuildInfo(String version, String time) throws IOException {
        new BuildPropertiesWriter(project.root.resolve(BUILD_INFO).toFile()).writeBuildProperties(
                new ProjectDetails("com.example", "demo", version, "demo", Instant.parse(time), Map.of()));
    }

    /** The writer ends a line as its system does. This gives the file the line ending of the other one. */
    private void writeBuildInfo(String version, String time, String ending) throws IOException {
        writeBuildInfo(version, time);
        Path file = project.root.resolve(BUILD_INFO);
        String written = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(written.endsWith(System.lineSeparator()), "the writer uses the line separator of the system");
        Files.writeString(file, written.replace("\r\n", "\n").replace("\n", ending), StandardCharsets.ISO_8859_1);
    }

    /** Records a baseline in which UpperTest passes for real only while the build info names the version 1.0. */
    private void recordReadingTheVersion() throws Exception {
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                java.util.Properties info = new java.util.Properties();
                try (java.io.InputStream in = java.nio.file.Files.newInputStream(java.nio.file.Path.of("FILE"))) {
                    info.load(in);
                } catch (java.io.IOException e) {
                    throw new AssertionError("the build info is missing");
                }
                if (!"1.0".equals(info.getProperty("build.version"))) {
                    throw new AssertionError("the version is " + info.getProperty("build.version"));
                }""".replace("FILE", project.path(BUILD_INFO).replace('\\', '/'))));
    }

    /** Records a baseline with the files as they are. */
    private void record() throws Exception {
        project.graph();
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());
    }

    /** The graph holds a digest of the sources and resources, so it is built again as a build does it. */
    private Map<String, Object> plan() throws Exception {
        project.graph();
        return project.plan();
    }

    private void isUnchanged() throws Exception {
        Map<String, Object> selection = plan();
        assertEquals("SCOPED: 0 of 2 test classes (0.0%)", project.output.strip());
        assertEquals(Map.of(":test", List.of()), selection.get("selectedTests"));
        assertEquals(List.of(), changed(selection));
    }

    /** Without the files of the baseline, which no test here commits. */
    private static List<String> changed(Map<String, Object> selection) {
        return CanonicalJson.strings(selection.get("changedFiles"), "changedFiles").stream()
                .filter(path -> !path.startsWith(".test-gate/")).toList();
    }

    private void isFull(String file, String rule) throws Exception {
        isFull(plan(), file, rule);
    }

    private void isFull(Map<String, Object> selection, String file, String rule) {
        assertTrue(project.output.startsWith("FULL: POLICY_PATH: " + file + " matches the rule " + rule),
                project.output);
        // One reason for a file that the commit does not have: the rule says what it is, and what to do about it.
        assertEquals(List.of("POLICY_PATH"), EngineProject.codes(selection), project.output);
    }

    @Test
    void continuedTimestampCanSwallowTheVersion() throws Exception {
        String before = "build.time=2026-01-01T10\\:00\\:00Z\nbuild.version=1.0\n";
        project.repo.write(BUILD_INFO, before);
        recordReadingTheVersion();
        project.repo.write(BUILD_INFO, before.replace("Z\n", "Z\\\n"));
        isFull(project.planAfterUpperTestBroke("the version is null"), BUILD_INFO, "core:meta-inf");
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "!one()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");
    }

    @Test
    void deletedLocalOutputCanBeIgnoredButAFileOfHeadCannot() throws Exception {
        project.repo.write(STAMP, "old");
        record();
        project.repo.delete(STAMP);
        project.policy.put("ignored", List.of(STAMP));
        var ignored = plan();
        assertEquals("SCOPED", ignored.get("decision"), project.output);
        assertEquals(List.of(STAMP), ignored.get("ignoredChanges"));
        assertEquals(Map.of(), ignored.get("localFiles"));
        project.repo.write(STAMP, "old");
        project.repo.git("add", "-f", STAMP);
        project.repo.commit();
        project.repo.delete(STAMP);
        isFull(STAMP, "core:meta-inf");
        assertTrue(project.output.contains("checked-out commit"), project.output);
    }

    @Test
    void buildInfoOfSpringBootWithOnlyANewTimeIsNoChange() throws Exception {
        writeBuildInfo("1.0", "2026-01-01T10:00:00Z");
        recordReadingTheVersion();

        writeBuildInfo("1.0", "2026-01-02T11:30:00.123456Z");
        isUnchanged();
        assertNull(project.runTest("UpperTest"), "the test does not depend on the time");

        // The verification can run in a later build than the plan.
        writeBuildInfo("1.0", "2026-01-02T11:45:00Z");
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        assertEquals("PASSED", project.json("build/receipt.json").get("outcome"));
    }

    @Test
    void buildInfoThatAnotherSystemWroteWithItsLineEndingIsNoChange() throws Exception {
        // Recorded on Linux, planned on Windows.
        writeBuildInfo("1.0", "2026-01-01T10:00:00Z", "\n");
        recordReadingTheVersion();
        writeBuildInfo("1.0", "2026-01-02T11:30:00Z", "\r\n");
        isUnchanged();
        assertNull(project.runTest("UpperTest"), "the test does not depend on the line ending");
        writeBuildInfo("1.1", "2026-01-02T11:30:00Z", "\r\n");
        isFull(project.planAfterUpperTestBroke("the version is 1.1"), BUILD_INFO, "core:meta-inf");

        // And the reverse.
        writeBuildInfo("1.0", "2026-01-01T10:00:00Z", "\r\n");
        record();
        writeBuildInfo("1.0", "2026-01-02T11:30:00Z", "\n");
        isUnchanged();

        // A file with both line endings is none that a writer made, so all of its bytes count.
        Path file = project.root.resolve(BUILD_INFO);
        String mixed = Files.readString(file, StandardCharsets.ISO_8859_1).replaceFirst("\n", "\r\n");
        Files.writeString(file, mixed, StandardCharsets.ISO_8859_1);
        isFull(BUILD_INFO, "core:meta-inf");
    }

    @Test
    void anotherEntryOfBuildInfoIsAChange() throws Exception {
        writeBuildInfo("1.0", "2026-01-01T10:00:00Z");
        recordReadingTheVersion();

        writeBuildInfo("1.1", "2026-01-01T10:00:00Z");
        isFull(project.planAfterUpperTestBroke("the version is 1.1"), BUILD_INFO, "core:meta-inf");

        // After the plan as well.
        writeBuildInfo("1.0", "2026-01-03T10:00:00Z");
        isUnchanged();
        writeBuildInfo("1.1", "2026-01-03T10:00:00Z");
        project.clearResults();
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("WORKING_TREE_CHANGED: " + BUILD_INFO + " changed after the tests were selected.",
                project.errors.strip());
    }

    @Test
    void timeInABuildInfoOfTheCommitIsAChange() throws Exception {
        String committed = "src/main/resources/META-INF/build-info.properties";
        project.repo.write(committed, "build.time=1\nbuild.version=1.0\n");
        project.repo.commit();
        record();

        // Git reports the edit, and what Git reports is a change.
        project.repo.write(committed, "build.time=2\nbuild.version=1.0\n");
        Map<String, Object> selection = plan();
        assertTrue(project.output.startsWith("FULL: POLICY_PATH: " + committed + " matches the rule core:meta-inf "
                + "(**/META-INF/**): Services and frameworks are discovered from it."), project.output);
        assertFalse(project.output.contains("The checked-out commit does not contain this path"), project.output);
        // A file of the commit that nothing is known to use says that as well.
        assertEquals(List.of("POLICY_PATH", "UNMAPPED_FILE"), EngineProject.codes(selection));
    }

    @Test
    void dateThatPropertiesWriteIntoACommentOfBuildInfoIsNoChange() throws Exception {
        Properties info = new Properties();
        info.setProperty("build.version", "1.0");
        info.setProperty("build.time", "2026-01-01T10:00:00Z");
        StringWriter stored = new StringWriter();
        info.store(stored, "Properties");
        String[] lines = stored.toString().split(System.lineSeparator());
        assertEquals("#Properties", lines[0]);
        project.repo.write(BUILD_INFO, String.join("\n", lines) + "\n");
        record();

        String written = lines[1];
        lines[1] = "#" + new Date(0);
        assertNotEquals(written, lines[1]);
        project.repo.write(BUILD_INFO, String.join("\n", lines).replace("10:00", "11:00") + "\n");
        isUnchanged();

        lines[0] = "#Settings";
        project.repo.write(BUILD_INFO, String.join("\n", lines) + "\n");
        isFull(BUILD_INFO, "core:meta-inf");
    }

    @Test
    void timeInAnotherFileIsAChangeUntilIgnoredNamesTheFile() throws Exception {
        project.repo.write(STAMP, "build.time=1\n");
        record();

        project.repo.write(STAMP, "build.time=2\n");
        isFull(STAMP, "core:meta-inf (**/META-INF/**): Services and frameworks are discovered from it. The checked-out "
                + "commit does not contain this path. The gate compares it with the baseline inventory. "
                + "If the build generates it, let it write the same content each time. policy.ignored may name it only "
                + "if no production code depends on what changes in it.");

        project.policy.put("ignored", List.of(STAMP));
        Map<String, Object> selection = plan();
        assertEquals(List.of("SCOPED: 0 of 2 test classes (0.0%)", "  policy.ignored leaves out 1 changed file: "
                + STAMP), project.output.lines().toList());
        assertEquals(List.of(STAMP), selection.get("ignoredChanges"));
        assertEquals(List.of(STAMP), changed(selection));

        // The summary names five of them.
        for (int i = 1; i <= 6; i++) {
            project.repo.write("build/generated/resources/META-INF/more" + i + ".properties", "x");
        }
        project.policy.put("ignored", List.of("build/generated/resources/**"));
        plan();
        String more = "build/generated/resources/META-INF/more";
        assertEquals(List.of("SCOPED: 0 of 2 test classes (0.0%)", "  policy.ignored leaves out 7 changed files: "
                + more + "1.properties, " + more + "2.properties, " + more + "3.properties, " + more
                + "4.properties, " + more + "5.properties and 2 more"), project.output.lines().toList());
        project.policy.put("ignored", List.of(STAMP));
        for (int i = 1; i <= 6; i++) {
            project.repo.delete("build/generated/resources/META-INF/more" + i + ".properties");
        }

        // What the build configuration says itself about the file still counts.
        project.policy.put("alwaysFullRun", List.of("build/generated/**"));
        isFull(STAMP, "user:always-full-run");
        assertEquals(List.of("POLICY_PATH"), EngineProject.codes(project.json("build/selection.json")));
    }

    @Test
    void ignoredDoesNotLeaveOutARuleForAFileOfTheCommit() throws Exception {
        project.repo.write(SERVICES, "p.First\n");
        project.repo.commit();
        record();

        project.repo.write(SERVICES, "p.Second\n");
        project.policy.put("ignored", List.of("**/META-INF/**"));
        Map<String, Object> selection = plan();
        assertEquals(List.of("POLICY_PATH"), EngineProject.codes(selection), project.output);
        assertEquals("FULL: POLICY_PATH: " + SERVICES + " matches the rule core:meta-inf (**/META-INF/**): Services "
                + "and frameworks are discovered from it. policy.ignored leaves this rule in place for files in the "
                + "checked-out commit and deletions reported by Git.", project.output.strip());
        assertEquals(List.of(), selection.get("ignoredChanges"));
        project.repo.delete(SERVICES);
        isFull(SERVICES, "core:meta-inf");
        project.repo.commit();
        isFull(SERVICES, "core:meta-inf");
    }
}
