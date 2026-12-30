package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.json.Snapshot;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Content of {@code selection.json}: the selection and what it was computed from.
 *
 * @param runnable               what the test tasks can run of the selection
 * @param planId                 unique for each plan, so that results of another run cannot be mixed in
 * @param baselineCoverageSha256 of the baseline whose tests the run has to show, also if it may not narrow the
 *                               run; {@code null} if there is no baseline that can be read
 * @param baselineGraphSha256    {@code null} together with {@code baselineCoverageSha256}
 * @param appendOnlyEnforced     edits of existing tests are listed as escalations
 * @param editedTests            changed test source to the reason why the edit is more than an addition. A reviewer has
 *                               to judge these edits
 * @param bodyChanges            the rule that selected the tests for changed method bodies
 * @param fileDigests            each file that Git reports as changed to the SHA-256 of its content, {@code null} if
 *                               deleted
 * @param project                repository-relative directory of the project that the tests were selected for; empty
 *                               for the root directory. Projects of one build share commit and working tree, so
 *                               only this tells their plans apart
 * @param sourceFilesSha256      one digest of the paths and bytes of every file of the source and resource
 *                               directories, as {@code WorkingTree.sourceFilesDigest} computes it
 * @param localFiles             those of the files that the checked-out commit does not contain, each with the
 *                               digest of its bytes. Git says nothing about them, so only this names one of them
 *                               that changed after the plan
 * @param seal                   how the engine seals what it writes, as {@code Seal.policy} names it. The digests of
 *                               files in this document depend on it, and so does what the plan trusted
 */
