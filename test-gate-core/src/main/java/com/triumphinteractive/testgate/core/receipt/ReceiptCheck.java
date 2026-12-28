package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;

/**
 * Decides whether the receipt of a run is acceptable as evidence for a commit of a project, for example before a
 * release. It reads the receipt and the plan and nothing else: it does not look at the working tree.
 */
public final class ReceiptCheck {

    /**
     * @param selection        the plan that the receipt must describe
     * @param requireKeyedSeal demand a seal that was made with the key of {@link Seal#KEY_VARIABLE}
     * @param head             the commit that the receipt must be for
     * @param modes            accepted modes of the run
     * @param project          repository-relative directory of the project that the receipt must be for, empty for
     *                         the root directory
     */
    public record Expectation(Path receipt, Path selection, boolean requireKeyedSeal, String head, boolean allowDirty,
            SortedSet<String> modes, String project) {
    }

    /**
     * @param problems why the receipt is not accepted; empty if it is
     * @param summary  what was accepted, for humans; {@code null} if there are problems
     * @param keyed    whether the accepted seal was made with a key. A plain digest is no signature.
     * @param notes    what an accepted receipt does not say; for humans
     */
    public record Result(List<Reason> problems, String summary, boolean keyed, List<String> notes) {

        public boolean accepted() {
            return problems.isEmpty();
        }
    }

    /** How many paths a note names. */
    private static final int LISTED_FILES = 10;

    private final Expectation expected;
    private final Seal seal;
    private final List<Reason> problems = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    private ReceiptCheck(Expectation expected, Seal seal) {
        this.expected = expected;
        this.seal = seal;
    }

    public static Result check(Expectation expected, Seal seal) {
        ReceiptCheck check = new ReceiptCheck(expected, seal);
        String summary = check.run();
        boolean accepted = check.problems.isEmpty();
        if (accepted && !seal.hasKey()) {
            check.notes.add("The seal is a plain digest. It shows that the file is intact, not who wrote it.");
        }
        return new Result(List.copyOf(check.problems), accepted ? summary : null, accepted && seal.hasKey(),
                accepted ? List.copyOf(check.notes) : List.of());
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
        String project;
        boolean dirty;
        try {
            outcome = CanonicalJson.string(json.get("outcome"), "outcome");
            commit = CanonicalJson.string(json.get("commitSha"), "commitSha");
            mode = CanonicalJson.string(json.get("mode"), "mode");
            project = CanonicalJson.string(json.get("project"), "project");
            dirty = CanonicalJson.bool(json.get("dirty"), "dirty");
            CanonicalJson.string(json.get("selectionSha256"), "selectionSha256");
        } catch (RuntimeException e) {
            problem("RECEIPT_UNREADABLE", file + " cannot be read as a receipt: " + e.getMessage());
            return null;
        }
        checkPlan(json);
        int parts = 0;
        try {
            parts = noteParts(json);
        } catch (RuntimeException e) {
            problem("RECEIPT_UNREADABLE", file + " cannot be read as a receipt: " + e.getMessage());
        }
        if (!outcome.equals("PASSED")) {
            problem("RECEIPT_NOT_PASSED", "The run did not pass: its outcome is " + outcome + ".");
        }
        if (!project.equals(expected.project())) {
            problem("RECEIPT_PROJECT", "The receipt is for " + SelectionDocument.describeProject(project)
                    + ", and this check is for " + SelectionDocument.describeProject(expected.project()) + ".");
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
                + ", decision " + json.get("decision") + (parts == 0 ? "" : ", in " + parts
                        + (parts == 1 ? " part" : " parts"))
                + ", seal " + Seal.algorithm(json).orElse("none");
    }

    /**
     * What a run in parts passed over. A person who releases should know of a test that failed first and passed later,
     * and of a try that broke off.
     *
     * @return the number of parts, 0 for a run in one build
     */
    private int noteParts(Map<String, Object> receipt) {
        if (!receipt.containsKey("parts")) {
            return 0;
        }
        int counted = 0;
        for (Object item : CanonicalJson.array(receipt.get("parts"), "parts")) {
            Map<String, Object> part = CanonicalJson.object(item, "parts");
            String id = CanonicalJson.string(part.get("attemptId"), "attemptId");
            if (CanonicalJson.bool(part.get("counted"), "counted")) {
                counted++;
            }
            if (!CanonicalJson.string(part.get("state"), "state").equals("FINISHED")) {
                notes.add(id + " did not finish, and nobody knows whether a test failed in it. Whoever gave the "
                        + "verdict said that its build broke off.");
            }
            CanonicalJson.object(part.get("failed"), "failed").forEach((task, tests) -> notes.add(String.join(", ",
                    CanonicalJson.strings(tests, task)) + " of " + task + " failed in " + id
                    + " and passed when the part was repeated."));
        }
        return counted;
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

    /**
     * The receipt must name the plan by its digest and say the same as the plan. The bytes that are hashed are the
     * bytes that are read, so no other file can stand in between.
     */
    private void checkPlan(Map<String, Object> receipt) {
        Path file = expected.selection();
        if (!Files.exists(file)) {
            problem("PLAN_MISMATCH", "There is no plan at " + file + ", so nothing shows that the receipt belongs to it.");
            return;
        }
        Snapshot content;
        try {
            content = Snapshot.read(file);
        } catch (IOException e) {
            problem("PLAN_MISMATCH", e.getMessage());
            return;
        }
        if (!content.sha256().equals(receipt.get("selectionSha256"))) {
            problem("PLAN_MISMATCH", file + " is not the plan of the receipt: its SHA-256 is " + content.sha256()
                    + ", and the receipt names " + receipt.get("selectionSha256") + ".");
            return;
        }
        SelectionDocument plan;
        try {
            plan = SelectionDocument.parse(content);
        } catch (RuntimeException e) {
            problem("PLAN_MISMATCH", file + " cannot be read as a plan: " + e.getMessage());
            return;
        }
        Map<String, Object> planned = new TreeMap<>();
        planned.put("planId", plan.planId());
        planned.put("decision", plan.selection().decision().name());
        planned.put("mode", plan.mode());
        planned.put("commitSha", plan.selection().headCommit());
        planned.put("dirty", plan.selection().dirty());
        planned.put("project", plan.project());
        planned.put("sourceFilesSha256", plan.sourceFilesSha256());
        List<String> different = planned.entrySet().stream()
                .filter(member -> !member.getValue().equals(receipt.get(member.getKey())))
                .map(member -> "'" + member.getKey() + "' is " + receipt.get(member.getKey()) + " in the receipt and "
                        + member.getValue() + " in the plan").toList();
        if (!different.isEmpty()) {
            problem("PLAN_MISMATCH", "The receipt names " + file + " as its plan and contradicts it: "
                    + String.join("; ", different) + ".");
            return;
        }
        int local = plan.localFiles().size();
        if (local > 0) {
            List<String> paths = plan.localFiles().keySet().stream().limit(LISTED_FILES).toList();
            notes.add("The run had " + local + (local == 1 ? " file" : " files") + " in the source directories that "
                    + "the commit does not contain: " + String.join(", ", paths)
                    + (local > paths.size() ? ", and " + (local - paths.size()) + " more" : ""));
        }
    }

    private void problem(String code, String message) {
        problems.add(new Reason(code, "", message, List.of()));
    }
}
