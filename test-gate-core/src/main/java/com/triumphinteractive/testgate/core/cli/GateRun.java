package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.receipt.GatePart;
import com.triumphinteractive.testgate.core.receipt.GatePlan;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.GitRepository;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One part of a gate run, in the checkout where its tests run. A part decides nothing: it shows that its checkout is
 * the one of the plan, and keeps what its tests did.
 */
final class GateRun {

    private final Seal seal;
    private final Consumer<String> out;

    GateRun(Seal seal, Consumer<String> out) {
        this.seal = seal;
        this.out = out;
    }

    /**
     * Files that the gate of this checkout writes. They are no difference to the plan.
     *
     * @param excluded  the kill-switch, the audit log, and the files of other projects
     * @param gateFiles these and the baseline, which do not make the working tree dirty
     */
    record OwnFiles(List<Path> excluded, List<Path> gateFiles) {

        static OwnFiles parse(StrictObject in, List<Path> gateFiles) {
            List<Path> excluded = new ArrayList<>(Request.paths(in, "otherGateFiles"));
            excluded.add(Request.path(in, "killSwitch"));
            excluded.add(Request.path(in, "auditLog"));
            return new OwnFiles(excluded, gateFiles);
        }
    }

    /** What {@code start-part} has in addition for a part of a gate run. */
    record Start(Path directory, String attemptId, SortedMap<String, String> candidates,
            SortedMap<String, String> toolchain, OwnFiles files) {

        static Start parse(StrictObject in, SortedMap<String, TestTaskSetup> testTasks, List<Path> gateFiles) {
            Start start = new Start(Request.path(in, "directory"), in.string("attemptId"),
                    Commands.digests(Commands.candidates(in, testTasks)), RecordingPolicy.toolchain(in),
                    OwnFiles.parse(in, gateFiles));
            in.end();
            return start;
        }
    }

    /** Reads a plan that {@code plan} wrote for a run in parts. */
    static GatePlan plan(Snapshot file, Seal seal) {
        String problem;
        try {
            Map<String, Object> json = file.json();
            Optional<Seal.Problem> ofSeal = seal.check(json);
            if (ofSeal.isEmpty()) {
                return GatePlan.parse(json);
            }
            problem = ofSeal.get().message();
        } catch (JsonException e) {
            problem = e.getMessage();
        }
        throw new GateFailedException(List.of("The plan " + file.file() + " cannot be used: " + problem + "."));
    }

    /** Why the kill-switch was active when the run was planned, or {@code null} if it was not. */
    static String killSwitchAt(Path directory, Seal seal) throws IOException {
        return plan(RunDirectory.of(directory).read(RunDirectory.PLAN), seal).plan().selection().escalations().stream()
                .filter(reason -> reason.code().equals("KILLSWITCH_ACTIVE")).map(Reason::message).findFirst()
                .orElse(null);
    }

    /** The checkout that gives the verdict must come to the plan of the run by itself. */
    static void requireSamePlan(GatePlan started, SelectionDocument now, SortedMap<String, TestTaskSetup> testTasks,
            SortedMap<String, String> candidates) {
        List<String> problems = new ArrayList<>(setupDifferences(started, testTasks, candidates));
        List<String> differences = started.plan().differences(now);
        if (!differences.isEmpty()) {
            problems.add("The plan of the run is not the one that this checkout makes now: "
                    + String.join("; ", differences) + ". Give the last step the properties, the commit, and the "
                    + "baseline that testGateStartParts had.");
        }
        if (!problems.isEmpty()) {
            throw new GateFailedException(problems);
        }
    }

    private static List<String> setupDifferences(GatePlan plan, SortedMap<String, TestTaskSetup> testTasks,
            SortedMap<String, String> candidates) {
        if (!plan.testTasks().keySet().equals(testTasks.keySet())) {
            return List.of("The test tasks that take part are " + testTasks.keySet() + " here, and "
                    + plan.testTasks().keySet() + " in the plan.");
        }
        List<String> problems = new ArrayList<>();
        plan.testTasks().forEach((task, setup) -> {
            if (!setup.equals(testTasks.get(task))) {
                problems.add("The setup of " + task + " is not the one of the plan: "
                        + String.join("; ", setup.differences(testTasks.get(task))) + ".");
            } else if (!plan.candidates().get(task).equals(candidates.get(task))) {
                problems.add(task + " looks at other class files than in the plan.");
            }
        });
        return problems;
    }

