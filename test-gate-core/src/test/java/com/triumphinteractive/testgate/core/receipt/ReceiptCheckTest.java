package com.triumphinteractive.testgate.core.receipt;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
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

    @BeforeEach
    void writePlan() throws IOException {
        receipt = directory.resolve("receipt.json");
        selection = directory.resolve("selection.json");
        Files.writeString(selection, "{\"planId\":\"p\"}\n");
        content.putAll(Map.of("schemaVersion", 1, "type", "RUN", "outcome", "PASSED", "commitSha", "c1", "dirty", false,
                "mode", "authoritative", "decision", "SCOPED", "selectionSha256", Digests.sha256(selection)));
    }

    private void write(Seal seal) throws IOException {
        CanonicalJson.writeFile(receipt, seal.seal(content));
    }

    private ReceiptCheck.Result check(Seal seal) {
        return ReceiptCheck.check(new ReceiptCheck.Expectation(receipt, selection, requireKeyed, head, allowDirty, modes),
                seal);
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

        write(KEYED);
        requireKeyed = true;
        result = check(KEYED);
        assertEquals("PASSED, mode authoritative, commit c1, decision SCOPED, seal hmac-sha256", result.summary());
        assertTrue(result.keyed());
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
        content.put("dirty", "no");
        write(PLAIN);
        refused(PLAIN, "RECEIPT_UNREADABLE", "dirty");
        content.remove("outcome");
        content.put("dirty", false);
        write(PLAIN);
        refused(PLAIN, "RECEIPT_UNREADABLE", "outcome");
    }

    @Test
    void sealMustFitTheContentAndTheKey() throws IOException {
        Map<String, Object> edited = new TreeMap<>(PLAIN.seal(content));
        edited.put("commitSha", "c2");
        CanonicalJson.writeFile(receipt, edited);
        head = "c2";
        refused(PLAIN, "RECEIPT_SEAL", "its content does not match its seal");

        head = "c1";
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
        assertEquals(List.of("RECEIPT_NOT_KEYED", "PLAN_MISMATCH", "RECEIPT_NOT_PASSED", "RECEIPT_COMMIT", "RECEIPT_DIRTY",
                "RECEIPT_MODE"), check(KEYED).problems().stream().map(Reason::code).toList());
    }
}
