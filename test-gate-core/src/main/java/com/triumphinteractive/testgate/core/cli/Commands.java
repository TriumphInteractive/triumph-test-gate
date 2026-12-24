package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.policy.Glob;
import com.triumphinteractive.testgate.core.policy.PolicyRules;
import com.triumphinteractive.testgate.core.receipt.BaselineReceipt;
import com.triumphinteractive.testgate.core.receipt.KillSwitch;
import com.triumphinteractive.testgate.core.receipt.RunInput;
import com.triumphinteractive.testgate.core.receipt.RunReceipt;
import com.triumphinteractive.testgate.core.receipt.RunVerifier;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.receipt.TestReports;
import com.triumphinteractive.testgate.core.selection.GitRepository;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.GraphBuilder;
import com.triumphinteractive.testgate.core.graph.GraphContributor;
import com.triumphinteractive.testgate.core.graph.GraphJson;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import com.triumphinteractive.testgate.core.selection.TestEdits;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;

/** The six commands. Each one reads its whole request before it does anything. */
final class Commands {

    private static final Set<String> MODES = Set.of("preflight", "shadow", "authoritative");

    private final EngineParts parts;
    private final Seal seal;
    private final Clock clock;
    private final PrintStream out;

    Commands(EngineParts parts, Seal seal, Clock clock, PrintStream out) {
        this.parts = parts;
        this.seal = seal;
        this.clock = clock;
        this.out = out;
    }

    void graph(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path output = Request.path(request, "output");
        request.end();

        Files.deleteIfExists(output);
        RepositoryPaths paths = new RepositoryPaths(layout);
        WorkingTree tree = WorkingTree.capture(layout.repoRoot(), GitRepository.open(layout.repoRoot()), null,
                paths.sourceDirs(), path -> false, paths.defaultGateFiles());
        DependencyGraph graph = GraphBuilder.build(layout, tree.dirty() ? null : tree.headCommit(),
                ServiceLoader.load(GraphContributor.class).stream().map(ServiceLoader.Provider::get).toList());
        GraphJson.writeFile(output, graph);
        out.println("Graph: " + graph.classes().size() + " classes, " + graph.edges().size()
                + " edges, " + count(graph.tests()) + " test classes");
    }

    void plan(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        String mode = request.string("mode");
        boolean forceFull = request.bool("forceFull");
        String baseRef = request.nullableString("baseRef");
        Path headGraph = Request.path(request, "headGraph");
        BaselineFiles baselineFiles = BaselineFiles.parse(request.take("baseline"));
        SortedMap<String, String> toolchain = request.stringMap("toolchain");
        StrictObject policy = request.object("policy");
        List<String> alwaysFullRun = policy.strings("alwaysFullRun");
        List<String> disabledRules = policy.strings("disabledRules");
        List<String> ignored = policy.strings("ignored");
        boolean escalateOnBoot = policy.bool("escalateOnBootSetTouch");
        boolean enforceAppendOnly = policy.bool("enforceAppendOnlyTestEdits");
        SortedSet<String> canaries = policy.set("canaries");
        SortedMap<String, List<String>> sourceReadingTests = new TreeMap<>();
        policy.setMap("sourceReadingTests").forEach((test, globs) -> sourceReadingTests.put(test,
                List.copyOf(globs)));
        policy.end();
        Path killSwitchFile = Request.path(request, "killSwitch");
        Path output = Request.path(request, "output");
        request.end();
        if (!MODES.contains(mode)) {
            throw new JsonException("Unknown mode '" + mode + "'");
        }
        ignored.forEach(Glob::of);
        sourceReadingTests.values().forEach(globs -> globs.forEach(Glob::of));

        Files.deleteIfExists(output);
        RepositoryPaths paths = new RepositoryPaths(layout);
        GitRepository git = GitRepository.open(layout.repoRoot());
        String headGraphSha256 = Digests.sha256(headGraph);
        DependencyGraph head = GraphJson.readFile(headGraph);
        BaselineFiles.Loaded baseline = baselineFiles.load(parts, seal, git, toolchain);
        Predicate<String> switchFiles = paths.killSwitch(killSwitchFile);
        Predicate<String> gateFiles = switchFiles.or(paths.files(baselineFiles.paths()));
        WorkingTree tree = WorkingTree.capture(layout.repoRoot(), git, baseline.commit(), paths.sourceDirs(),
                switchFiles, gateFiles);
        SortedMap<String, String> weakened = enforceAppendOnly && baseline.coverage() != null
                ? TestEdits.weakened(layout.repoRoot(), git, baseline.commit(), tree.changes(),
                        baseline.graph(), paths.relative(layout.testSourceDirs()), parts::verifier)
                : new TreeMap<>();
        KillSwitch killSwitch = new KillSwitch(killSwitchFile, clock);
        Selection selection = ImpactSelector.select(new SelectionInput(baseline.coverage(), baseline.graph(), head,
                baseline.problems(), baseline.commit(), tree, weakened, paths.sourceDirs(),
                new SelectionPolicy(
                        PolicyRules.load(paths.project(), layout.adapters(), disabledRules, alwaysFullRun), ignored,
                        escalateOnBoot, canaries, sourceReadingTests, gateFiles),
                killSwitch.active() ? killSwitch.describe() : null, forceFull, mode.equals("shadow")));
        new SelectionDocument(selection, UUID.randomUUID().toString(), mode, baseRef, headGraphSha256,
                baseline.usable() ? baseline.coverageSha256() : null, baseline.usable() ? baseline.graphSha256() : null,
                enforceAppendOnly, toolchain, tree.digests()).write(output);
        Summary.print(selection, Summary.known(selection.selectedTests(), head.tests()), out);
    }

