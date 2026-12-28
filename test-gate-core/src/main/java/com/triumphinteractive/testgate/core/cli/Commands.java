package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.CoverageException;
import com.triumphinteractive.testgate.core.coverage.CoverageJson;
import com.triumphinteractive.testgate.core.coverage.CoverageMerger;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestList;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.coverage.TestOwnersException;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.policy.Glob;
import com.triumphinteractive.testgate.core.policy.PolicyRules;
import com.triumphinteractive.testgate.core.receipt.BaselineReceipt;
import com.triumphinteractive.testgate.core.receipt.KillSwitch;
import com.triumphinteractive.testgate.core.receipt.PartReceipt;
import com.triumphinteractive.testgate.core.receipt.ReceiptCheck;
import com.triumphinteractive.testgate.core.receipt.RunInput;
import com.triumphinteractive.testgate.core.receipt.RunReceipt;
import com.triumphinteractive.testgate.core.receipt.RunVerifier;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.GitRepository;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.FileContent;
import com.triumphinteractive.testgate.core.graph.GraphBuilder;
import com.triumphinteractive.testgate.core.graph.GraphContributor;
import com.triumphinteractive.testgate.core.graph.GraphJson;
import com.triumphinteractive.testgate.core.graph.LineEnding;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.LibraryAnnotations;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import com.triumphinteractive.testgate.core.selection.TestEdits;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** The commands. Each one reads its whole request before it does anything. */
final class Commands {

    /** Problems of a run that still shows whether the selection would have been right. */
    private static final Set<String> ABOUT_FAILURES = Set.of("TEST_FAILED", "MISSED_FAILURE");
    private static final Set<String> MODES = Set.of("preflight", "shadow", "authoritative");

    private final Seal seal;
    private final Clock clock;
    private final Consumer<String> out;

    Commands(Seal seal, Clock clock, Consumer<String> out) {
        this.seal = seal;
        this.clock = clock;
        this.out = out;
    }

    void graph(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        List<Path> gateFiles = Request.paths(request, "gateFiles");
        Path output = Request.path(request, "output");
        request.end();

        RepositoryPaths paths = new RepositoryPaths(layout);
        GitRepository git = GitRepository.open(layout.repoRoot());
        // Before the classes are read, so that an edit during the scan is noticed later.
        SortedMap<String, FileContent> sourceFiles = SourcesDigest.files(layout);
        WorkingTree tree = WorkingTree.capture(git, null, sourceFiles, path -> false, paths.files(gateFiles));
        DependencyGraph graph = GraphBuilder.build(layout, tree.dirty() ? null : tree.headCommit(),
                ServiceLoader.load(GraphContributor.class).stream().map(ServiceLoader.Provider::get).toList(),
                sourcesDigest(sourceFiles));
        GraphJson.writeFile(output, graph);
        out.accept("Graph: " + Summary.number(graph.classes().size(), "class") + ", "
                + Summary.number(graph.edges().size(), "edge") + ", "
                + Summary.number(count(graph.tests()), "possible test class"));
    }