    /**
     * What this checkout has otherwise than the plan. It is compared with its commit only: the clone of a part need not
     * have the baseline, nor the commit of it.
     */
    private List<String> checkoutDifferences(SelectionDocument plan, ProjectLayout layout, Path headGraph,
            OwnFiles files, SortedMap<String, String> toolchain) throws IOException {
        RepositoryPaths paths = new RepositoryPaths(layout);
        Predicate<String> gateFiles = paths.files(files.gateFiles());
        WorkingTree tree = WorkingTree.capture(GitRepository.open(layout.repoRoot()), null, SourcesDigest.files(layout),
                paths.files(files.excluded()), gateFiles);
        List<String> problems = new ArrayList<>();
        if (!paths.project().equals(plan.project())) {
            problems.add("The plan is for " + SelectionDocument.describeProject(plan.project()) + ", and this build is "
                    + "for " + SelectionDocument.describeProject(paths.project()) + ".");
        }
        if (!tree.headCommit().equals(plan.selection().headCommit())) {
            problems.add("The plan is for the commit " + plan.selection().headCommit() + ", and HEAD is "
                    + tree.headCommit() + ".");
        } else if (tree.dirty()) {
            problems.add("The working tree is not clean: " + Summary.some(tree.digests().keySet().stream()
                    .filter(gateFiles.negate()).toList()) + ". If this is the directory of the run, put it outside of "
                    + "the repository, or let Git ignore it.");
        }
        if (problems.isEmpty()) {
            SortedMap<String, String> local = tree.localFileDigests(seal::fileDigest);
            SortedSet<String> others = new TreeSet<>(local.keySet());
            others.addAll(plan.localFiles().keySet());
            others.removeIf(path -> local.containsKey(path) && local.get(path).equals(plan.localFiles().get(path)));
            if (!others.isEmpty()) {
                problems.add("These files are not in the commit, and not the same as where the plan was made: "
                        + Summary.some(List.copyOf(others)) + ".");
            } else if (!tree.sourceFilesDigest(seal::fileDigest).equals(plan.sourceFilesSha256())) {
                problems.add("The files of the source directories have other bytes than where the plan was made, "
                        + "although the commit is the same. Mostly these are other line endings.");
            } else if (!Snapshot.read(headGraph).sha256().equals(plan.headGraphSha256())) {
                problems.add("The graph is not the one of the plan, although the sources are the same: the classes or "
                        + "other files of the project are others here.");
            }
        }
        if (!toolchain.equals(plan.toolchain())) {
            problems.add("The toolchain is not the one of the plan: "
                    + BaselineFiles.differences(plan.toolchain(), toolchain) + ".");
        }
        return problems;
    }

    /**
     * Checks everything that can be known before the tests, and leaves the file of a started try.
     *
     * @return what each test task gets, for the build
     */
    Map<String, Object> start(ProjectLayout layout, Path headGraph, SortedMap<String, TestTaskSetup> testTasks,
            Start run, Commands.PartFile file) throws IOException {
        RunDirectory directory = RunDirectory.of(run.directory());
        RunDirectory.Content content = directory.content();
        if (!content.problems().isEmpty()) {
            throw new GateFailedException(content.problems());
        }
        Snapshot planFile = directory.read(RunDirectory.PLAN);
        GatePlan plan = plan(planFile, seal);
        if (!file.recordingId().equals(plan.recordingId())) {
            throw new ConfigurationException("testGatePart", "The part file is for " + file.recordingId() + ", and the "
                    + "run in " + run.directory() + " is " + plan.recordingId() + ".");
        }
        List<String> problems = checkoutDifferences(plan.plan(), layout, headGraph, run.files(), run.toolchain());
        problems.addAll(setupDifferences(plan, testTasks, run.candidates()));
        if (!problems.isEmpty()) {
            throw new GateFailedException(problems);
        }
        SortedMap<String, SortedSet<String>> lists = plan.tests();
        Commands.requirePart(file.tests().problems(lists, "The plan"));
        Assignment given = plan.full() ? file.tests() : classesOnly(file.tests(), lists);
        GatePart part = new GatePart(plan.recordingId(), run.attemptId(), planFile.sha256(), given, content.parts(),
                null);
        String name = GatePart.fileName(run.attemptId());
        directory.reserve(name);
        directory.publish(name, seal.seal(part.toJson()));
        // Once more: the end of the part has to replace this file, and a file system that cannot must say so now.
        directory.publish(name, seal.seal(part.toJson()));

        SortedMap<String, Object> tasks = new TreeMap<>();
        lists.forEach((task, tests) -> {
            boolean all = given.whole().contains(task);
            SortedSet<String> classes = given.classes().getOrDefault(task, new TreeSet<>());
            SortedSet<String> others = new TreeSet<>(tests);
            others.removeAll(classes);
            tasks.put(task, Map.of("all", all, "given", classes, "others", all ? List.of() : others));
        });
        return new TreeMap<>(Map.of("recordingId", plan.recordingId(), "tests", tasks, "exact", !plan.full()));
    }

