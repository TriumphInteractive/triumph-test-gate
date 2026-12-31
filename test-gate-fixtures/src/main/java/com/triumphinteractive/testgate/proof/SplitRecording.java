package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Records a fixture in several parts, each compiled and run in a copy of its own, and makes one baseline of them. The
 * classes of each task go to the parts in turn, so neighbors that share a context or a test JVM in one build are apart.
 */
final class SplitRecording {

    private static final String COVERAGE = ".test-gate/baseline/coverage.json";

    private final Workspace template;
    private final Path work;
    private final Path logs;

    /** @param template a clean checkout without any build output */
    SplitRecording(Workspace template, Path work, Path logs) {
        this.template = template;
        this.work = work;
        this.logs = logs;
    }

    /** Leaves the baseline of the parts in the template. It must have the inventory of a recording in one build. */
    void record(int parts) throws IOException, InterruptedException {
        List<Workspace> copies = new ArrayList<>();
        for (int i = 0; i < parts; i++) {
            // Before the first build, so that each copy compiles for itself.
            copies.add(template.copyTo(work.resolve("part-" + i)));
        }
        run(template, "baseline-in-one-build", "-PtestGateCollect=true", "testGateMergeCoverage");
        Object inventory = CanonicalJson.readFile(template.projectFile(COVERAGE)).get("inventory");

        run(template, "list", "testGateListTests");
        // The next build may write the file again.
        Path list = Files.copy(template.projectFile("build/test-gate/tests.json"), work.resolve("tests.json"));
        Map<String, Object> tests = CanonicalJson.readFile(list);
        List<SortedMap<String, Object>> assignments = divide(CanonicalJson.object(tests.get("tests"), "tests"), parts);
        Path collected = Files.createDirectories(work.resolve("parts"));
        for (int i = 0; i < parts; i++) {
            Path file = work.resolve("part-" + i + ".json");
            CanonicalJson.writeFile(file, new TreeMap<>(Map.of("schemaVersion", 1, "recordingId",
                    tests.get("recordingId"), "tests", assignments.get(i))));
            run(copies.get(i), "part-" + i, "-PtestGateCollect=true", "-PtestGatePart=" + file, "testGateRecordPart");
            Path target = Files.createDirectory(collected.resolve("part-" + i));
            for (String name : List.of("coverage.json", "part.json")) {
                Files.copy(copies.get(i).projectFile("build/test-gate/part/" + name), target.resolve(name));
            }
        }
        // Nothing of the recording in one build may stand in for the merge.
        Workspace.delete(template.projectFile(".test-gate"));
        run(template, "merge-parts", "-PtestGateTests=" + list, "-PtestGateParts=" + collected, "testGateMergeParts");
        if (!inventory.equals(CanonicalJson.readFile(template.projectFile(COVERAGE)).get("inventory"))) {
            throw new IllegalStateException("The parts have other results than the recording in one build, see " + work);
        }
        System.out.printf("Recorded in %d parts, with the inventory of a recording in one build%n", parts);
    }

    /** A task without a known test class goes to the first part as a whole. */
    static List<SortedMap<String, Object>> divide(Map<String, Object> tests, int parts) {
        List<SortedMap<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < parts; i++) {
            result.add(new TreeMap<>());
        }
        int next = 0;
        for (Map.Entry<String, Object> task : new TreeMap<>(tests).entrySet()) {
            List<String> classes = CanonicalJson.strings(task.getValue(), task.getKey());
            if (classes.isEmpty()) {
                result.getFirst().put(task.getKey(), "*");
            }
            List<List<String>> divided = new ArrayList<>();
            for (int i = 0; i < parts; i++) {
                divided.add(new ArrayList<>());
            }
            for (String name : classes) {
                divided.get(next++ % parts).add(name);
            }
            for (int i = 0; i < parts; i++) {
                if (!divided.get(i).isEmpty()) {
                    result.get(i).put(task.getKey(), divided.get(i));
                }
            }
        }
        if (result.stream().anyMatch(Map::isEmpty)) {
            throw new IllegalArgumentException("More parts than test classes: " + parts);
        }
        return result;
    }

    private void run(Workspace workspace, String name, String... arguments) throws IOException, InterruptedException {
        Path log = logs.resolve(name + ".log");
        if (workspace.gradle(log, arguments) != 0) {
            throw new IllegalStateException("The build failed, see " + log);
        }
    }
}