    void plan(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        String mode = request.string("mode");
        boolean forceFull = request.bool("forceFull");
        String baseRef = request.nullableString("baseRef");
        Path headGraph = Request.path(request, "headGraph");
        BaselineFiles baselineFiles = BaselineFiles.parse(request.take("baseline"));
        List<Path> otherGateFiles = Request.paths(request, "otherGateFiles");
        SortedMap<String, String> toolchain = request.stringMap("toolchain");
        SortedMap<String, TestTaskSetup> testTasks = testTasks(request, layout);
        SortedMap<String, List<Path>> testClasspath = testClasspath(request.takeOptional("testClasspath"), layout);
        StrictObject policy = request.object("policy");
        RecordingPolicy.bind(policy, toolchain);
        List<String> alwaysFullRun = policy.strings("alwaysFullRun");
        List<String> disabledRules = policy.strings("disabledRules");
        List<String> ignored = policy.strings("ignored");
        boolean escalateOnBoot = policy.bool("escalateOnBootSetTouch");
        BodyChanges bodyChanges = BodyChanges.of(policy.string("bodyChanges"));
        boolean enforceAppendOnly = policy.bool("enforceAppendOnlyTestEdits");
        SortedSet<String> canaries = policy.set("canaries");
        SortedMap<String, List<String>> sourceReadingTests = new TreeMap<>();
        policy.setMap("sourceReadingTests").forEach((test, globs) -> sourceReadingTests.put(test,
                List.copyOf(globs)));
        policy.end();
        Path killSwitchFile = Request.path(request, "killSwitch");
        Path auditLog = Request.path(request, "auditLog");
        Path output = Request.path(request, "output");
        request.end();
        if (!MODES.contains(mode)) {
            throw new JsonException("Unknown mode '" + mode + "'");
        }
        requireGlobs("policy.ignored", ignored);
        requireGlobs("policy.alwaysFullRun", alwaysFullRun);
        sourceReadingTests.values().forEach(globs -> requireGlobs("policy.sourceReadingTests", globs));

        RepositoryPaths paths = new RepositoryPaths(layout);
        GitRepository git = GitRepository.open(layout.repoRoot());
        Snapshot headGraphFile = Snapshot.read(headGraph);
        DependencyGraph head = GraphJson.read(headGraphFile.reader());
        BaselineFiles.Loaded baseline = baselineFiles.load(seal, git, toolchain);
        Predicate<String> switchFiles = paths.files(List.of(killSwitchFile, auditLog)).or(paths.files(otherGateFiles));
        Predicate<String> gateFiles = switchFiles.or(paths.files(baselineFiles.paths()));
        // The plan names these files, so the verification finds an edit that comes after this line.
        SortedMap<String, FileContent> sourceFiles = SourcesDigest.files(layout);
        requireCurrent(head, sourceFiles);
        SortedMap<String, String> recorded = baseline.coverage() == null ? new TreeMap<>()
                : withoutFiles(baseline.coverage().sourceFiles(), switchFiles);
        WorkingTree found = WorkingTree.capture(git, baseline.commit(), sourceFiles, recorded.keySet(), switchFiles,
                gateFiles);
        // Once, before any rule looks at a change: what Git reports and what the source directories show.
        WorkingTree tree = baseline.coverage() == null ? found : found.comparedWith(
                recorded, seal::fileDigest, path -> Files.notExists(layout.repoRoot().resolve(path),
                        LinkOption.NOFOLLOW_LINKS), () -> git.checkoutEndings(baseline.commit()));
        SortedMap<String, String> weakened = enforceAppendOnly && baseline.coverage() != null
                ? TestEdits.weakened(layout.repoRoot(), git, baseline.commit(), tree.changes(),
                        baseline.graph(), head, paths.relative(layout.testSourceDirs()))
                : new TreeMap<>();
        KillSwitch killSwitch = new KillSwitch(killSwitchFile, clock);
        Selection selection;
        try (LibraryAnnotations libraries = new LibraryAnnotations(testClasspath)) {
            selection = ImpactSelector.select(new SelectionInput(baseline.recorded(), baseline.recordedGraph(), head,
                    baseline.problems(), testTasks, baseline.commit(), tree, weakened, enforceAppendOnly,
                    new SelectionPolicy(
                            PolicyRules.load(paths.project(), layout.adapters(), disabledRules, alwaysFullRun), ignored,
                            escalateOnBoot, bodyChanges, canaries, sourceReadingTests, gateFiles),
                    killSwitch.active() ? killSwitch.describe() : null, forceFull, mode.equals("shadow"), libraries));
        }
        new SelectionDocument(selection, UUID.randomUUID().toString(), mode, baseRef, headGraphFile.sha256(),
                baseline.coverageSha256(), baseline.graphSha256(), enforceAppendOnly, bodyChanges, toolchain,
                tree.digests(), paths.project(), tree.sourceFilesDigest(seal::fileDigest),
                tree.localFileDigests(seal::fileDigest), seal.policy()).write(output);
        Summary.print(selection, Summary.known(selection, head, baseline.recorded()), output, out);
    }

    private static SortedMap<String, String> withoutFiles(SortedMap<String, String> files, Predicate<String> left) {
        SortedMap<String, String> rest = new TreeMap<>(files);
        rest.keySet().removeIf(left);
        return rest;
    }

    private static void requireGlobs(String option, Collection<String> globs) {
        for (String glob : globs) {
            try {
                Glob.of(glob);
            } catch (IllegalArgumentException e) {
                throw new ConfigurationException(option, e.getMessage());
            }
        }
    }

    private static SortedMap<String, TestTaskSetup> testTasks(StrictObject request, ProjectLayout layout) {
        SortedMap<String, TestTaskSetup> testTasks = request.map("testTasks", TestTaskSetup::parse);
        if (!testTasks.keySet().equals(layout.testClassDirs().keySet())) {
            throw new JsonException("'testTasks' has " + testTasks.keySet() + ", but the project has "
                    + layout.testClassDirs().keySet());
        }
        return testTasks;
    }

