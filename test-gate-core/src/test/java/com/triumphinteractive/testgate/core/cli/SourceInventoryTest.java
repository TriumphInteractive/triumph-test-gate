package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.graph.Links;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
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
    private static final String HIDDEN = " Git reports " + RESOURCE + " as unchanged, but its bytes, usually its line "
            + "endings, differ from the recording. Delete the file and restore it with git checkout. If it still "
            + "differs, record a new baseline from a fresh checkout.";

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
    void externalDocumentationResourceCountsInEitherInventory() throws Exception {
        String file = "../shared/message.md";
        project.mainResourceDirs.add("../shared");
        recordReading(file, "OK");
        project.repo.write(file, "BAD");
        isFullFor("other bytes", file);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "!one()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");
        project.repo.delete(file);
        project.mainResourceDirs.remove("../shared");
        isFullFor("the file is missing", file);
        project.mainResourceDirs.add("../extra");
        project.repo.write("../extra/added.adoc", "new");
        assertEquals(List.of("UNMAPPED_FILE", "UNMAPPED_FILE"), EngineProject.codes(plan()));
    }

    @Test
    void fileInAResourceDirectoryThatGitIgnoresAsAWholeIsCompared() throws Exception {
        project.repo.write(".gitignore", "build/\nsrc/test/resources/\n");
        recordReading(RESOURCE, "OK\n");

        project.repo.write(RESOURCE, "BAD\n");
        isFullFor("other bytes", RESOURCE);
        assertTrue(project.output.contains(RESOURCE + ". The checked-out commit does not contain"), project.output);

        project.repo.delete(RESOURCE);
        isFullFor("the file is missing", RESOURCE);

        project.repo.write(RESOURCE, "OK\n");
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(false, selection.get("dirty"), "Git does not track the file, so the commit is what it was");
    }

    /** The directory behind the link is one that Git ignores, as that of a generator is. */
    @Test
    void fileBehindALinkToADirectoryIsCompared() throws Exception {
        Path target = Files.createDirectories(project.root.resolve("build/generated"));
        String file = "src/test/resources/data/expected.txt";
        Files.createDirectories(project.root.resolve("src/test/resources"));
        assumeTrue(Links.createAny(project.root.resolve("src/test/resources/data"), target),
                "This user cannot create a link to a directory");
        project.repo.write(".gitignore", "build/\nsrc/test/resources/data\n");
        recordReading(file, "OK\n");

        Files.writeString(target.resolve("expected.txt"), "BAD\n");
        isFullFor("other bytes", file);

        Files.writeString(target.resolve("expected.txt"), "OK\n");
        assertEquals("SCOPED", plan().get("decision"), project.output);
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        Files.writeString(target.resolve("expected.txt"), "BAD\n");
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("WORKING_TREE_CHANGED: " + file + " changed after the tests were selected.",
                project.errors.strip());
    }

    @Test
    void lineEndingsThatGitCallsEqualAreAChange() throws Exception {
        project.repo.write(".gitattributes", "*.txt text\n");
        recordReading(RESOURCE, "OK\n");

        project.repo.write(RESOURCE, "OK\r\n");
        // Fails if Git sees a difference.
        project.repo.git("diff", "--quiet", "--", "src");
        isFullFor("other bytes", RESOURCE);
        assertEquals("FULL: UNMAPPED_FILE: Nothing is known about what depends on " + RESOURCE + "." + HIDDEN,
                project.output.strip());

        project.repo.write(RESOURCE, "BAD\n");
        isFullFor("other bytes", RESOURCE);
        assertFalse(project.output.contains("Git reports"), "Git sees this change: " + project.output);
    }

    /** Checks a file out again, as Git writes it with the attributes and settings of now. */
    private void checkOutAgain(String file) throws Exception {
        project.repo.delete(file);
        project.repo.git("checkout", "--", file);
    }

    /**
     * Git calls a file the same after a change of the attributes, whatever bytes a checkout writes for it then. The
     * comparison of the sources takes the same text with the line ending of a checkout for the same file, so the
     * change of the attributes itself has to run everything, in whatever directory they are.
     */
    @ParameterizedTest
    @ValueSource(strings = {".gitattributes", "src/test/resources/.gitattributes"})
    void changeOfGitAttributesRunsEverything(String attributes) throws Exception {
        project.repo.write(".gitattributes", "*.txt text eol=lf\n");
        recordReading(RESOURCE, "one\ntwo\n");

        project.repo.write(attributes, "*.txt text eol=crlf\n");
        checkOutAgain(RESOURCE);
        project.repo.commit();
        assertEquals("one\r\ntwo\r\n", Files.readString(project.root.resolve(RESOURCE)), "Git converted the file");
        for (List<String> ignored : List.of(List.<String>of(), List.of("**/.gitattributes", ".gitattributes"))) {
            project.policy.put("ignored", ignored);
            Map<String, Object> selection = project.planAfterUpperTestBroke("other bytes");
            assertEquals("FULL", selection.get("decision"), project.output);
            assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
            assertTrue(project.output.contains("UNMAPPED_FILE: " + attributes + " changed. It decides which bytes a "
                    + "checkout writes for other files, and Git calls a file the same after such a change."),
                    project.output);
        }
    }

    /**
     * Git can do more to a file on its way to the working tree than convert its line endings, and calls the file
     * unchanged afterwards. Here the attributes are those of the clone, so no file of the commit changes.
     */
    @ParameterizedTest
    @ValueSource(strings = {"ident", "working-tree-encoding=ISO-8859-1", "filter=second"})
    void conversionOtherThanOfLineEndingsIsAChange(String attribute) throws Exception {
        project.repo.write(".gitattributes", "*.txt text eol=lf\n");
        recordReading(RESOURCE, "$Id$ caf\u00e9\nline\n");

        project.repo.git("config", "filter.second.smudge", "sed s/line/second/");
        project.repo.git("config", "filter.second.clean", "sed s/second/line/");
        Path ofClone = project.root.resolve(".git/info/attributes");
        Files.createDirectories(ofClone.getParent());
        Files.writeString(ofClone, "*.txt " + attribute + "\n");
        checkOutAgain(RESOURCE);
        assertEquals("", project.repo.git("status", "--porcelain", "--", "src"), "Git calls the file unchanged");
        isFullFor("other bytes", RESOURCE);
    }

    /** Only a file of a checkout can be the same file with the other line ending. */
    @Test
    void fileThatWasNotWhatACheckoutWritesIsTheSameOnlyWithTheSameBytes() throws Exception {
        project.repo.write(".gitattributes", "*.txt text eol=lf\n");
        project.repo.write(RESOURCE, "one\ntwo\n");
        project.repo.commit();
        // Git calls it clean: with these line endings the content is that of the commit.
        recordReading(RESOURCE, "one\r\ntwo\r\n");
        Map<String, Object> recorded = CanonicalJson.object(
                project.json(".test-gate/baseline/coverage.json").get("sourceFiles"), "sourceFiles");
        assertEquals(Digests.sha256("one\r\ntwo\r\n"), recorded.get(RESOURCE), "the bytes, and no line ending");
        assertEquals(Digests.sha256(project.root.resolve(EngineProject.UPPER_TEST)) + " lf",
                recorded.get(EngineProject.UPPER_TEST));

        checkOutAgain(RESOURCE);
        assertEquals("one\ntwo\n", Files.readString(project.root.resolve(RESOURCE)));
        isFullFor("other bytes", RESOURCE);
        assertTrue(project.output.contains(HIDDEN), project.output);
    }

    /** Git calls the working tree clean, so the recording succeeds, and only this line says what comes of it. */
    @Test
    void recordingWarnsAboutTrackedFilesWithOtherLineEndingsThanACheckout() throws Exception {
        String mixed = "src/test/resources/mixed.txt";
        String ignored = "src/test/resources/ignored.txt";
        String binary = "src/test/resources/data.bin";
        project.repo.write(".gitattributes", "*.txt text eol=lf\n*.bin -text\n");
        project.repo.write(".gitignore", "build/\n" + ignored + "\n");
        project.repo.write(RESOURCE, "one\ntwo\n");
        project.repo.write(mixed, "one\ntwo\n");
        project.repo.write(binary, "one\r\ntwo\n");
        project.repo.write(ignored, "one\r\ntwo\r\n");
        project.repo.commit();
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        assertFalse(project.output.contains("Warning"), project.output);

        project.repo.write(RESOURCE, "one\r\ntwo\r\n");
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        String after = ". Git reports no change, but a plan in another checkout can see a changed file. Delete such a "
                + "file, restore it with git checkout, and record again.";
        assertTrue(project.output.lines().toList().contains("Warning: 1 tracked file of the source directories does "
                + "not have the line endings that a checkout writes here: " + RESOURCE + after), project.output);

        project.repo.write(mixed, "one\r\ntwo\n");
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        assertTrue(project.output.lines().toList().contains("Warning: 2 tracked files of the source directories do not "
                + "have the line endings that a checkout writes here: " + RESOURCE + ", " + mixed + after),
                project.output);

        checkOutAgain(RESOURCE);
        checkOutAgain(mixed);
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        assertFalse(project.output.contains("Warning"), project.output);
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
        // The date of such an annotation is not in the class.
        String source = "package p;\n@javax.annotation.processing.Generated(value = \"g\", date = \"1 o'clock\")\n"
                + "public class Table { public static int size() { return 1; } }\n";
        String test = EngineProject.test("Table", "one", "if (Table.size() < 1) throw new AssertionError();");
        project.mainSourceDirs.add("build/generated/main");
        project.testSourceDirs.add("build/generated/test");
        project.repo.write(table, "// Generated at 1 o'clock.\n" + source);
        project.repo.write(tableTest, "// Generated at 1 o'clock.\n" + test);
        project.graph();
        project.report("TableTest", "one()");
        project.shard("Adder", "Upper", "Table");
        project.expect(0, "merge", project.mergeRequest());

        project.repo.write(table, "// Generated at 2 o'clock.\n" + source.replace("1 o'clock", "2 o'clock"));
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
        // A baseline of this commit: Git has nothing to report about a file that is the same as there.
        project.graph();
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());

        for (String file : List.of(golden, settings)) {
            String before = Files.readString(project.root.resolve(file));
            plan();
            project.clearResults();
            project.expect(0, "verify", project.verifyRequest());

            project.repo.write(file, before.replace("\n", "\r\n"));
            project.expect(2, "verify", project.verifyRequest());
            // The plan has one digest for all files, and Git reports nothing about a file that it calls equal.
            assertEquals(file.equals(settings)
                    ? "WORKING_TREE_CHANGED: " + file + " changed after the tests were selected."
                    : "WORKING_TREE_CHANGED: The files of the source directories are not the ones that the tests "
                            + "were selected with. Git reports no difference, and the commit contains them, so a "
                            + "file changed in a way that Git calls equal, such as its line endings, or the source "
                            + "directories are other ones.", project.errors.strip());
            assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
            project.repo.write(file, before);
        }

        plan();
        project.clearResults();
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
        SortedMap<String, String> files = new TreeMap<>();
        for (String file : List.of("src/main/java/p/Adder.java", "src/main/java/p/Upper.java",
                "src/test/java/p/AdderTest.java", EngineProject.UPPER_TEST, local)) {
            files.put(file, Digests.sha256(project.root.resolve(file)));
        }
        assertEquals(Digests.sha256(CanonicalJson.write(files)), selection.get("sourceFilesSha256"),
                "one digest of the paths and the bytes of all files");
        assertFalse(selection.containsKey("sourceFiles"), "the plan does not list the files");
        assertEquals(Map.of(local, Digests.sha256("dev")), selection.get("localFiles"));
        assertEquals("sha256", selection.get("seal"));

        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals(false, receipt.get("dirty"));
        assertEquals(selection.get("sourceFilesSha256"), receipt.get("sourceFilesSha256"));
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
        Map<String, Object> selection = plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        Object ofPlan = CanonicalJson.object(selection.get("localFiles"), "localFiles").get(local);
        assertNotEquals(Digests.sha256("dev"), ofPlan, "the plan keeps the digest in the same form");
        assertEquals(digest, ofPlan);
    }

    /**
     * The graph of a build names its sources by a digest of their bytes. With all other files known, that confirms
     * a guess of a file that Git ignores, so the graph that is committed names what the coverage has.
     */
    @Test
    void committedGraphDoesNotSayWhatALocalFileContains() throws Exception {
        String local = "src/test/resources/env.local";
        String graph = ".test-gate/baseline/graph.json";
        project.repo.write(".gitignore", "build/\n*.local\n");
        project.repo.write(local, "dev");
        project.repo.commit();
        project.graph();
        Object ofBuild = project.json("build/graph.json").get("sourcesDigest");

        project.environment.put("TEST_GATE_SEAL_KEY", "synthetic-test-key");
        project.expect(0, "merge", project.mergeRequest());
        Object first = project.json(graph).get("sourcesDigest");
        assertNotEquals(ofBuild, first, "not the digest of the bytes");
        assertEquals(Digests.sha256(CanonicalJson.write(CanonicalJson.object(
                project.json(".test-gate/baseline/coverage.json").get("sourceFiles"), "sourceFiles"))), first);

        project.environment.put("TEST_GATE_SEAL_KEY", "another-synthetic-test-key");
        project.expect(0, "merge", project.mergeRequest());
        assertNotEquals(first, project.json(graph).get("sourcesDigest"), "another key gives another digest");
        assertEquals("SCOPED", plan().get("decision"), project.output);
    }
}
