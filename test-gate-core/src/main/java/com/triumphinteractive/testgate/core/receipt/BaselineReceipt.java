package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/** Receipt of type {@code BASELINE}: binds {@code coverage.json} and {@code graph.json} to one commit. */
public record BaselineReceipt(
        String commitSha,
        SortedMap<String, String> toolchain,
        String coverageSha256,
        String graphSha256,
        int testClasses) {

    public static final String TYPE = "BASELINE";
    private static final int SCHEMA_VERSION = 1;

    public static BaselineReceipt of(CoverageBaseline baseline, String coverageSha256, String graphSha256) {
        return new BaselineReceipt(baseline.commitSha(), baseline.toolchain(), coverageSha256, graphSha256,
                baseline.inventory().values().stream().mapToInt(Map::size).sum());
    }

    public void write(Path file, Seal seal) throws IOException {
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("type", TYPE);
        json.put("commitSha", commitSha);
        json.put("toolchain", toolchain);
        json.put("coverageSha256", coverageSha256);
        json.put("graphSha256", graphSha256);
        json.put("testClasses", testClasses);
        CanonicalJson.writeFile(file, seal.seal(json));
    }

    /** Reads the content. The caller checks the seal first. */
    public static BaselineReceipt parse(Map<String, Object> json) {
        StrictObject in = new StrictObject(json, "receipt");
        in.schemaVersion(SCHEMA_VERSION);
        String type = in.string("type");
        if (!type.equals(TYPE)) {
            throw new JsonException("The receipt has the type " + type);
        }
        in.take("sealAlgorithm");
        in.take("seal");
        BaselineReceipt receipt = new BaselineReceipt(in.string("commitSha"), in.stringMap("toolchain"),
                in.string("coverageSha256"), in.string("graphSha256"), in.integer("testClasses"));
        in.end();
        return receipt;
    }
}