    /**
     * The files that the tests of each task run with. A build that does not send them gets a selection that knows
     * nothing about the libraries.
     *
     * @param value test task path to the absolute paths of its runtime class path in order, or {@code null}
     */
    private static SortedMap<String, List<Path>> testClasspath(Object value, ProjectLayout layout) {
        if (value == null) {
            return new TreeMap<>();
        }
        SortedMap<String, List<Path>> ofTasks = new TreeMap<>();
        CanonicalJson.object(value, "testClasspath")
                .forEach((task, files) -> ofTasks.put(task, Request.paths(files, "testClasspath")));
        if (!ofTasks.keySet().equals(layout.testClassDirs().keySet())) {
            throw new JsonException("'testClasspath' has " + ofTasks.keySet() + ", but the project has "
                    + layout.testClassDirs().keySet());
        }
        return ofTasks;
    }

    private static SortedMap<String, String> markers(SortedMap<String, Path> executions) throws IOException {
        SortedMap<String, String> markers = new TreeMap<>();
        for (var entry : executions.entrySet()) {
            if (Files.exists(entry.getValue())) {
                markers.put(entry.getKey(), Files.readString(entry.getValue()).strip());
            }
        }
        return markers;
    }

    /** The test owners file of every task that has a report directory. */
    private static SortedMap<String, Path> testOwners(StrictObject request, SortedMap<String, Path> junitXml) {
        SortedMap<String, Path> testOwners = Request.pathMap(request, "testOwners");
        if (!testOwners.keySet().equals(junitXml.keySet())) {
            throw new IllegalArgumentException("testOwners must name the test tasks of junitXml: "
                    + junitXml.keySet() + ", not " + testOwners.keySet());
        }
        return testOwners;
    }

    /** The classes behind the graph must come from the sources on disk. */
    private static void requireCurrent(DependencyGraph head, SortedMap<String, FileContent> sourceFiles) {
        if (!sourcesDigest(sourceFiles).equals(head.sourcesDigest())) {
            throw new IllegalStateException("The sources changed after the graph was built. Compile and build the "
                    + "graph again.");
        }
    }

    /**
     * The digest of the sources in a graph that the build writes. It is the digest of the bytes, without a key: this
     * graph is not committed, and the commands of one build must agree on it whatever key each of them has.
     */
    private static String sourcesDigest(SortedMap<String, FileContent> sourceFiles) {
        return SourcesDigest.of(SourcesDigest.digests(sourceFiles, UnaryOperator.identity()));
    }

    void merge(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        List<Path> gateFiles = Request.paths(request, "gateFiles");
        Path shards = Request.path(request, "shards");
        SortedMap<String, Path> junitXml = Request.pathMap(request, "junitXml");
        SortedMap<String, Path> testOwners = testOwners(request, junitXml);
        String recordingId = request.string("recordingId");
        SortedMap<String, Path> executions = Request.pathMap(request, "executions");
        SortedMap<String, TestTaskSetup> testTasks = testTasks(request, layout);
        SortedMap<String, String> toolchain = RecordingPolicy.toolchain(request);
        PartRequest part = request.has("part") ? PartRequest.parse(request.take("part")) : null;
        SortedMap<String, SortedSet<String>> candidates = candidates(request, testTasks);
        Path outputCoverage = Request.path(request, "outputCoverage");
        BaselineOutputs outputs = part == null ? BaselineOutputs.parse(request, outputCoverage) : null;
        request.end();
        // Nobody asks for the results of a task that is missing in one of them.
        requireTasks("junitXml", junitXml.keySet(), testTasks.keySet());
        requireTasks("executions", executions.keySet(), testTasks.keySet());

        SortedMap<String, String> markers = markers(executions);
        requireKind(part, recordingId, markers);
        Checkout checkout = checkout(layout, headGraph, gateFiles, part == null ? "A baseline" : "A part");
        DependencyGraph head = checkout.graph();
        SortedMap<String, SortedSet<String>> lists = TestList.of(head, testTasks);
        requireCandidates(candidates, lists);
        if (part != null) {
            requirePart(part.tests().problems(lists));
        }
        SortedMap<String, String> finished = new TreeMap<>(markers);
        finished.values().removeIf(id -> !id.equals(recordingId));
        Recorded recorded = recorded(checkout);
        CoverageMerger.Merged merged;
        try {
            merged = CoverageMerger.merge(layout, head, shards, junitXml, testOwners, recordingId, testTasks,
                    tasksWith(candidates), finished.keySet(), checkout.commitSha(), toolchain,
                    part == null ? null : part.tests());
        } catch (CoverageException e) {
            throw new GateFailedException(e.problems());
        }
        CoverageBaseline coverage = merged.coverage().withSourceFiles(recorded.files());
        if (part == null) {
            writeBaseline(checkout, recorded, coverage, headGraph, outputs);
            return;
        }
        CoverageJson.writeFile(outputCoverage, coverage);
        // Last: without it the coverage of a part is nothing.
        new PartReceipt(part.recordingId(), recordingId, checkout.commitSha(), GraphJson.digest(recorded.graph()),
                toolchain, digests(candidates), part.tests(), merged.testsFound(),
                Digests.sha256(CoverageJson.write(coverage))).write(part.output(), seal);
        out.accept("Part: " + Summary.number(coverage.inventory().values().stream().mapToInt(SortedMap::size).sum(),
                "test class") + " at " + coverage.commitSha());
        warnAboutLineEndings(checkout.sourceFiles(), recorded.checkedOut());
        printClassesWithoutTests(coverage, head, lists.entrySet().stream()
                .flatMap(tests -> tests.getValue().stream().filter(test -> part.tests().has(tests.getKey(), test))));
    }

