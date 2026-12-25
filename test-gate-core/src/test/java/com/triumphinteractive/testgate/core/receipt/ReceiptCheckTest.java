package com.triumphinteractive.testgate.core.receipt;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptCheckTest {

    private static final Seal PLAIN = Seal.fromEnvironment(Map.of());
    private static final Seal KEYED = Seal.fromEnvironment(Map.of(Seal.KEY_VARIABLE, "secret"));

    @TempDir
    private Path directory;
    private Path receipt;
    private Path selection;
    private final Map<String, Object> content = new TreeMap<>();
    private boolean requireKeyed;
    private boolean allowDirty;
    private String head = "c1";
    private SortedSet<String> modes = set("authoritative");
    private String project = "app";
    private final SortedMap<String, String> sourceFiles = new TreeMap<>();
    private final SortedSet<String> localFiles = new TreeSet<>();

    @BeforeEach
    void locateFiles() {
        receipt = directory.resolve("receipt.json");
        selection = directory.resolve("selection.json");
        content.putAll(Map.of("schemaVersion", 1, "type", "RUN", "outcome", "PASSED", "commitSha", "c1", "dirty", false,
                "mode", "authoritative", "decision", "SCOPED", "planId", "p", "project", "app"));
    }

    /** Writes the plan that the receipt describes, and the receipt. */
    private void write(Seal seal) throws IOException {
        Decision decision = Decision.valueOf((String) content.get("decision"));
        Selection planned = new Selection(decision, decision, "c0", (String) content.get("commitSha"),
                (boolean) content.get("dirty"), List.of(), List.of(), new TreeMap<>(), new TreeMap<>(),
                new TreeMap<>(), new TreeMap<>());
        new SelectionDocument(planned, (String) content.get("planId"), (String) content.get("mode"), null, "g", "c",
                "bg", true, new TreeMap<>(), new TreeMap<>(), (String) content.get("project"), sourceFiles,
                localFiles).write(selection);
        content.put("selectionSha256", Digests.sha256(selection));
        content.put("sourceFilesSha256", WorkingTree.sourceFilesDigest(sourceFiles));
        seal(seal);
    }

    /** Writes the receipt only. */
    private void seal(Seal seal) throws IOException {
        CanonicalJson.writeFile(receipt, seal.seal(content));
    }

    private ReceiptCheck.Result check(Seal seal) {
        return ReceiptCheck.check(new ReceiptCheck.Expectation(receipt, selection, requireKeyed, head, allowDirty, modes,
                project), seal);
    }

    /** One problem with this code and a message that contains the text. */
    private void refused(Seal seal, String code, String text) {
        ReceiptCheck.Result result = check(seal);
        assertEquals(List.of(code), result.problems().stream().map(Reason::code).toList(), result.problems()::toString);
        assertTrue(result.problems().getFirst().message().contains(text), result.problems().getFirst().message());
        assertFalse(result.accepted());
        assertNull(result.summary());
        assertFalse(result.keyed());
    }

    @Test
    void passedReceiptOfTheCommitIsAccepted() throws IOException {
        write(PLAIN);
        ReceiptCheck.Result result = check(PLAIN);
        assertEquals(List.of(), result.problems());
        assertEquals("PASSED, mode authoritative, commit c1, decision SCOPED, seal sha256", result.summary());
        assertFalse(result.keyed());
        assertEquals(List.of("The seal is a plain digest. It shows that the file is intact, not who wrote it."),
                result.notes());

        write(KEYED);
        requireKeyed = true;
        result = check(KEYED);
        assertEquals("PASSED, mode authoritative, commit c1, decision SCOPED, seal hmac-sha256", result.summary());
        assertTrue(result.keyed());
        assertEquals(List.of(), result.notes());
    }

    @Test
    void acceptedReceiptNamesTheFilesThatNoCommitContains() throws IOException {
        sourceFiles.put("src/main/resources/a.local", "1");
        sourceFiles.put("src/main/resources/a.txt", "1");
        localFiles.add("src/main/resources/a.local");
        write(KEYED);
        assertEquals(List.of("The run had 1 file in the source directories that the commit does not contain: "
                + "src/main/resources/a.local"), check(KEYED).notes());
        for (int i = 0; i < 11; i++) {
            sourceFiles.put("src/main/resources/b" + i + ".local", "1");
            localFiles.add("src/main/resources/b" + i + ".local");
        }
        write(KEYED);
        List<String> notes = check(KEYED).notes();
        assertEquals(1, notes.size());
        assertTrue(notes.getFirst().startsWith("The run had 12 files in the source directories that the commit does "
                + "not contain: src/main/resources/a.local, "), notes.getFirst());
        assertTrue(notes.getFirst().endsWith("src/main/resources/b7.local, and 2 more"), notes.getFirst());
    }

    @Test
    void receiptMustSayWhatItsPlanSays() throws IOException {
        for (Map.Entry<String, Object> other : Map.<String, Object>of("planId", "q", "decision", "FULL", "mode",
                "shadow", "commitSha", "c2", "dirty", true, "project", "lib", "sourceFilesSha256", "x").entrySet()) {
            write(PLAIN);
            Object planned = content.put(other.getKey(), other.getValue());
            seal(PLAIN);
            head = (String) content.get("commitSha");
            allowDirty = true;
            modes = set("authoritative", "shadow");
            project = (String) content.get("project");
            refused(PLAIN, "PLAN_MISMATCH", "contradicts it: '" + other.getKey() + "' is " + other.getValue()
                    + " in the receipt and " + planned + " in the plan.");
            content.put(other.getKey(), planned);
        }
    }

    @Test
    void receiptOfAnotherProjectIsRefused() throws IOException {
        write(PLAIN);
        project = "";
        refused(PLAIN, "RECEIPT_PROJECT", "The receipt is for the project in app, and this check is for the project in "
                + "the root directory of the repository.");
        content.remove("project");
        seal(PLAIN);
        refused(PLAIN, "RECEIPT_UNREADABLE", "project");
    }

    @Test
    void missingUnreadableAndOtherDocumentsAreRefused() throws IOException {
        refused(PLAIN, "RECEIPT_MISSING", "There is no receipt at " + receipt);
        Files.writeString(receipt, "{\"type\": \"RUN\"");
        refused(PLAIN, "RECEIPT_UNREADABLE", "cannot be read as a receipt");
        Files.writeString(receipt, "[]");
        refused(PLAIN, "RECEIPT_UNREADABLE", "cannot be read as a receipt");
        content.put("type", "BASELINE");
        write(PLAIN);
        refused(PLAIN, "RECEIPT_TYPE", "has the type BASELINE");
        content.put("type", "RUN");
        write(PLAIN);
        content.put("dirty", "no");
        seal(PLAIN);
        refused(PLAIN, "RECEIPT_UNREADABLE", "dirty");
        content.remove("outcome");
        content.put("dirty", false);
        seal(PLAIN);
        refused(PLAIN, "RECEIPT_UNREADABLE", "outcome");
    }

    @Test
    void sealMustFitTheContentAndTheKey() throws IOException {
        write(PLAIN);
        Map<String, Object> edited = new TreeMap<>(PLAIN.seal(content));
        edited.put("outcome", "FAILED");
        CanonicalJson.writeFile(receipt, edited);
        assertEquals(List.of("RECEIPT_SEAL", "RECEIPT_NOT_PASSED"),
                check(PLAIN).problems().stream().map(Reason::code).toList());
        edited.put("outcome", "PASSED");
        edited.put("notices", List.of("x"));
        CanonicalJson.writeFile(receipt, edited);
        refused(PLAIN, "RECEIPT_SEAL", "its content does not match its seal");

        CanonicalJson.writeFile(receipt, content);
        refused(PLAIN, "RECEIPT_SEAL", "it has no seal");
        write(KEYED);
        refused(PLAIN, "RECEIPT_SEAL", "TEST_GATE_SEAL_KEY is not set");
        refused(Seal.fromEnvironment(Map.of(Seal.KEY_VARIABLE, "other")), "RECEIPT_SEAL", "does not match its seal");
        write(PLAIN);
        refused(KEYED, "RECEIPT_SEAL", "it is not sealed with a key");
    }

    @Test
    void keyedSealCanBeRequired() throws IOException {
        requireKeyed = true;
        write(PLAIN);
        refused(PLAIN, "RECEIPT_NOT_KEYED", "the receipt has the seal sha256");
        refused(KEYED, "RECEIPT_NOT_KEYED", "A plain digest shows that the file is intact, not who wrote it.");
        CanonicalJson.writeFile(receipt, content);
        refused(KEYED, "RECEIPT_NOT_KEYED", "the receipt has no seal");
        write(KEYED);
        refused(PLAIN, "RECEIPT_SEAL", "TEST_GATE_SEAL_KEY is not set");
        Map<String, Object> forged = new TreeMap<>(PLAIN.seal(content));
        forged.put("sealAlgorithm", "hmac-sha256");
        CanonicalJson.writeFile(receipt, forged);
        refused(KEYED, "RECEIPT_SEAL", "does not match its seal");
    }

    @Test
    void planMustBeTheOneOfTheReceipt() throws IOException {
        write(PLAIN);
        Files.writeString(selection, "{\"planId\":\"q\"}\n");
        refused(PLAIN, "PLAN_MISMATCH", "is not the plan of the receipt");
        content.put("selectionSha256", Digests.sha256(selection));
        seal(PLAIN);
        refused(PLAIN, "PLAN_MISMATCH", "cannot be read as a plan");
        Files.delete(selection);
        refused(PLAIN, "PLAN_MISMATCH", "There is no plan at " + selection);
    }

    @Test
    void outcomeCommitDirtyAndModeAreChecked() throws IOException {
        content.put("outcome", "FAILED");
        write(PLAIN);
        refused(PLAIN, "RECEIPT_NOT_PASSED", "its outcome is FAILED");
        content.put("outcome", "PASSED");
        write(PLAIN);
        head = "c2";
        refused(PLAIN, "RECEIPT_COMMIT", "The receipt is for the commit c1, and the expected commit is c2.");
        head = "c1";
        content.put("dirty", true);
        write(PLAIN);
        refused(PLAIN, "RECEIPT_DIRTY", "changes that were not committed");
        allowDirty = true;
        assertEquals("PASSED, mode authoritative, commit c1 with uncommitted changes, decision SCOPED, seal sha256",
                check(PLAIN).summary());
        content.put("mode", "preflight");
        write(PLAIN);
        refused(PLAIN, "RECEIPT_MODE", "The run had the mode preflight. Accepted: authoritative.");
        modes = set("authoritative", "preflight");
        assertTrue(check(PLAIN).accepted());
    }

    @Test
    void everyProblemHasItsOwnMessage() throws IOException {
        content.putAll(Map.of("outcome", "FAILED", "dirty", true, "mode", "shadow", "commitSha", "c0"));
        write(PLAIN);
        Files.writeString(selection, "other");
        requireKeyed = true;
        project = "lib";
        assertEquals(List.of("RECEIPT_NOT_KEYED", "PLAN_MISMATCH", "RECEIPT_NOT_PASSED", "RECEIPT_PROJECT",
                "RECEIPT_COMMIT", "RECEIPT_DIRTY", "RECEIPT_MODE"),
                check(KEYED).problems().stream().map(Reason::code).toList());
    }
}
