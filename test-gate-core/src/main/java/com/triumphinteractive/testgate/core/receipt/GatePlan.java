package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Document of type {@code GATE_PLAN}: the plan of a gate run in parts, with what every checkout of the run must be. The
 * plan alone names no setup of a test task, because in one build each task compares itself with the state of the run.
 *
 * @param testTasks  test task path to its setup
 * @param candidates test task path to a digest of the class files that the task looks at
 */
public record GatePlan(SelectionDocument plan, SortedMap<String, TestTaskSetup> testTasks,
        SortedMap<String, String> candidates) {

    public static final String TYPE = "GATE_PLAN";
    private static final int SCHEMA_VERSION = 1;

    /** The id that the part files of this run have. */
    public String recordingId() {
        return plan.planId();
    }

    public boolean full() {
        return plan.selection().decision() == Decision.FULL;
    }

    /**
     * What the parts have to share: the selected tests, without the classes that their task does not look at.
     * No part could run one of those, and the last step judges them as a run in one build does.
     */
    public SortedMap<String, SortedSet<String>> tests() {
        SortedMap<String, SortedSet<String>> tests = new TreeMap<>();
        testTasks.keySet().forEach(task -> {
            SortedSet<String> selected = new TreeSet<>(plan.selection().selectedTests().getOrDefault(task,
                    new TreeSet<>()));
            selected.removeAll(plan.runnable().notLookedAt().getOrDefault(task, new TreeSet<>()));
            tests.put(task, selected);
        });
        return tests;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> setups = new TreeMap<>();
        testTasks.forEach((task, setup) -> setups.put(task, setup.toJson()));
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("type", TYPE);
        json.put("recordingId", recordingId());
        json.put("commitSha", plan.selection().headCommit());
        json.put("tests", tests());
        json.put("selection", plan.document());
        json.put("testTasks", setups);
        json.put("candidates", candidates);
        return json;
    }

    /**
     * Reads the content. The caller checks the seal first.
     *
     * @throws JsonException if a member is wrong, or says something else than the selection
     */
    public static GatePlan parse(Map<String, Object> json) {
        StrictObject in = new StrictObject(json, "plan");
        in.schemaVersion(SCHEMA_VERSION);
        String type = in.string("type");
        if (!type.equals(TYPE)) {
            throw new JsonException("It has the type " + type);
        }
        in.take("sealAlgorithm");
        in.take("seal");
        String recordingId = in.string("recordingId");
        String commitSha = in.string("commitSha");
        SortedMap<String, SortedSet<String>> tests = in.map("tests", StrictObject::distinct);
        GatePlan plan = new GatePlan(SelectionDocument.parse(CanonicalJson.object(in.take("selection"), "selection"),
                "the selection in it"), in.map("testTasks", TestTaskSetup::parse), in.stringMap("candidates"));
        in.end();
        if (!recordingId.equals(plan.recordingId()) || !commitSha.equals(plan.plan().selection().headCommit())
                || !tests.equals(plan.tests()) || !plan.testTasks().keySet().equals(plan.candidates().keySet())) {
            throw new JsonException("Its members do not agree with the selection in it");
        }
        return plan;
    }
}