    /**
     * What the tests left says itself whether it is a part. A request that does not know it would make a baseline of
     * the part, in which the tests of the other parts are missing.
     */
    private static void requireKind(PartRequest part, String recordingId, SortedMap<String, String> markers) {
        Stream.concat(Stream.of(recordingId), markers.values().stream())
                .filter(id -> PartReceipt.isAttempt(id) != (part != null)).findFirst().ifPresent(id -> {
                    throw new GateFailedException(List.of("The recording " + id + (part != null
                            ? " is a complete one, and no part."
                            : " is one part of a split recording, and no baseline. testGateMergeParts makes one of "
                                    + "all parts.")));
                });
    }

    private static void requireTasks(String member, Set<String> tasks, Set<String> expected) {
        if (!tasks.equals(expected)) {
            throw new JsonException("'" + member + "' has " + tasks + ", but the project has " + expected);
        }
    }

    /** A task that looked at no class file may be without results, so the graph must not know a test in it. */
    private static void requireCandidates(SortedMap<String, SortedSet<String>> candidates,
            SortedMap<String, SortedSet<String>> lists) {
        lists.forEach((task, tests) -> {
            if (!tests.isEmpty() && candidates.get(task).isEmpty()) {
                throw new JsonException("'candidates' has no class file of " + task + ", but the graph has "
                        + Summary.some(List.copyOf(tests)) + " there");
            }
        });
    }

    /** What a {@code merge} of one part of a split recording has in addition. */
    private record PartRequest(String recordingId, Assignment tests, Path output) {

        static PartRequest parse(Object value) {
            StrictObject in = new StrictObject(value, "part");
            PartRequest part = new PartRequest(in.string("recordingId"), Assignment.parse(in.take("tests"), "tests"),
                    Request.path(in, "output"));
            in.end();
            return part;
        }
    }

    private record BaselineOutputs(Path coverage, Path graph, Path receipt) {

        static BaselineOutputs parse(StrictObject request, Path coverage) {
            return new BaselineOutputs(coverage, Request.path(request, "outputGraph"),
                    Request.path(request, "outputReceipt"));
        }
    }

    /** The class files that each test task looks at, as the build saw them before any test. */
    private static SortedMap<String, SortedSet<String>> candidates(StrictObject request,
            SortedMap<String, TestTaskSetup> testTasks) {
        SortedMap<String, SortedSet<String>> candidates = request.map("candidates", StrictObject::distinct);
        requireTasks("candidates", candidates.keySet(), testTasks.keySet());
        return candidates;
    }

    private static SortedMap<String, String> digests(SortedMap<String, SortedSet<String>> candidates) {
        SortedMap<String, String> digests = new TreeMap<>();
        candidates.forEach((task, files) -> digests.put(task, Digests.sha256(CanonicalJson.write(files))));
        return digests;
    }

    private static void requirePart(List<String> problems) {
        if (!problems.isEmpty()) {
            throw new ConfigurationException("testGatePart", String.join(". ", problems) + ".");
        }
    }

    /** Writes what a split recording has to run. */
    void listTests(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        List<Path> gateFiles = Request.paths(request, "gateFiles");
        SortedMap<String, TestTaskSetup> testTasks = testTasks(request, layout);
        Path output = Request.path(request, "output");
        request.end();

        Checkout checkout = checkout(layout, headGraph, gateFiles, "The list of the tests");
        TestList list = new TestList(UUID.randomUUID().toString(), checkout.commitSha(),
                TestList.of(checkout.graph(), testTasks));
        list.write(output);
        out.accept("Tests: " + Summary.number(count(list.tests()), "possible test class") + " at " + list.commitSha());
    }

