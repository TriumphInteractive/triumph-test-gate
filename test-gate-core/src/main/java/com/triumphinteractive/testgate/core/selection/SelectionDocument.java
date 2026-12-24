package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Content of {@code selection.json}: the selection and what it was computed from.
 *
 * @param planId                 unique for each plan, so that results of another run cannot be mixed in
 * @param baselineCoverageSha256 {@code null} if the baseline was not usable
 * @param baselineGraphSha256    {@code null} if the baseline was not usable
 * @param appendOnlyEnforced     edits of existing tests are listed as escalations
 * @param fileDigests            changed file to the SHA-256 of its content, {@code null} if deleted
 */
public record SelectionDocument(
        Selection selection,
        String planId,
        String mode,
        String baseRef,
        String headGraphSha256,
        String baselineCoverageSha256,
        String baselineGraphSha256,
        boolean appendOnlyEnforced,
        SortedMap<String, String> toolchain,
        SortedMap<String, String> fileDigests) {

    private static final String SELF_DIGEST = "selectionSha256";

    public void write(Path file) throws IOException {
        Map<String, Object> json = toJson();
        json.put(SELF_DIGEST, Digests.sha256(CanonicalJson.write(json)));
        CanonicalJson.writeFile(file, json);
    }

    /** @throws JsonException if the file is not a selection, or was changed after it was written */
    public static SelectionDocument read(Path file) throws IOException {
        Map<String, Object> json = new TreeMap<>(CanonicalJson.readFile(file));
        Object digest = json.remove(SELF_DIGEST);
        if (!Digests.sha256(CanonicalJson.write(json)).equals(digest)) {
            throw new JsonException("The digest of " + file + " does not match its content");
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
                in.setMap("mayNotRun"));
        SelectionDocument document = new SelectionDocument(selection, in.string("planId"), in.string("mode"),
                in.nullableString("baseRef"), in.string("headGraphSha256"),
                in.nullableString("baselineCoverageSha256"), in.nullableString("baselineGraphSha256"),
                in.bool("appendOnlyEnforced"), in.stringMap("toolchain"),
                in.map("changedFileDigests", (value, key) -> value == null ? null : CanonicalJson.string(value, key)));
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
        json.put("planId", planId);
        json.put("mode", mode);
        json.put("baseRef", baseRef);
        json.put("headGraphSha256", headGraphSha256);
        json.put("baselineCoverageSha256", baselineCoverageSha256);
        json.put("baselineGraphSha256", baselineGraphSha256);
        json.put("appendOnlyEnforced", appendOnlyEnforced);
        json.put("toolchain", toolchain);
        json.put("changedFileDigests", fileDigests);
        return json;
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

    private static Decision decision(String name) {
        try {
            return Decision.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw new JsonException("Unknown decision '" + name + "'");
        }
    }
}