    void merge(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        Path shards = Request.path(request, "shards");
        SortedMap<String, Path> junitXml = Request.pathMap(request, "junitXml");
        SortedMap<String, String> toolchain = request.stringMap("toolchain");
        Path outputCoverage = Request.path(request, "outputCoverage");
        Path outputGraph = Request.path(request, "outputGraph");
        Path outputReceipt = Request.path(request, "outputReceipt");
        request.end();

        RepositoryPaths paths = new RepositoryPaths(layout);
        WorkingTree tree = WorkingTree.capture(layout.repoRoot(), GitRepository.open(layout.repoRoot()), null,
                paths.sourceDirs(), path -> false,
                paths.defaultGateFiles().or(paths.files(List.of(outputCoverage, outputGraph, outputReceipt))));
        DependencyGraph head = GraphJson.readFile(headGraph);
        if (tree.dirty() || !tree.headCommit().equals(head.commitSha())) {
            throw new GateFailedException(List.of("A baseline needs a clean working tree at one commit. HEAD is "
                    + tree.headCommit() + (tree.dirty() ? " with uncommitted changes" : "") + ", and the graph is from "
                    + (head.commitSha() == null ? "a dirty working tree" : head.commitSha()) + "."));
        }
        CoverageBaseline coverage = parts.mergeCoverage(head, shards, junitXml, toolchain);
        List<String> problems = incomplete(coverage, tree.headCommit());
        if (!problems.isEmpty()) {
            throw new GateFailedException(problems);
        }
        // The receipt is written last: until then, an old receipt does not match the new files.
        parts.writeCoverage(outputCoverage, coverage);
        GraphJson.writeFile(outputGraph, head);
        BaselineReceipt receipt = BaselineReceipt.of(coverage, Digests.sha256(outputCoverage),
                Digests.sha256(outputGraph));
        receipt.write(outputReceipt, seal);
        out.println("Baseline: " + receipt.testClasses() + " test classes at " + coverage.commitSha());
        List<String> withoutTests = head.tests().values().stream().flatMap(SortedSet::stream).distinct().sorted()
                .filter(test -> !coverage.testCoverage().containsKey(test)).toList();
        if (!withoutTests.isEmpty()) {
            out.println("No tests ran in " + withoutTests.size() + " classes that look like tests. The gate does not expect "
                    + "them until they change: " + String.join(", ", withoutTests));
        }
    }

    private static List<String> incomplete(CoverageBaseline coverage, String commit) {
        List<String> problems = new ArrayList<>();
        if (!coverage.commitSha().equals(commit)) {
            problems.add("The coverage is from " + coverage.commitSha() + " and not from " + commit + ".");
        }
        coverage.inventory().forEach((task, tests) -> tests.forEach((test, counts) -> {
            if (counts.failed() > 0) {
                problems.add(test + " failed in " + task + ".");
            }
            if (!coverage.testCoverage().containsKey(test)) {
                problems.add(test + " ran in " + task + " without a recording.");
            }
        }));
        if (coverage.inventory().values().stream().allMatch(SortedMap::isEmpty)) {
            problems.add("The recording has no tests.");
        }
        return problems;
    }