    /**
     * Reads the part file, once, before the tests of the part run. What it says goes to the build, which keeps it: for
     * each test task whether the part has all of it, the classes that it has, and the others of the list.
     */
    void startPart(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        List<Path> gateFiles = Request.paths(request, "gateFiles");
        SortedMap<String, TestTaskSetup> testTasks = testTasks(request, layout);
        Path partFile = Request.path(request, "part");
        Path output = Request.path(request, "output");
        request.end();

        String recordingId;
        Assignment part;
        try {
            StrictObject in = new StrictObject(Snapshot.read(partFile).json(), "the part file");
            in.schemaVersion(Request.SCHEMA_VERSION);
            recordingId = in.string("recordingId");
            part = Assignment.parse(in.take("tests"), "tests");
            in.end();
        } catch (IOException | JsonException e) {
            throw new ConfigurationException("testGatePart", partFile + " cannot be used: " + e.getMessage());
        }
        // Before the tests: the result of a dirty working tree would be refused after them.
        Checkout checkout = checkout(layout, headGraph, gateFiles, "A part");
        SortedMap<String, SortedSet<String>> lists = TestList.of(checkout.graph(), testTasks);
        requirePart(part.problems(lists));
        SortedMap<String, Object> tasks = new TreeMap<>();
        lists.forEach((task, tests) -> {
            SortedSet<String> given = part.classes().getOrDefault(task, new TreeSet<>());
            SortedSet<String> others = new TreeSet<>(tests);
            others.removeAll(given);
            boolean all = part.whole().contains(task);
            tasks.put(task, Map.of("all", all, "given", given, "others", all ? List.of() : others));
        });
        CanonicalJson.writeFile(output, new TreeMap<>(Map.of("recordingId", recordingId, "tests", tasks)));
    }

    /** Makes a baseline from all parts of a split recording. No test runs for it. */
    void mergeParts(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        List<Path> gateFiles = Request.paths(request, "gateFiles");
        Path testsFile = Request.path(request, "tests");
        Path parts = Request.path(request, "parts");
        SortedMap<String, TestTaskSetup> testTasks = testTasks(request, layout);
        SortedMap<String, SortedSet<String>> candidates = candidates(request, testTasks);
        SortedMap<String, String> failWithoutTests = request.stringMap("failWithoutTests");
        SortedMap<String, String> toolchain = RecordingPolicy.toolchain(request);
        BaselineOutputs outputs = BaselineOutputs.parse(request, Request.path(request, "outputCoverage"));
        request.end();
        if (!Parts.SETTINGS.containsAll(failWithoutTests.values())) {
            throw new JsonException("'failWithoutTests' has " + failWithoutTests.values() + ", expected only "
                    + new TreeSet<>(Parts.SETTINGS));
        }

        Checkout checkout = checkout(layout, headGraph, gateFiles, "A baseline");
        SortedMap<String, SortedSet<String>> lists = TestList.of(checkout.graph(), testTasks);
        requireCandidates(candidates, lists);
        TestList list;
        try {
            list = TestList.read(testsFile);
        } catch (IOException | JsonException e) {
            throw new GateFailedException(List.of("The list of the tests " + testsFile + " cannot be used: "
                    + e.getMessage()));
        }
        Recorded recorded = recorded(checkout);
        CoverageBaseline coverage = new Parts(seal, list, new Parts.Here(checkout.commitSha(),
                GraphJson.digest(recorded.graph()), toolchain, testTasks, digests(candidates), recorded.files(),
                lists, tasksWith(candidates), failWithoutTests)).unite(parts);
        writeBaseline(checkout, recorded, coverage, headGraph, outputs);
    }

    private static SortedSet<String> tasksWith(SortedMap<String, SortedSet<String>> candidates) {
        SortedSet<String> tasks = new TreeSet<>(candidates.keySet());
        tasks.removeIf(task -> candidates.get(task).isEmpty());
        return tasks;
    }

    /** A clean working tree at the commit of the graph. */
    private record Checkout(GitRepository git, String commitSha, DependencyGraph graph,
            SortedMap<String, FileContent> sourceFiles) {
    }