public record SelectionDocument(
        Selection selection,
        RunnableTests runnable,
        String planId,
        String mode,
        String baseRef,
        String headGraphSha256,
        String baselineCoverageSha256,
        String baselineGraphSha256,
        boolean appendOnlyEnforced,
        SortedMap<String, String> editedTests,
        BodyChanges bodyChanges,
        SortedMap<String, String> toolchain,
        SortedMap<String, String> fileDigests,
        String project,
        String sourceFilesSha256,
        SortedMap<String, String> localFiles,
        String seal) {

    private static final String SELF_DIGEST = "selectionSha256";

    public void write(Path file) throws IOException {
        CanonicalJson.writeFile(file, document());
    }

    /** The complete content of the file, with the digest of itself. */
    public Map<String, Object> document() {
        Map<String, Object> json = toJson();
        json.put(SELF_DIGEST, Digests.sha256(CanonicalJson.write(json)));
        return json;
    }

    /** @throws JsonException if the file is not a selection, or was changed after it was written */
    public static SelectionDocument read(Path file) throws IOException {
        return parse(Snapshot.read(file));
    }

    /** @throws JsonException if the content is not a selection, or was changed after it was written */
    public static SelectionDocument parse(Snapshot file) {
        return parse(file.json(), file.file().toString());
    }

    /**
     * @param content as {@link #document} makes it
     * @param name    what a message calls it
     */
    public static SelectionDocument parse(Map<String, Object> content, String name) {
        Map<String, Object> json = new TreeMap<>(content);
        Object digest = json.remove(SELF_DIGEST);
        if (!Digests.sha256(CanonicalJson.write(json)).equals(digest)) {
            throw new JsonException("The digest of " + name + " does not match its content");
        }
        StrictObject in = new StrictObject(json, "selection");
        in.schemaVersion(Selection.SCHEMA_VERSION);
        Selection selection = new Selection(
                decision(in.string("decision")),
                decision(in.string("naturalDecision")),
                in.nullableString("baseCommit"),
                in.string("headCommit"),
                in.bool("dirty"),
                in.strings("changedFiles"),
                in.list("escalations", SelectionDocument::reason),
                in.setMap("selectedTests"),
                in.setMap("wouldSelect"),
                in.map("testReasons", SelectionDocument::reason),
                in.setMap("mayNotRun"),
                in.strings("ignoredChanges"));
        SelectionDocument document = new SelectionDocument(selection,
                new RunnableTests(in.set("tasksToFinish"), in.setMap("notLookedAt")), in.string("planId"),
                in.string("mode"), in.nullableString("baseRef"), in.string("headGraphSha256"),
                in.nullableString("baselineCoverageSha256"), in.nullableString("baselineGraphSha256"),
                in.bool("appendOnlyEnforced"), in.stringMap("editedTests"), bodyChanges(in.string("bodyChanges")),
                in.stringMap("toolchain"),
                in.map("changedFileDigests", (value, key) -> value == null ? null : CanonicalJson.string(value, key)),
                in.string("project"), in.string("sourceFilesSha256"), in.stringMap("localFiles"), in.string("seal"));
        in.end();
        return document;
    }

    private Map<String, Object> toJson() {
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", Selection.SCHEMA_VERSION);
        json.put("decision", selection.decision().name());
        json.put("naturalDecision", selection.naturalDecision().name());
        json.put("baseCommit", selection.baseCommit());
        json.put("headCommit", selection.headCommit());
        json.put("dirty", selection.dirty());
        json.put("changedFiles", selection.changedFiles());
        json.put("escalations", selection.escalations().stream().map(SelectionDocument::toJson).toList());
        json.put("selectedTests", selection.selectedTests());
        json.put("wouldSelect", selection.wouldSelect());
        Map<String, Object> reasons = new TreeMap<>();
        selection.testReasons().forEach((test, reason) -> reasons.put(test, toJson(reason)));
        json.put("testReasons", reasons);
        json.put("mayNotRun", selection.mayNotRun());
        json.put("ignoredChanges", selection.ignoredChanges());
        json.put("tasksToFinish", runnable.tasksToFinish());
        json.put("notLookedAt", runnable.notLookedAt());
        json.put("planId", planId);
        json.put("mode", mode);
        json.put("baseRef", baseRef);
        json.put("headGraphSha256", headGraphSha256);
        json.put("baselineCoverageSha256", baselineCoverageSha256);
        json.put("baselineGraphSha256", baselineGraphSha256);
        json.put("appendOnlyEnforced", appendOnlyEnforced);
        json.put("editedTests", editedTests);
        json.put("bodyChanges", bodyChanges.value());
        json.put("toolchain", toolchain);
        json.put("changedFileDigests", fileDigests);
        json.put("project", project);
        json.put("sourceFilesSha256", sourceFilesSha256);
        json.put("localFiles", localFiles);
        json.put("seal", seal);
        return json;
    }

    /**
     * What another plan has otherwise, each member with both values if they are short. Each plan has an id of its own,
     * and the text of a reason can name a path of the machine, so neither is compared. The codes and subjects are.
     */
    public List<String> differences(SelectionDocument other) {
        Map<String, Object> mine = comparable();
        Map<String, Object> theirs = other.comparable();
        List<String> differences = new ArrayList<>();
        mine.forEach((member, value) -> {
            Object another = theirs.get(member);
            if (!Objects.equals(value, another)) {
                differences.add(isShort(value) && isShort(another) ? member + " was " + value + " and is " + another
                        : member);
            }
        });
        return differences;
    }

    private static boolean isShort(Object value) {
        return value == null || value instanceof String || value instanceof Boolean;
    }

    private Map<String, Object> comparable() {
        Map<String, Object> json = toJson();
        json.remove("planId");
        json.put("editedTests", editedTests.keySet());
        json.put("escalations", selection.escalations().stream().map(SelectionDocument::withoutText).toList());
        Map<String, Object> reasons = new TreeMap<>();
        selection.testReasons().forEach((test, reason) -> reasons.put(test, withoutText(reason)));
        json.put("testReasons", reasons);
        return json;
    }

    private static List<String> withoutText(Reason reason) {
        return List.of(reason.code(), reason.subject());
    }

    /** How a message names a project. */
    public static String describeProject(String project) {
        return "the project in " + (project.isEmpty() ? "the root directory of the repository" : project);
    }

    public static Map<String, Object> toJson(Reason reason) {
        return Map.of("code", reason.code(), "subject", reason.subject(), "message", reason.message(),
                "path", reason.path());
    }

    private static Reason reason(Object value, String name) {
        StrictObject in = new StrictObject(value, name);
        Reason reason = new Reason(in.string("code"), in.string("subject"), in.string("message"),
                in.strings("path"));
        in.end();
        return reason;
    }

    private static BodyChanges bodyChanges(String value) {
        try {
            return BodyChanges.of(value);
        } catch (IllegalArgumentException e) {
            throw new JsonException("Unknown value '" + value + "' of bodyChanges");
        }
    }

    private static Decision decision(String name) {
        try {
            return Decision.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw new JsonException("Unknown decision '" + name + "'");
        }
    }
}
