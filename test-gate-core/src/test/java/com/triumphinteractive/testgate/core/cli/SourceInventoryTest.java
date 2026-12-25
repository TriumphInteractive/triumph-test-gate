package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The files of the source and resource directories take part in the build with the bytes that they have on disk,
 * whatever Git says about them. The baseline records them, the plan compares them with it, and the verification
 * compares them with the plan.
 */
class SourceInventoryTest {

    private static final String RESOURCE = "src/test/resources/expected.txt";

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
    }

    /** Records a baseline in which UpperTest passes for real only while the file has exactly this content. */
    private void recordReading(String file, String content) throws Exception {
        project.repo.write(file, content);
        StringBuilder bytes = new StringBuilder();
        for (byte value : content.getBytes(StandardCharsets.UTF_8)) {
            bytes.append(bytes.isEmpty() ? "" : ", ").append(value);
        }
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                try {
                    byte[] bytes = java.nio.file.Files.readAllBytes(java.nio.file.Path.of("FILE"));
                    if (!java.util.Arrays.equals(bytes, new byte[] {BYTES})) {
                        throw new AssertionError("other bytes");
                    }
                } catch (java.io.IOException e) {
                    throw new AssertionError("the file is missing");
                }""".replace("FILE", project.path(file).replace('\\', '/')).replace("BYTES", bytes)));
    }

    /** The graph holds a digest of the sources and resources, so it is built again as a build does it. */
    private Map<String, Object> plan() throws Exception {
        project.graph();
        return project.plan();
    }

    private static List<String> changedFiles(Map<String, Object> selection) {
        return CanonicalJson.strings(selection.get("changedFiles"), "changedFiles");
    }

    /** Without the files of the baseline, which are committed after it was recorded. */
    private static List<String> sources(Map<String, Object> selection) {
        return changedFiles(selection).stream().filter(path -> path.startsWith("src/")).toList();
    }

    private void isFullFor(String failure, String file) throws Exception {
        Map<String, Object> selection = project.planAfterUpperTestBroke(failure);
        assertEquals("FULL", selection.get("decision"), project.output);
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
        assertTrue(changedFiles(selection).contains(file), selection.get("changedFiles").toString());
    }

    @Test
    void fileInAResourceDirectoryThatGitIgnoresAsAWholeIsCompared() throws Exception {
        project.repo.write(".gitignore", "build/\nsrc/test/resources/\n");
        recordReading(RESOURCE, "OK\n");

        project.repo.write(RESOURCE, "BAD\n");
        isFullFor("other bytes", RESOURCE);
        assertTrue(project.output.contains(RESOURCE + ". Git does not track it"), project.output);

        project.repo.delete(RESOURCE);
        isFullFor("the file is missing", RESOURCE);

        project.repo.write(RESOURCE, "OK\n");
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(false, selection.get("dirty"), "Git does not track the file, so the commit is what it was");
    }

    @Test
    void lineEndingsThatGitCallsEqualAreAChange() throws Exception {
        project.repo.write(".gitattributes", "*.txt text\n");
        recordReading(RESOURCE, "OK\n");

        project.repo.write(RESOURCE, "OK\r\n");
        // Fails if Git sees a difference.
        project.repo.git("diff", "--quiet", "--", "src");
        isFullFor("other bytes", RESOURCE);
    }

    @Test
    void renameThatDiffersOnlyInCaseIsAChange() throws Exception {
        project.repo.write(RESOURCE, "OK\n");
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                if (!java.util.Arrays.asList(new java.io.File("DIR").list()).contains("expected.txt")) {
                    throw new AssertionError("no entry with this name");
                }""".replace("DIR", project.path("src/test/resources").replace('\\', '/'))));

        String renamed = "src/test/resources/Expected.txt";
        // In two steps: where names differ only in case, a move to the other spelling does nothing.
        Path moved = Files.move(project.root.resolve(RESOURCE), project.root.resolve(RESOURCE + ".moved"));
        Files.move(moved, project.root.resolve(renamed));
        Map<String, Object> selection = project.planAfterUpperTestBroke("no entry with this name");
        assertEquals("FULL", selection.get("decision"), project.output);
        assertTrue(changedFiles(selection).containsAll(List.of(RESOURCE, renamed)),
                selection.get("changedFiles").toString());
    }

    @Test
    void testSourceThatGitIgnoresCannotBeWeakenedUnseen() throws Exception {
        String strong = EngineProject.test("Upper", "one",
                "if (!new Upper().of(\"x\").equals(\"X\")) throw new AssertionError();");
        project.repo.write(".gitignore", "build/\n" + EngineProject.UPPER_TEST + "\n");
        project.repo.git("rm", "-q", "--cached", EngineProject.UPPER_TEST);
        project.recordUpperTest(strong);

        // The same classes: nothing was weakened, and nothing has to run.
        project.repo.write(EngineProject.UPPER_TEST, "// A comment.\n" + strong);
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of()), selection.get("selectedTests"));

        project.repo.write(EngineProject.UPPER_TEST, EngineProject.test("Upper", "one", "new Upper().of(\"x\");"));
        selection = plan();
        assertEquals("FULL", selection.get("decision"), project.output);
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.contains("Git does not track it, so its earlier text is unknown"), project.output);

        // Git calls the file added once it is committed. It is still the test that the baseline had.
        project.repo.git("add", "-f", EngineProject.UPPER_TEST);
        project.repo.commit();
        selection = plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.contains("its earlier text is unknown"), project.output);

        project.repo.delete(EngineProject.UPPER_TEST);
        selection = plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.contains("it was deleted or renamed"), project.output);
    }

    /** Checks all files out again, with the line endings of Windows or of Linux. */
    private void checkOut(boolean crlf) throws Exception {
        project.repo.git("config", "core.autocrlf", crlf ? "true" : "false");
        project.repo.git("rm", "-r", "-q", "--cached", ".");
        project.repo.git("reset", "-q", "--hard");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void checkoutWithTheLineEndingsOfAnotherPlatformIsNoChange(boolean recordedWithCrlf) throws Exception {
        String notes = "src/main/resources/notes.txt";
        project.repo.write(notes, "one\ntwo\n");
        project.repo.commit();
        checkOut(recordedWithCrlf);
        project.graph();
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());
        // The baseline is committed, as a team shares it, so its files are converted as well.
        project.repo.commit();
        assertEquals("SCOPED", project.plan().get("decision"), project.output);

        checkOut(!recordedWithCrlf);
        String content = Files.readString(project.root.resolve(notes));
        assertEquals(recordedWithCrlf ? "one\ntwo\n" : "one\r\ntwo\r\n", content, "Git converted the file");
        Map<String, Object> selection = plan();
        assertEquals("SCOPED: 0 of 2 test classes (0.0%)", project.output.strip());
        assertEquals(List.of(), sources(selection));

        // Line endings that Git would not write here are not those of a checkout.
        project.repo.write(notes, "one\r\ntwo\n");
        selection = plan();
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
        assertEquals(List.of(notes), sources(selection));
    }

    @Test
    void generatedSourcesInAnIgnoredDirectoryCountByTheirClasses() throws Exception {
        String table = "build/generated/main/p/Table.java";
        String tableTest = "build/generated/test/p/TableTest.java";
        String source = "package p;\npublic class Table { public static int size() { return 1; } }\n";
        String test = EngineProject.test("Table", "one", "if (Table.size() < 1) throw new AssertionError();");
        project.mainSourceDirs.add("build/generated/main");
        project.testSourceDirs.add("build/generated/test");
        project.repo.write(table, "// Generated at 1 o'clock.\n" + source);
        project.repo.write(tableTest, "// Generated at 1 o'clock.\n" + test);
        project.graph();
        project.report("TableTest", "one()");
        project.shard("Adder", "Upper", "Table");
        project.expect(0, "merge", project.mergeRequest());

        project.repo.write(table, "// Generated at 2 o'clock.\n" + source);
        project.repo.write(tableTest, "// Generated at 2 o'clock.\n" + test);
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of()), selection.get("selectedTests"));
        assertTrue(changedFiles(selection).containsAll(List.of(table, tableTest)), "they are named as changed");

        project.repo.write(table, source.replace("return 1", "return 2"));
        selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.TableTest")), selection.get("selectedTests"));

        project.repo.write(tableTest, EngineProject.test("Table", "one", "Table.size();"));
        selection = plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(selection), project.output);
    }

    @Test
    void verificationSeesAnEditOfAnyFileOfTheSourceDirectories() throws Exception {
        String golden = "src/main/resources/golden.txt";
        String settings = "src/test/resources/settings.properties";
        project.repo.write(".gitattributes", "*.txt text\n");
        project.repo.write(".gitignore", "build/\nsrc/test/resources/\n");
        project.repo.write(golden, "OK\n");
        project.repo.write(settings, "env=test\n");
        project.repo.commit();

        for (String file : List.of(golden, settings)) {
            String before = Files.readString(project.root.resolve(file));
            plan();
            project.clearResults();
            project.report("AdderTest", "one()");
            project.report("UpperTest", "one()");
            project.expect(0, "verify", project.verifyRequest());

            project.repo.write(file, before.replace("\n", "\r\n"));
            project.expect(2, "verify", project.verifyRequest());
            assertEquals("WORKING_TREE_CHANGED: " + file + " changed after the tests were selected.",
                    project.errors.strip());
            assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
            project.repo.write(file, before);
        }

        plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.repo.write("src/test/resources/more.properties", "a=b\n");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("src/test/resources/more.properties changed after"), project.errors);
    }

    @Test
    void planAndReceiptSayWhatWasInTheSourceDirectories() throws Exception {
        String local = "src/test/resources/env.local";
        project.repo.write(".gitignore", "build/\n*.local\n");
        project.repo.write(local, "dev");
        project.repo.commit();
        project.graph();
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());

        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        Map<String, Object> files = CanonicalJson.object(selection.get("sourceFiles"), "sourceFiles");
        assertEquals(List.of("src/main/java/p/Adder.java", "src/main/java/p/Upper.java",
                "src/test/java/p/AdderTest.java", EngineProject.UPPER_TEST, local), List.copyOf(files.keySet()));
        assertEquals(Digests.sha256("dev"), files.get(local));
        assertEquals(List.of(local), selection.get("localFiles"));

        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals(false, receipt.get("dirty"));
        assertEquals(Digests.sha256(CanonicalJson.write(files)), receipt.get("sourceFilesSha256"));
        project.expect(0, "check-receipt", project.checkReceiptRequest());
        assertTrue(project.output.lines().toList().contains("Note: The run had 1 file in the source directories that "
                + "the commit does not contain: " + local), project.output);
    }

    @Test
    void baselineWithASealKeyDoesNotSayWhatALocalFileContains() throws Exception {
        String local = "src/test/resources/env.local";
        project.environment.put("TEST_GATE_SEAL_KEY", "synthetic-test-key");
        project.repo.write(".gitignore", "build/\n*.local\n");
        recordReading(local, "dev");

        Map<String, Object> recorded = CanonicalJson.object(
                project.json(".test-gate/baseline/coverage.json").get("sourceFiles"), "sourceFiles");
        String digest = (String) recorded.get(local);
        assertEquals(64, digest.length());
        assertNotEquals(Digests.sha256("dev"), digest, "a guess of the content cannot be confirmed without the key");
        assertFalse(recorded.containsValue(Digests.sha256(Files.readAllBytes(
                project.root.resolve(EngineProject.UPPER_TEST)))));

        project.repo.write(local, "prod");
        isFullFor("other bytes", local);
        project.repo.write(local, "dev");
        assertEquals("SCOPED", plan().get("decision"), project.output);
    }
}