    /** @param what the result that needs this, for the message */
    private static Checkout checkout(ProjectLayout layout, Path headGraph, List<Path> gateFiles, String what)
            throws IOException {
        RepositoryPaths paths = new RepositoryPaths(layout);
        GitRepository git = GitRepository.open(layout.repoRoot());
        SortedMap<String, FileContent> sourceFiles = SourcesDigest.files(layout);
        WorkingTree tree = WorkingTree.capture(git, null, sourceFiles, path -> false, paths.files(gateFiles));
        DependencyGraph head = GraphJson.readFile(headGraph);
        if (tree.dirty() || !tree.headCommit().equals(head.commitSha())) {
            throw new GateFailedException(List.of(what + " needs a clean working tree at one commit. HEAD is "
                    + tree.headCommit() + (tree.dirty() ? " with uncommitted changes" : "") + ", and the graph is from "
                    + (head.commitSha() == null ? "a dirty working tree" : head.commitSha()) + "."));
        }
        requireCurrent(head, sourceFiles);
        return new Checkout(git, tree.headCommit(), head, sourceFiles);
    }

    /**
     * What a baseline of a checkout has of the files in it.
     *
     * @param files      path to the content as {@code FileContent.recorded} names it
     * @param graph      the graph of the checkout, which names the sources by a digest of {@code files}
     * @param checkedOut path to the line ending with which a checkout writes the file here
     */
    private record Recorded(SortedMap<String, String> files, DependencyGraph graph,
            Map<String, LineEnding> checkedOut) {
    }

    private Recorded recorded(Checkout checkout) throws IOException {
        // A later checkout on another system writes the same text with the other line ending. That is no change
        // only for a file that has the ending with which a checkout writes it here.
        Map<String, LineEnding> checkedOut = checkout.git().checkoutEndings(checkout.commitSha());
        SortedMap<String, String> files = new TreeMap<>();
        checkout.sourceFiles().forEach((path, content) -> files.put(path, content.recorded(
                content.ending() != null && content.ending() == checkedOut.get(path), seal::fileDigest)));
        // The graph of the build names the sources by a digest of their bytes. The baseline is committed, and
        // such a digest confirms a guess of a file that Git ignores, so its graph names what the coverage has.
        return new Recorded(files, checkout.graph().withSourcesDigest(SourcesDigest.of(files)), checkedOut);
    }

    private void writeBaseline(Checkout checkout, Recorded recorded, CoverageBaseline coverage, Path headGraph,
            BaselineOutputs outputs) throws IOException {
        if (coverage.inventory().values().stream().allMatch(SortedMap::isEmpty)) {
            throw new GateFailedException(List.of("The recording has no tests."));
        }
        // Not next to the baseline: another project of the build may just look whether the working tree is clean.
        Path newCoverage = headGraph.resolveSibling("new-coverage.json");
        Path newGraph = headGraph.resolveSibling("new-graph.json");
        Path newReceipt = headGraph.resolveSibling("new-receipt.json");
        BaselineReceipt receipt;
        try {
            CoverageJson.writeFile(newCoverage, coverage);
            String graphDigest = GraphJson.writeAndDigest(newGraph, recorded.graph());
            // Of what was written, and not of what is in the files by now.
            receipt = BaselineReceipt.of(coverage, Digests.sha256(CoverageJson.write(coverage)), graphDigest);
            receipt.write(newReceipt, seal);
            // The receipt is last: until then, an old receipt does not match the new files.
            SequencedMap<Path, Path> contents = new LinkedHashMap<>();
            contents.put(outputs.coverage(), newCoverage);
            contents.put(outputs.graph(), newGraph);
            contents.put(outputs.receipt(), newReceipt);
            Replacement.replaceAll(contents);
        } finally {
            for (Path file : List.of(newCoverage, newGraph, newReceipt)) {
                Files.deleteIfExists(file);
            }
        }
        out.accept("Baseline: " + Summary.number(receipt.testClasses(), "test class") + " at " + coverage.commitSha());
        warnAboutLineEndings(checkout.sourceFiles(), recorded.checkedOut());
        printClassesWithoutTests(coverage, checkout.graph(),
                checkout.graph().tests().values().stream().flatMap(SortedSet::stream));
    }

    private void printClassesWithoutTests(CoverageBaseline coverage, DependencyGraph head, Stream<String> classes) {
        List<String> withoutTests = classes.distinct().sorted().filter(test -> !coverage.inventory().values().stream()
                .anyMatch(tests -> tests.containsKey(test))).toList();
        printWithoutTests(withoutTests.stream().filter(head.undecidedTests()::contains).toList(),
                "class that depends on a library and may be a test",
                "classes that depend on a library and may be tests");
        printWithoutTests(withoutTests.stream().filter(test -> !head.undecidedTests().contains(test)).toList(),
                "test class, for example because its tags are excluded",
                "test classes, for example because their tags are excluded");
    }

