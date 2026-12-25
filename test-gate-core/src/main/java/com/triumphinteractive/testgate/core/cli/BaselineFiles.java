package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.CoverageJson;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.receipt.BaselineReceipt;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.GitRepository;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.GraphJson;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Locations of a baseline from a request. Each path can be {@code null}. */
record BaselineFiles(Path coverage, Path graph, Path receipt, boolean requireSealed) {

    static BaselineFiles parse(Object value) {
        if (value == null) {
            return new BaselineFiles(null, null, null, true);
        }
        StrictObject in = new StrictObject(value, "baseline");
        BaselineFiles files = new BaselineFiles(Request.nullablePath(in, "coverage"),
                Request.nullablePath(in, "graph"), Request.nullablePath(in, "receipt"), in.bool("requireSealed"));
        in.end();
        return files;
    }

    List<Path> paths() {
        return Stream.of(coverage, graph, receipt).filter(Objects::nonNull).toList();
    }

    /**
     * A baseline and what is wrong with it.
     *
     * @param coverage {@code null} if there is nothing to compare with; {@code problems} is then not empty
     */
    record Loaded(CoverageBaseline coverage, DependencyGraph graph, String coverageSha256, String graphSha256,
            List<Reason> problems) {

        String commit() {
            return coverage == null ? null : coverage.commitSha();
        }

        boolean usable() {
            return problems.isEmpty();
        }
    }

    Loaded load(Seal seal, GitRepository git, SortedMap<String, String> toolchain) {
        if (coverage == null || graph == null || !Files.exists(coverage) || !Files.exists(graph)) {
            return failed("BASELINE_MISSING", "There is no complete baseline.");
        }
        CoverageBaseline recorded;
        DependencyGraph base;
        String coverageSha256;
        String graphSha256;
        try {
            // Each file is read once, so that what the receipt names is what is used.
            Snapshot coverageFile = Snapshot.read(coverage).withUnixLineEndings();
            Snapshot graphFile = Snapshot.read(graph).withUnixLineEndings();
            coverageSha256 = coverageFile.sha256();
            graphSha256 = graphFile.sha256();
            Optional<Reason> receiptProblem = checkReceipt(seal, coverageSha256, graphSha256);
            if (receiptProblem.isPresent()) {
                return failed(receiptProblem.get().code(), receiptProblem.get().message());
            }
            recorded = CoverageJson.parse(coverageFile.text(), coverage.toString());
            base = GraphJson.parse(graphFile.text());
        } catch (IOException | RuntimeException e) {
            return failed("BASELINE_INVALID", "The baseline cannot be read: " + e.getMessage());
        }
        if (!recorded.commitSha().equals(base.commitSha())) {
            return failed("BASELINE_INVALID", "Coverage and graph of the baseline are not from the same clean commit.");
        }
        boolean red = recorded.inventory().values().stream().flatMap(tests -> tests.values().stream())
                .anyMatch(counts -> counts.failed() > 0);
        if (red || recorded.inventory().isEmpty()) {
            return failed("BASELINE_INVALID", "The baseline was not recorded from a green run.");
        }
        if (!git.hasCommit(recorded.commitSha())) {
            return failed("BASELINE_COMMIT_UNAVAILABLE", "The baseline commit " + recorded.commitSha()
                    + " is not in this clone. Fetch more history.");
        }
        List<Reason> problems = recorded.toolchain().equals(toolchain) ? List.of()
                : List.of(new Reason("TOOLCHAIN_MISMATCH", "", "The baseline was recorded with another toolchain: "
                        + differences(recorded.toolchain(), toolchain) + ".", List.of()));
        return new Loaded(recorded, base, coverageSha256, graphSha256, problems);
    }

    private Optional<Reason> checkReceipt(Seal seal, String coverageSha256, String graphSha256) throws IOException {
        if (receipt == null || !Files.exists(receipt)) {
            return requireSealed ? Optional.of(new Reason("BASELINE_UNSEALED", "", "The baseline has no receipt.",
                    List.of())) : Optional.empty();
        }
        Map<String, Object> json = CanonicalJson.readFile(receipt);
        Optional<Seal.Problem> problem = seal.check(json);
        if (problem.isPresent()) {
            return Optional.of(new Reason(problem.get().damaged() ? "BASELINE_INVALID" : "BASELINE_UNSEALED", "",
                    "The receipt of the baseline is not acceptable: " + problem.get().message() + ".", List.of()));
        }
        BaselineReceipt content = BaselineReceipt.parse(json);
        if (!content.coverageSha256().equals(coverageSha256) || !content.graphSha256().equals(graphSha256)) {
            return Optional.of(new Reason("BASELINE_INVALID", "",
                    "Coverage or graph of the baseline is not the one that the receipt describes.", List.of()));
        }
        return Optional.empty();
    }

    private static String differences(SortedMap<String, String> before, SortedMap<String, String> now) {
        TreeSet<String> names = new TreeSet<>(before.keySet());
        names.addAll(now.keySet());
        names.removeIf(name -> Objects.equals(before.get(name), now.get(name)));
        return String.join(", ", names.stream()
                .map(name -> name + " was " + before.get(name) + " and is " + now.get(name)).toList());
    }

    private static Loaded failed(String code, String message) {
        return new Loaded(null, null, null, null, List.of(new Reason(code, "", message, List.of())));
    }
}
