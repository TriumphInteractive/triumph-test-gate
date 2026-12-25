package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;

/**
 * Decides whether the receipt of a run is acceptable as evidence for a commit, for example before a release. It reads the
 * receipt and the plan and nothing else: it does not look at the working tree.
 */
public final class ReceiptCheck {

    /**
     * @param selection        the plan that the receipt must describe
     * @param requireKeyedSeal demand a seal that was made with the key of {@link Seal#KEY_VARIABLE}
     * @param head             the commit that the receipt must be for
     * @param modes            accepted modes of the run
     */
    public record Expectation(Path receipt, Path selection, boolean requireKeyedSeal, String head, boolean allowDirty,
            SortedSet<String> modes) {
    }

    /**
     * @param problems why the receipt is not accepted; empty if it is
     * @param summary  what was accepted, for humans; {@code null} if there are problems
     * @param keyed    whether the accepted seal was made with a key. A plain digest is no signature.
     */
    public record Result(List<Reason> problems, String summary, boolean keyed) {

        public boolean accepted() {
            return problems.isEmpty();
        }
    }

    private final Expectation expected;
    private final Seal seal;
    private final List<Reason> problems = new ArrayList<>();

    private ReceiptCheck(Expectation expected, Seal seal) {
        this.expected = expected;
        this.seal = seal;
    }

    public static Result check(Expectation expected, Seal seal) {
        ReceiptCheck check = new ReceiptCheck(expected, seal);
        String summary = check.run();
        return new Result(List.copyOf(check.problems), check.problems.isEmpty() ? summary : null,
                check.problems.isEmpty() && seal.hasKey());
    }

    /** @return a description of the receipt, which is only meaningful without problems */
    private String run() {
        Path file = expected.receipt();
        if (!Files.exists(file)) {
            problem("RECEIPT_MISSING", "There is no receipt at " + file + ". The run that writes it did not get that far.");
            return null;
        }
        Map<String, Object> json;
        try {
            json = CanonicalJson.readFile(file);
        } catch (IOException | RuntimeException e) {
            problem("RECEIPT_UNREADABLE", file + " cannot be read as a receipt: " + e.getMessage());
            return null;
        }
        if (!RunReceipt.TYPE.equals(json.get("type"))) {
            problem("RECEIPT_TYPE", file + " has the type " + json.get("type") + ". Only the receipt of a run ("
                    + RunReceipt.TYPE + ") says that tests passed.");
            return null;
        }
        checkSeal(json);
        String outcome;
        String commit;
        String mode;
        String selectionSha256;
        boolean dirty;
        try {
            outcome = CanonicalJson.string(json.get("outcome"), "outcome");
            commit = CanonicalJson.string(json.get("commitSha"), "commitSha");
            mode = CanonicalJson.string(json.get("mode"), "mode");
            selectionSha256 = CanonicalJson.string(json.get("selectionSha256"), "selectionSha256");
            dirty = CanonicalJson.bool(json.get("dirty"), "dirty");
        } catch (RuntimeException e) {
            problem("RECEIPT_UNREADABLE", file + " cannot be read as a receipt: " + e.getMessage());
            return null;
        }
        checkPlan(selectionSha256);
        if (!outcome.equals("PASSED")) {
            problem("RECEIPT_NOT_PASSED", "The run did not pass: its outcome is " + outcome + ".");
        }
        if (!commit.equals(expected.head())) {
            problem("RECEIPT_COMMIT", "The receipt is for the commit " + commit + ", and the expected commit is "
                    + expected.head() + ".");
        }
        if (dirty && !expected.allowDirty()) {
            problem("RECEIPT_DIRTY", "The run had changes that were not committed, so the commit alone does not say "
                    + "what was tested.");
        }
        if (!expected.modes().contains(mode)) {
            problem("RECEIPT_MODE", "The run had the mode " + mode + ". Accepted: " + String.join(", ", expected.modes())
                    + ".");
        }
        return outcome + ", mode " + mode + ", commit " + commit + (dirty ? " with uncommitted changes" : "")
                + ", decision " + json.get("decision") + ", seal " + Seal.algorithm(json).orElse("none");
    }

    private void checkSeal(Map<String, Object> json) {
        if (expected.requireKeyedSeal() && !Seal.isKeyed(json)) {
            problem("RECEIPT_NOT_KEYED", "A seal with a key is required, and the receipt has "
                    + Seal.algorithm(json).map(algorithm -> "the seal " + algorithm).orElse("no seal")
                    + ". A plain digest shows that the file is intact, not who wrote it.");
            return;
        }
        Optional<Seal.Problem> problem = seal.check(json);
        problem.ifPresent(found -> problem("RECEIPT_SEAL", "The seal of the receipt is not acceptable: "
                + found.message() + "."));
    }

    private void checkPlan(String selectionSha256) {
        Path plan = expected.selection();
        if (!Files.exists(plan)) {
            problem("PLAN_MISMATCH", "There is no plan at " + plan + ", so nothing shows that the receipt belongs to it.");
            return;
        }
        String digest;
        try {
            digest = Digests.sha256(plan);
        } catch (IOException e) {
            problem("PLAN_MISMATCH", e.getMessage());
            return;
        }
        if (!digest.equals(selectionSha256)) {
            problem("PLAN_MISMATCH", plan + " is not the plan of the receipt: its SHA-256 is " + digest
                    + ", and the receipt names " + selectionSha256 + ".");
        }
    }

    private void problem(String code, String message) {
        problems.add(new Reason(code, "", message, List.of()));
    }
}