    /**
     * Git calls such a file unchanged, so nobody notices it here. It becomes a changed file as soon as Git writes it
     * again, and in every other checkout. Files that Git ignores or does not convert in a known way have no entry.
     */
    private void warnAboutLineEndings(SortedMap<String, FileContent> sourceFiles, Map<String, LineEnding> checkedOut) {
        List<String> others = sourceFiles.entrySet().stream().filter(file -> checkedOut.containsKey(file.getKey())
                && file.getValue().ending() != checkedOut.get(file.getKey())).map(Map.Entry::getKey).toList();
        if (!others.isEmpty()) {
            out.accept("Warning: " + Summary.number(others.size(), "tracked file") + " of the source directories "
                    + (others.size() == 1 ? "does" : "do") + " not have the line endings that a checkout writes here: "
                    + Summary.some(others) + ". Git reports no change, but a plan in another checkout can see a "
                    + "changed file. Delete such a file, restore it with git checkout, and record again.");
        }
    }

    private void printWithoutTests(List<String> classes, String one, String many) {
        if (classes.size() == 1) {
            out.accept("No tests ran in 1 " + one + ". The gate does not expect it until it changes: "
                    + classes.getFirst());
        } else if (!classes.isEmpty()) {
            out.accept("No tests ran in " + classes.size() + " " + many + ". The gate does not expect them until they "
                    + "change: " + String.join(", ", classes));
        }
    }

    void verify(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path selectionFile = Request.path(request, "selection");
        Path headGraph = Request.path(request, "headGraph");
        Path baselineGraph = Request.nullablePath(request, "baselineGraph");
        Path baselineCoverage = Request.nullablePath(request, "baselineCoverage");
        SortedMap<String, Path> junitXml = Request.pathMap(request, "junitXml");
        SortedMap<String, Path> testOwners = testOwners(request, junitXml);
        SortedMap<String, Path> executions = Request.pathMap(request, "executions");
        SortedMap<String, String> toolchain = RecordingPolicy.toolchain(request);
        Path killSwitchFile = Request.path(request, "killSwitch");
        Path auditLog = Request.path(request, "auditLog");
        List<Path> otherGateFiles = Request.paths(request, "otherGateFiles");
        boolean tripOnMissedFailure = request.bool("tripOnMissedFailure");
        SortedSet<String> infrastructureFailures = request.set("infrastructureFailures");
        Path output = Request.path(request, "output");
        request.end();

        RepositoryPaths paths = new RepositoryPaths(layout);
        // Each file is read once: the receipt is about the plan that was verified, also if another one replaces the
        // file meanwhile.
        Snapshot planFile = Snapshot.read(selectionFile);
        SelectionDocument plan = SelectionDocument.parse(planFile);
        Snapshot headGraphFile = Snapshot.read(headGraph);
        DependencyGraph base = null;
        if (plan.baselineGraphSha256() != null && baselineGraph != null && Files.exists(baselineGraph)) {
            Snapshot graphFile = Snapshot.read(baselineGraph).withUnixLineEndings();
            if (plan.baselineGraphSha256().equals(graphFile.sha256())) {
                base = GraphJson.read(graphFile.reader());
            }
        }
        CoverageBaseline coverage = null;
        String coverageSha256 = null;
        if (plan.baselineCoverageSha256() != null && baselineCoverage != null && Files.exists(baselineCoverage)) {
            Snapshot coverageFile = Snapshot.read(baselineCoverage).withUnixLineEndings();
            coverageSha256 = coverageFile.sha256();
            if (plan.baselineCoverageSha256().equals(coverageSha256)) {
                coverage = CoverageJson.parse(coverageFile.text(), baselineCoverage.toString());
            }
        }
        SortedMap<String, String> markers = markers(executions);
        SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
        List<String> ownerProblems = new ArrayList<>();
        for (var entry : junitXml.entrySet()) {
            String task = entry.getKey();
            try {
                SortedMap<String, TestCounts> found = TestOwners.results(task, entry.getValue(), testOwners.get(task),
                        markers.get(task));
                if (!found.isEmpty()) {
                    reports.put(task, found);
                }
            } catch (TestOwnersException e) {
                e.problems().forEach(problem -> ownerProblems.add("TEST_OWNERS: " + problem));
            }
        }
        if (!ownerProblems.isEmpty()) {
            // Nothing says which class ran what, so there is nothing to compare, and no receipt.
            throw new GateFailedException(ownerProblems);
        }
        KillSwitch killSwitch = new KillSwitch(killSwitchFile, clock);
        Predicate<String> switchFiles = paths.files(List.of(killSwitchFile, auditLog)).or(paths.files(otherGateFiles));
        WorkingTree tree = WorkingTree.capture(GitRepository.open(layout.repoRoot()),
                plan.selection().baseCommit(), SourcesDigest.files(layout), switchFiles, path -> false);
        RunInput input = new RunInput(plan, paths.project(), tree, tree.sourceFilesDigest(seal::fileDigest),
                tree.localFileDigests(seal::fileDigest), seal.policy(), GraphJson.read(headGraphFile.reader()),
                headGraphFile.sha256(), base, coverage, coverageSha256, toolchain, markers, reports,
                infrastructureFailures, killSwitch.active());
        RunVerifier.Result result = RunVerifier.verify(input);
        if (tripOnMissedFailure && !result.missedFailures().isEmpty()) {
            killSwitch.trip(plan.selection(), result.missedFailures());
        }
        RunReceipt.write(output, seal, input, result, planFile.sha256());
        result.notices().forEach(notice -> out.accept("Note: " + notice));
        // With any other problem the run says nothing about the selection.
        boolean shadow = plan.mode().equals("shadow")
                && result.problems().stream().allMatch(problem -> ABOUT_FAILURES.contains(problem.code()));
        String check = shadow ? Summary.shadow(plan.selection(), failed(reports)) : null;
        if (!result.passed()) {
            if (check != null) {
                out.accept(check);
            }
            throw new GateFailedException(result.problems().stream()
                    .map(problem -> problem.code() + ": " + problem.message()).toList());
        }
        int executed = reports.values().stream().mapToInt(SortedMap::size).sum();
        out.accept("PASSED: " + Summary.number(executed, "test class") + " ran as planned ("
                + plan.selection().decision() + ")");
        if (check != null) {
            out.accept(check);
        }
    }