    /** In a scoped run, all of a task is all of its selected classes. */
    private static Assignment classesOnly(Assignment tests, SortedMap<String, SortedSet<String>> lists) {
        SortedMap<String, SortedSet<String>> classes = new TreeMap<>(tests.classes());
        tests.whole().stream().filter(task -> !lists.get(task).isEmpty())
                .forEach(task -> classes.put(task, lists.get(task)));
        if (classes.isEmpty()) {
            throw new ConfigurationException("testGatePart", "The plan has no selected class in "
                    + String.join(", ", tests.whole()) + ", so this part has nothing to run.");
        }
        return new Assignment(classes, new TreeSet<>());
    }

    /** Checks the checkout and the results after the tests, and only then replaces the file of the started try. */
    void finish(StrictObject request) throws IOException {
        ProjectLayout layout = Request.project(request);
        Path headGraph = Request.path(request, "headGraph");
        OwnFiles files = OwnFiles.parse(request, Request.paths(request, "gateFiles"));
        SortedMap<String, String> toolchain = RecordingPolicy.toolchain(request);
        SortedMap<String, Path> junitXml = Request.pathMap(request, "junitXml");
        SortedMap<String, Path> testOwners = Commands.testOwners(request, junitXml);
        SortedMap<String, Path> executions = Request.pathMap(request, "executions");
        RunDirectory directory = RunDirectory.of(Request.path(request, "directory"));
        String attemptId = request.string("attemptId");
        Assignment tests = Assignment.parse(request.take("tests"), "tests");
        request.end();

        Snapshot planFile = directory.read(RunDirectory.PLAN);
        GatePlan plan = plan(planFile, seal);
        Commands.requireTasks("junitXml", junitXml.keySet(), plan.testTasks().keySet());
        Commands.requireTasks("executions", executions.keySet(), plan.testTasks().keySet());
        String name = GatePart.fileName(attemptId);
        GatePart started = started(directory, name);
        List<String> problems = new ArrayList<>();
        if (started.finished() || !started.attemptId().equals(attemptId) || !started.tests().equals(tests)) {
            problems.add(directory.file(name) + " is not the file that this build started.");
        }
        problems.addAll(checkoutDifferences(plan.plan(), layout, headGraph, files, toolchain));

        SortedMap<String, String> markers = Commands.markers(executions);
        markers.forEach((task, id) -> {
            if (!id.equals(attemptId)) {
                problems.add("STALE_EXECUTION: The results of " + task + " belong to another run.");
            }
        });
        SortedMap<String, SortedMap<String, TestCounts>> results = new TreeMap<>();
        SortedMap<String, SortedSet<String>> outside = new TreeMap<>();
        for (Map.Entry<String, TestOwners.Recorded> found
                : Commands.results(junitXml, testOwners, markers).entrySet()) {
            if (!found.getValue().counts().isEmpty()) {
                results.put(found.getKey(), found.getValue().counts());
            }
            if (!found.getValue().failedOutsideTests().isEmpty()) {
                outside.put(found.getKey(), found.getValue().failedOutsideTests());
            }
        }
        GatePart part = started.finish(new GatePart.Result(new TreeSet<>(markers.keySet()), results, outside));
        part.problems(plan, planFile.sha256())
                .forEach(what -> problems.add("The results cannot be used: " + what + "."));
        if (!problems.isEmpty()) {
            problems.add("This try stays unfinished: " + directory.file(name));
            throw new GateFailedException(problems);
        }
        directory.publish(name, seal.seal(part.toJson()));

        SortedMap<String, SortedSet<String>> failed = part.result().failed();
        String kept = "The results of this part are in " + directory.file(name) + ". They are no verdict: "
                + "testGateVerifyParts gives it when all parts are there.";
        if (failed.isEmpty()) {
            int classes = results.values().stream().mapToInt(SortedMap::size).sum();
            out.accept("Part: " + Summary.number(classes, "test class") + " ran without a failure. " + kept);
            return;
        }
        List<String> lines = new ArrayList<>();
        failed.forEach((task, classes) -> classes.forEach(test -> lines.add("TEST_FAILED: " + test + " failed in "
                + task + ".")));
        lines.add(kept + " Keep the file, also if you repeat the part.");
        throw new GateFailedException(lines);
    }

    private GatePart started(RunDirectory directory, String name) throws IOException {
        String problem;
        try {
            Map<String, Object> json = directory.read(name).json();
            Optional<Seal.Problem> ofSeal = seal.check(json);
            if (ofSeal.isEmpty()) {
                return GatePart.parse(json);
            }
            problem = ofSeal.get().message();
        } catch (JsonException e) {
            problem = e.getMessage();
        }
        throw new GateFailedException(List.of(directory.file(name) + " cannot be used: " + problem + "."));
    }
}
