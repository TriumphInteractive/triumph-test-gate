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
     * A baseline and what is wrong with it. Two questions are kept apart. Can it be read: then it says which tests
     * a run has to show, and every plan names it, so that a run for which it may not be used still cannot lose a
     * test of it. And may it narrow a run: only if its receipt vouches for it and its commit is there to compare
     * the files with.
     *
     * @param recorded       {@code null} if there is no baseline that can be read; {@code problems} then says why
     * @param recordedGraph  {@code null} together with {@code recorded}
     * @param coverageSha256 {@code null} together with {@code recorded}
     * @param trusted        the receipt is acceptable and the commit is in this clone
     * @param problems       why the baseline may not narrow a run; empty if it may
     */
    record Loaded(CoverageBaseline recorded, DependencyGraph recordedGraph, String coverageSha256,
            String graphSha256, boolean trusted, List<Reason> problems) {

        /** The recording for a selection, or {@code null}. A problem can still make the run a complete one. */
        CoverageBaseline coverage() {
            return trusted ? recorded : null;
        }

        /** {@code null} together with {@link #coverage()}. */
        DependencyGraph graph() {
            return trusted ? recordedGraph : null;
        }

        /** The commit to compare the files with, or {@code null}. */
        String commit() {
            return trusted ? recorded.commitSha() : null;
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
            recorded = CoverageJson.parse(coverageFile.text(), coverage.toString());
            base = GraphJson.read(graphFile.reader());
        } catch (IOException | RuntimeException e) {
            String why = String.valueOf(e.getMessage());
            return failed("BASELINE_INVALID", "The baseline cannot be read: " + why + (why.endsWith(".") ? "" : ".")
                    + " Record a new one with testGateMergeCoverage -PtestGateCollect=true.");
        }
        if (!recorded.commitSha().equals(base.commitSha())) {
            return failed("BASELINE_INVALID", "Coverage and graph of the baseline are not from the same clean commit.");
        }
        boolean red = recorded.inventory().values().stream().flatMap(tests -> tests.values().stream())
                .anyMatch(counts -> counts.failed() > 0);
        if (red || recorded.inventory().isEmpty()) {
            return failed("BASELINE_INVALID", "The baseline was not recorded from a green run.");
        }
        // From here on the baseline says which tests a run has to show, whatever else is wrong with it.
        Optional<Reason> problem;
        try {
            problem = checkReceipt(seal, coverageSha256, graphSha256);
        } catch (IOException | RuntimeException e) {
            problem = Optional.of(new Reason("BASELINE_INVALID", "", "The receipt of the baseline cannot be read: "
                    + e.getMessage(), List.of()));
        }
        if (problem.isEmpty() && !git.hasCommit(recorded.commitSha())) {
            problem = Optional.of(new Reason("BASELINE_COMMIT_UNAVAILABLE", "", "The baseline commit "
                    + recorded.commitSha() + " is not in this clone. Fetch more history.", List.of()));
        }
        if (problem.isPresent()) {
            return new Loaded(recorded, base, coverageSha256, graphSha256, false, List.of(problem.get()));
        }
        List<Reason> problems = recorded.toolchain().equals(toolchain) ? List.of()
                : List.of(new Reason("TOOLCHAIN_MISMATCH", "", "The baseline was recorded with another toolchain: "
                        + differences(recorded.toolchain(), toolchain) + ".", List.of()));
        return new Loaded(recorded, base, coverageSha256, graphSha256, true, problems);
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

    /** What two toolchains differ in, for a message. */
    static String differences(SortedMap<String, String> before, SortedMap<String, String> now) {
        TreeSet<String> names = new TreeSet<>(before.keySet());
        names.addAll(now.keySet());
        names.removeIf(name -> Objects.equals(before.get(name), now.get(name)));
        return String.join(", ", names.stream()
                .map(name -> name + " was " + before.get(name) + " and is " + now.get(name)).toList());
    }

    private static Loaded failed(String code, String message) {
        return new Loaded(null, null, null, null, false, List.of(new Reason(code, "", message, List.of())));
    }
}