    private static SortedMap<String, SortedSet<String>> failed(
            SortedMap<String, SortedMap<String, TestCounts>> reports) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        reports.forEach((task, tests) -> tests.forEach((test, counts) -> {
            if (counts.failed() > 0) {
                result.computeIfAbsent(task, key -> new TreeSet<>()).add(test);
            }
        }));
        return result;
    }

    void checkReceipt(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path receipt = Request.path(request, "receipt");
        Path selection = Request.path(request, "selection");
        boolean requireSealed = request.bool("requireSealed");
        Object head = request.takeOptional("head");
        Object allowDirty = request.takeOptional("allowDirty");
        SortedSet<String> modes = request.set("modes");
        request.end();
        if (modes.isEmpty() || !MODES.containsAll(modes)) {
            throw new ConfigurationException("modes", "The accepted modes are " + modes + ". Give at least one of "
                    + new TreeSet<>(MODES) + ".");
        }
        String expectedHead = head == null ? GitRepository.open(layout.repoRoot()).head()
                : CanonicalJson.string(head, "head");
        ReceiptCheck.Result result = ReceiptCheck.check(new ReceiptCheck.Expectation(receipt, selection, requireSealed,
                expectedHead, allowDirty != null && CanonicalJson.bool(allowDirty, "allowDirty"), modes,
                new RepositoryPaths(layout).project()), seal);
        if (!result.accepted()) {
            throw new GateFailedException(result.problems().stream()
                    .map(problem -> problem.code() + ": " + problem.message()).toList());
        }
        out.accept("Receipt accepted: " + result.summary());
        result.notes().forEach(note -> out.accept("Note: " + note));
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
        BaselineFiles.Loaded baseline = baselineFiles.load(seal, git, new TreeMap<>());
        baseline.problems().stream().filter(problem -> !problem.code().equals("TOOLCHAIN_MISMATCH"))
                .map(Reason::message).forEach(message -> out.accept("Without recorded coverage: " + message));
        new Explanation(head, baseline).print(file, test, out);
    }

    void clearKillSwitch(StrictObject request) throws IOException {
        Path killSwitch = Request.path(request, "killSwitch");
        String reason = request.string("reason");
        Path auditLog = Request.path(request, "auditLog");
        request.end();
        out.accept(new KillSwitch(killSwitch, clock).clear(reason, auditLog)
                ? "The kill-switch is cleared." : "The kill-switch was not active.");
    }

    static int count(SortedMap<String, SortedSet<String>> tests) {
        return tests.values().stream().mapToInt(SortedSet::size).sum();
    }
}
