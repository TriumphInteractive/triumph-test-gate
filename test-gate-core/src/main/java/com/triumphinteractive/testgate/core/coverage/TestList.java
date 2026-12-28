package com.triumphinteractive.testgate.core.coverage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.selection.StrictObject;

/**
 * What the parts of a split recording have to run together.
 *
 * @param recordingId new for each recording, so that a part of another one is not taken for a part of this one
 * @param commitSha   the commit to record
 * @param tests       every participating test task with its test classes, possibly none
 */
public record TestList(String recordingId, String commitSha, SortedMap<String, SortedSet<String>> tests) {

    private static final int SCHEMA_VERSION = 1;

    /** The classes that may be tests, without those that the patterns of their task leave out. */
    public static SortedMap<String, SortedSet<String>> of(DependencyGraph graph,
            SortedMap<String, TestTaskSetup> testTasks) {
        SortedMap<String, SortedSet<String>> lists = new TreeMap<>();
        testTasks.forEach((task, setup) -> {
            SortedSet<String> tests = new TreeSet<>(graph.tests().getOrDefault(task, new TreeSet<>()));
            tests.removeAll(setup.excluded());
            lists.put(task, tests);
        });
        return lists;
    }

    public void write(Path file) throws IOException {
        CanonicalJson.writeFile(file, new TreeMap<>(Map.of("schemaVersion", SCHEMA_VERSION, "recordingId", recordingId,
                "commitSha", commitSha, "tests", tests)));
    }

    public static TestList read(Path file) throws IOException {
        StrictObject in = new StrictObject(Snapshot.read(file).json(), "the list of the tests");
        in.schemaVersion(SCHEMA_VERSION);
        TestList list = new TestList(in.string("recordingId"), in.string("commitSha"),
                in.map("tests", StrictObject::distinct));
        in.end();
        return list;
    }
}
