package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Files that Git ignores but that lie in a source or resource directory take part in the build. They are in the
 * inventory of these directories as every other file: the baseline records them, and the plan compares them with it.
 */
class IgnoredFilesTest {

    private static final String LOCAL = "src/test/resources/env.local";

    private static Path template;

    @TempDir
    Path temp;

    private EngineProject project;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        new EngineProject(template).createWithBaseline();
    }

    /** UpperTest passes for real only while the ignored file is there with the content {@code dev}. */
    @BeforeEach
    void recordWithAnIgnoredFile() throws Exception {
        project = EngineProject.copyOf(template, temp.toRealPath().resolve("repo"));
        project.repo.write(".gitignore", "build/\n*.local\n");
        project.repo.write(LOCAL, "dev");
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                try {
                    String setting = java.nio.file.Files.readString(java.nio.file.Path.of("FILE"));
                    if (!setting.equals("dev")) {
                        throw new AssertionError("the setting is " + setting);
                    }
                } catch (java.io.IOException e) {
                    throw new AssertionError("the setting is missing");
                }""".replace("FILE", project.path(LOCAL).replace('\\', '/'))));
    }

    /** The graph holds a digest of the sources and resources, so it is built again as a build does it. */
    private Map<String, Object> plan() throws Exception {
        project.graph();
        return project.plan();
    }

    private void isFull(String failure, String message) throws Exception {
        Map<String, Object> selection = project.planAfterUpperTestBroke(failure);
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
        assertEquals("FULL: UNMAPPED_FILE: " + message, project.output.strip());
        assertEquals(false, selection.get("dirty"), "Git does not track the file, so the commit is still what it was");
    }

    @Test
    void ignoredFileAsInTheBaselineIsNoChange() throws Exception {
        Map<String, Object> selection = plan();
        assertEquals("SCOPED: 0 of 2 test classes (0.0%)", project.output.strip());
        assertEquals(false, selection.get("dirty"));
        assertFalse(CanonicalJson.strings(selection.get("changedFiles"), "changedFiles").contains(LOCAL));
        Map<String, Object> coverage = project.json(".test-gate/baseline/coverage.json");
        Map<String, Object> recorded = CanonicalJson.object(coverage.get("sourceFiles"), "sourceFiles");
        assertEquals(Digests.sha256("dev"), recorded.get(LOCAL), "no checkout writes it, so only its bytes count");
        assertEquals(Digests.sha256(project.root.resolve("src/main/java/p/Adder.java")) + " lf",
                recorded.get("src/main/java/p/Adder.java"), "a file as a checkout writes it here");
    }

    @Test
    void deletedChangedAndAddedIgnoredFilesAreChanges() throws Exception {
        project.repo.delete(LOCAL);
        isFull("the setting is missing", "Nothing is known about what depends on " + LOCAL + ".");

        project.repo.write(LOCAL, "prod");
        isFull("the setting is prod", "Nothing is known about what depends on " + LOCAL + ". Git does not track the "
                + "file, so it is compared with what the baseline recorded. If each build writes it with other "
                + "bytes, policy.ignored can name it.");

        project.repo.write(LOCAL, "dev");
        assertEquals(null, project.runTest("UpperTest"));
        assertEquals("SCOPED", plan().get("decision"), project.output);

        project.repo.write("src/main/resources/more.local", "x");
        Map<String, Object> selection = plan();
        assertEquals("FULL: UNMAPPED_FILE: Nothing is known about what depends on src/main/resources/more.local. Git "
                + "does not track the file, so it is compared with what the baseline recorded. If each build writes "
                + "it with other bytes, policy.ignored can name it.", project.output.strip());
        assertTrue(CanonicalJson.strings(selection.get("changedFiles"), "changedFiles")
                .contains("src/main/resources/more.local"));

        // Outside of the source directories an ignored file takes no part in the build.
        project.repo.delete("src/main/resources/more.local");
        project.repo.write("notes/more.local", "x");
        assertEquals("SCOPED", plan().get("decision"), project.output);
    }

    @Test
    void policyDecidesAboutAChangedIgnoredFileAsAboutAnyOtherFile() throws Exception {
        project.repo.write(LOCAL, "prod");
        project.policy.put("ignored", List.of("**/*.local"));
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of()), selection.get("selectedTests"));
        assertEquals(List.of(LOCAL), selection.get("ignoredChanges"), "the plan says what was left out");

        project.policy.put("ignored", List.of());
        project.policy.put("sourceReadingTests", Map.of("p.UpperTest", List.of("src/test/resources/*.local")));
        selection = plan();
        assertEquals("FULL", selection.get("decision"), "the test is selected, and the file is still unknown");
        project.policy.put("ignored", List.of("**/*.local"));
        selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.UpperTest")), selection.get("selectedTests"));
    }

    @Test
    void planAndReceiptNameTheIgnoredFilesAndVerifySeesALaterEdit() throws Exception {
        Map<String, Object> selection = plan();
        assertEquals(Map.of(LOCAL, Digests.sha256("dev")), selection.get("localFiles"));
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals(false, receipt.get("dirty"));
        assertEquals(selection.get("sourceFilesSha256"), receipt.get("sourceFilesSha256"));
        project.expect(0, "check-receipt", project.checkReceiptRequest());
        assertTrue(project.output.lines().toList().contains("Note: The run had 1 file in the source directories that "
                + "the commit does not contain: " + LOCAL), project.output);

        for (Runnable edit : List.<Runnable>of(() -> write(LOCAL, "prod"), () -> delete(LOCAL),
                () -> write("src/main/resources/more.local", "x"))) {
            write(LOCAL, "dev");
            plan();
            project.clearResults();
            edit.run();
            project.expect(2, "verify", project.verifyRequest());
            assertTrue(project.errors.startsWith("WORKING_TREE_CHANGED: "), project.errors);
            assertTrue(project.errors.contains(".local changed after the tests were selected."), project.errors);
            assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
            if (project.root.resolve("src/main/resources/more.local").toFile().exists()) {
                delete("src/main/resources/more.local");
            }
        }
    }

    private void write(String path, String content) {
        try {
            project.repo.write(path, content);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void delete(String path) {
        try {
            project.repo.delete(path);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
