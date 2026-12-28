package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Receipt of type {@code RUN}: what was tested, how it was decided, and what happened. */
public final class RunReceipt {

    public static final String TYPE = "RUN";
    private static final int SCHEMA_VERSION = 1;

    private RunReceipt() {
    }

    /** @param parts the tries of a run in parts, or {@code null} for a run in one build */
    public static void write(Path file, Seal seal, RunInput input, RunVerifier.Result result, String selectionSha256,
            List<Map<String, Object>> parts) throws IOException {
        SelectionDocument plan = input.plan();
        Selection selection = plan.selection();
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("type", TYPE);
        json.put("outcome", result.passed() ? "PASSED" : "FAILED");
        json.put("problems", result.problems().stream().map(SelectionDocument::toJson).toList());
        json.put("notices", result.notices());
        json.put("missedFailures", result.missedFailures());
        json.put("commitSha", selection.headCommit());
        json.put("dirty", selection.dirty());
        json.put("baseCommit", selection.baseCommit());
        json.put("baseRef", plan.baseRef());
        json.put("mode", plan.mode());
        json.put("planId", plan.planId());
        json.put("decision", selection.decision().name());
        json.put("naturalDecision", selection.naturalDecision().name());
        json.put("project", plan.project());
        json.put("changeSetSha256", WorkingTree.changeSetDigest(plan.fileDigests()));
        // Of the bytes on disk. The commit and "dirty" say what Git sees, which is less.
        json.put("sourceFilesSha256", plan.sourceFilesSha256());
        json.put("headGraphSha256", plan.headGraphSha256());
        json.put("baselineCoverageSha256", plan.baselineCoverageSha256());
        json.put("baselineGraphSha256", plan.baselineGraphSha256());
        json.put("selectionSha256", selectionSha256);
        json.put("toolchain", input.toolchain());
        Map<String, Object> inventory = new TreeMap<>();
        input.reports().forEach((task, reports) -> {
            Map<String, Object> tests = new TreeMap<>();
            reports.forEach((test, counts) -> tests.put(test, Map.of("tests", counts.tests(),
                    "skipped", counts.skipped(), "failed", counts.failed())));
            inventory.put(task, tests);
        });
        json.put("executedInventory", inventory);
        if (parts != null) {
            json.put("parts", parts);
        }
        CanonicalJson.writeFile(file, seal.seal(json));
    }
}