    void verify(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path selectionFile = Request.path(request, "selection");
        Path headGraph = Request.path(request, "headGraph");
        Path baselineCoverage = Request.nullablePath(request, "baselineCoverage");
        SortedMap<String, Path> junitXml = Request.pathMap(request, "junitXml");
        SortedMap<String, Path> executions = Request.pathMap(request, "executions");
        SortedMap<String, String> toolchain = request.stringMap("toolchain");
        Path killSwitchFile = Request.path(request, "killSwitch");
        boolean tripOnMissedFailure = request.bool("tripOnMissedFailure");
        SortedSet<String> infrastructureFailures = request.set("infrastructureFailures");
        Path output = Request.path(request, "output");
        request.end();

        Files.deleteIfExists(output);
        RepositoryPaths paths = new RepositoryPaths(layout);
        SelectionDocument plan = SelectionDocument.read(selectionFile);
        CoverageBaseline coverage = null;
        String coverageSha256 = null;
        if (plan.baselineCoverageSha256() != null) {
            boolean exists = baselineCoverage != null && Files.exists(baselineCoverage);
            coverageSha256 = exists ? Digests.sha256(baselineCoverage) : null;
            if (plan.baselineCoverageSha256().equals(coverageSha256)) {
                coverage = parts.readCoverage(baselineCoverage);
            }
        }
        SortedMap<String, TestReports> reports = new TreeMap<>();
        for (var entry : junitXml.entrySet()) {
            if (Files.isDirectory(entry.getValue())) {
                TestReports found = parts.readReports(entry.getValue());
                if (!found.counts().isEmpty() || !found.failed().isEmpty()) {
                    reports.put(entry.getKey(), found);
                }
            }
        }
        SortedMap<String, String> markers = new TreeMap<>();
        for (var entry : executions.entrySet()) {
            if (Files.exists(entry.getValue())) {
                markers.put(entry.getKey(), Files.readString(entry.getValue()).strip());
            }
        }
        KillSwitch killSwitch = new KillSwitch(killSwitchFile, clock);
        Predicate<String> switchFiles = paths.killSwitch(killSwitchFile);
        WorkingTree tree = WorkingTree.capture(layout.repoRoot(), GitRepository.open(layout.repoRoot()),
                plan.selection().baseCommit(), paths.sourceDirs(), switchFiles, path -> false);
        RunInput input = new RunInput(plan, tree, GraphJson.readFile(headGraph), Digests.sha256(headGraph),
                coverage, coverageSha256, toolchain, markers, reports, infrastructureFailures, killSwitch.active());
        RunVerifier.Result result = RunVerifier.verify(input);
        if (tripOnMissedFailure && !result.missedFailures().isEmpty()) {
            killSwitch.trip(plan.selection(), result.missedFailures());
        }
        RunReceipt.write(output, seal, input, result, Digests.sha256(selectionFile));
        if (!result.passed()) {
            throw new GateFailedException(result.problems().stream()
                    .map(problem -> problem.code() + ": " + problem.message()).toList());
        }
        int executed = reports.values().stream().mapToInt(found -> found.counts().size()).sum();
        out.println("PASSED: " + executed + " test classes ran as planned (" + plan.selection().decision() + ")");
    }

    void explain(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        BaselineFiles baselineFiles = BaselineFiles.parse(request.take("baseline"));
        String file = request.nullableString("file");
        String test = request.nullableString("test");
        request.end();
        if (file == null && test == null) {
            throw new JsonException("'file' and 'test' must not both be null");
        }
        DependencyGraph head = GraphJson.readFile(headGraph);
        GitRepository git = GitRepository.open(layout.repoRoot());
        BaselineFiles.Loaded baseline = baselineFiles.load(parts, seal, git, new TreeMap<>());
        baseline.problems().stream().filter(problem -> !problem.code().equals("TOOLCHAIN_MISMATCH"))
                .map(Reason::message).forEach(message -> out.println("Without recorded coverage: " + message));
        new Explanation(head, baseline).print(file, test, out);
    }

    void clearKillSwitch(StrictObject request) throws IOException {
        Path killSwitch = Request.path(request, "killSwitch");
        String reason = request.string("reason");
        Path auditLog = Request.path(request, "auditLog");
        request.end();
        out.println(new KillSwitch(killSwitch, clock).clear(reason, auditLog)
                ? "The kill-switch is cleared." : "The kill-switch was not active.");
    }

    static int count(SortedMap<String, SortedSet<String>> tests) {
        return tests.values().stream().mapToInt(SortedSet::size).sum();
    }
}
