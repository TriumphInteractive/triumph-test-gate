package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;

/**
 * Receipt of type {@code PART}: binds the {@code coverage.json} of one part of a split recording to what the part was
 * given and to the checkout that it ran in. It vouches for no baseline.
 *
 * @param recordingId id of the list that the part belongs to
 * @param attemptId   new each time a part is recorded, also if the same part is recorded again
 * @param graphSha256 digest of the graph as a baseline of this commit would have it
 * @param candidates  test task path to a digest of the class files that the task looked at
 * @param testsFound  the test tasks in which any test of this part had a result
 */
public record PartReceipt(
        String recordingId,
        String attemptId,
        String commitSha,
        String graphSha256,
        SortedMap<String, String> toolchain,
        SortedMap<String, String> candidates,
        Assignment tests,
        SortedSet<String> testsFound,
        String coverageSha256) {

    public static final String TYPE = "PART";
    private static final String ATTEMPT = "part-";
    private static final int SCHEMA_VERSION = 1;

    /**
     * Whether an id of a run is one of a part. The markers and the test owners of the tests have the id, so what the
     * tests of a part left cannot pass for a complete recording.
     */
    public static boolean isAttempt(String id) {
        return id.startsWith(ATTEMPT);
    }

    public void write(Path file, Seal seal) throws IOException {
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("type", TYPE);
        json.put("recordingId", recordingId);
        json.put("attemptId", attemptId);
        json.put("commitSha", commitSha);
        json.put("graphSha256", graphSha256);
        json.put("toolchain", toolchain);
        json.put("candidates", candidates);
        json.put("tests", tests.toJson());
        json.put("testsFound", testsFound);
        json.put("coverageSha256", coverageSha256);
        CanonicalJson.writeFile(file, seal.seal(json));
    }

    /** Reads the content. The caller checks the seal first. */
    public static PartReceipt parse(Map<String, Object> json) {
        StrictObject in = new StrictObject(json, "part");
        in.schemaVersion(SCHEMA_VERSION);
        String type = in.string("type");
        if (!type.equals(TYPE)) {
            throw new JsonException("It has the type " + type);
        }
        in.take("sealAlgorithm");
        in.take("seal");
        PartReceipt part = new PartReceipt(in.string("recordingId"), in.string("attemptId"), in.string("commitSha"),
                in.string("graphSha256"), in.stringMap("toolchain"), in.stringMap("candidates"),
                Assignment.parse(in.take("tests"), "tests"), in.set("testsFound"), in.string("coverageSha256"));
        in.end();
        if (!isAttempt(part.attemptId())) {
            throw new JsonException("Its attemptId " + part.attemptId() + " is not one of a part");
        }
        return part;
    }
}
