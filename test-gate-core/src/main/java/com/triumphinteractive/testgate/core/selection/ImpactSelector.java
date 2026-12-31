package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.ReverseClosure;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.policy.Glob;
import com.triumphinteractive.testgate.core.policy.PolicyRule;
import com.triumphinteractive.testgate.core.policy.PolicyRules;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Decides which tests a change can affect, or that everything has to run. A pure function: it reads no files.
 *
 * <p>Every check runs, also after the first escalation, so that a report is complete.
 */
public final class ImpactSelector {

    private static final List<Glob> DEFAULT_IGNORED = List.of("**/*.md", "**/*.adoc", "LICENSE", "NOTICE",
            ".gitignore", ".editorconfig").stream().map(Glob::of).toList();
    /** In any directory. It decides which bytes a checkout writes for other files. */
    private static final Glob GIT_ATTRIBUTES = Glob.of("**/.gitattributes");
    /** Such a file is in no listing of changes that Git prints, so the message says where it comes from. */
    private static final String LOCAL = " The checked-out commit does not contain this path. The gate compares it "
            + "with the baseline inventory. If the build generates it, let it write the same content each time. "
            + "policy.ignored may name it only if no production code depends on what changes in it.";

    /** Begins the message about a file that nothing models. */
    public static final String NOTHING_KNOWN = "Nothing is known about what depends on ";

    private final SelectionInput input;
    private final DependencyGraph head;
    private final List<Reason> escalations = new ArrayList<>();
    private final SortedMap<String, SortedSet<String>> known = new TreeMap<>();
    private final SortedMap<String, Reason> chosen = new TreeMap<>();
    /** Tests that only the start of the contexts of these tasks chose. In another task the same class need not run. */
    private final Map<String, Set<String>> chosenOnlyIn = new HashMap<>();
    private final SortedMap<String, SortedSet<String>> mayNotRun = new TreeMap<>();
    private final SortedMap<String, SortedSet<String>> provenNonTests = new TreeMap<>();
    private final List<Glob> userIgnored;
    private final SortedSet<String> ignoredChanges = new TreeSet<>();
    /** Whether the baseline may narrow the run. One that can only be read still says which tests there are. */
    private final boolean comparable;
    private final List<DependencyGraph> graphs;
    /** Files that a graph knows as the source of a class, or that an adapter declared. */
    private final Set<String> modeled = new HashSet<>();

    private ImpactSelector(SelectionInput input) {
        this.input = input;
        this.head = input.head();
        this.comparable = input.baseline() != null && input.base() != null && input.baseCommit() != null;
        this.userIgnored = input.policy().ignored().stream().map(Glob::of).toList();
        this.graphs = comparable ? List.of(input.base(), head) : List.of(head);
        for (DependencyGraph graph : graphs) {
            modeled.addAll(graph.declaredFiles());
            modeled.addAll(ImpactGraph.sources(graph));
        }
    }

    /** @throws ConfigurationException for a canary or a source-reading test that does not exist */
    public static Selection select(SelectionInput input) {
        return new ImpactSelector(input).select();
    }

    private Selection select() {
        escalations.addAll(input.baselineProblems());
        collectKnownTests();
        requireKnown("policy.canaries", input.policy().canaries());
        requireKnown("policy.sourceReadingTests", input.policy().sourceReadingTests().keySet());
        List<ChangedFile> changes = input.tree().changes().stream()
                .filter(change -> !input.policy().gateFiles().test(change.path())).sorted().toList();
        checkFiles(changes, checkPolicy(changes));
        if (comparable) {
            Set<String> compiled = ImpactGraph.sources(head);
            Set<String> recorded = input.base().classes().values().stream().filter(ClassInfo::testClass)
                    .map(ClassInfo::sourceFile).collect(Collectors.toSet());
            for (ChangedFile change : changes) {
                if (change.status() != Status.DELETED && recorded.contains(change.path())
                        && !compiled.contains(change.path())) {
                    escalations.add(new Reason("TEST_DISCOVERY_CHANGED", NodeIds.fileNode(change.path()),
                            change.path() + " still exists but produced no class. Check the test source sets and their "
                                    + "exclusions.", List.of()));
                }
            }
        }
        if (input.appendOnlyEnforced()) {
            input.weakenedTests().forEach((path, why) -> escalations.add(new Reason("TEST_WEAKENED",
                    NodeIds.fileNode(path), "The existing test source " + path + " changed: " + why,
                    List.of(NodeIds.fileNode(path)))));
        }
        // A file that is a reason for a complete run after all was not left out.
        escalations.forEach(reason -> ignoredChanges.removeIf(path -> NodeIds.fileNode(path).equals(reason.subject())));

        if (comparable) {
            checkTasks();
            followChanges(changes);
            addTestsWithoutHistory(!changes.isEmpty());
            // Also if nothing changed: the text can depend on what no comparison of the project shows.
            for (String test : input.baseline().compilingTests()) {
                choose(test, "COMPILES_PROJECT_CLASS", "In the recording it compiled another version of a class "
                        + "of the project at run time, or ran one. What that version depends on is not known, so the "
                        + "test runs each time.", List.of(NodeIds.testNode(test)));
            }
        } else if (escalations.isEmpty()) {
            escalations.add(new Reason("BASELINE_MISSING", "", "There is no baseline to compare with.", List.of()));
        }
        for (String canary : input.policy().canaries()) {
            choose(canary, "CANARY", "It is configured to run always.", List.of(NodeIds.testNode(canary)));
        }

        escalations.replaceAll(this::withHiddenChange);
        SortedMap<String, SortedSet<String>> wouldSelect = comparable ? restrictToChosen() : known;
        Decision natural = escalations.isEmpty() ? Decision.SCOPED : Decision.FULL;
        if (input.killSwitch() != null) {
            escalations.add(new Reason("KILLSWITCH_ACTIVE", "", input.killSwitch(), List.of()));
        }
        if (input.forceFull()) {
            escalations.add(new Reason("FORCED", "", "A full run was requested.", List.of()));
        }
        if (input.shadow()) {
            escalations.add(new Reason("SHADOW_MODE", "", "Shadow mode runs everything and checks the selection.",
                    List.of()));
        }
        Decision decision = escalations.isEmpty() ? Decision.SCOPED : Decision.FULL;
        return new Selection(decision, natural, input.baseCommit(), input.tree().headCommit(), input.tree().dirty(),
                input.tree().changes().stream().map(ChangedFile::path).sorted().toList(), List.copyOf(escalations),
                decision == Decision.FULL ? known : wouldSelect, wouldSelect, chosen, mayNotRun,
                List.copyOf(ignoredChanges));
    }

    /**
     * Tests that the graph found, and tests that the recording ran although the graph does not recognize them, for
     * example those of another test engine.
     */
    private void collectKnownTests() {
        head.tests().forEach((task, tests) -> known.put(task, new TreeSet<>(tests)));
        if (input.baseline() == null || input.base() == null) {
            return;
        }
        input.baseline().inventory().forEach((task, tests) -> {
            SortedSet<String> inTask = known.get(task);
            if (inTask == null) {
                return;
            }
            SortedSet<String> reported = new TreeSet<>();
            tests.values().forEach(counts -> {
                reported.addAll(counts.methods().keySet());
                reported.addAll(counts.skippedMethods().keySet());
            });
            for (String test : tests.keySet()) {
                if (comparable && !input.appendOnlyEnforced() && lostMember(test, tests.get(test))) {
                    escalations.add(new Reason("TEST_DISCOVERY_CHANGED", task, test
                            + " no longer runs a class it ran in " + task + ". Run all tests to check its members.",
                            List.of()));
                }
                String name = test.replace('.', '/');
                if (head.classes().containsKey(name)) {
                    // A test that the graph finds in another task and not in this one has moved there. A class that
                    // the graph does not take for a test stays: another test engine may run it.
                    if (!head.movedFrom(task, test) && !lostItsTests(task, test)) {
                        inTask.add(test);
                    }
                } else if (input.base().classes().containsKey(name)) {
                    reported.add(test);
                } else if (!inTask.contains(test)) {
                    escalations.add(new Reason("UNMAPPED_TEST", NodeIds.testNode(test), "The baseline of " + task
                            + " has the test " + test + ", which is not a class of this project.", List.of()));
                }
            }
            if (comparable) {
                for (String type : reported) {
                    String name = type.replace('.', '/');
                    ClassInfo before = input.base().classes().get(name);
                    if (before != null && !head.classes().containsKey(name) && !edited(before.sourceFile())) {
                        if (tests.containsKey(type)) {
                            inTask.add(type);
                        }
                        escalations.add(new Reason("TEST_DISCOVERY_CHANGED", task, task + " no longer has the compiled "
                                + "class " + type + " and no edit explains its removal. Check the test source sets "
                                + "and their exclusions.", List.of()));
                    }
                }
            }
            if (discoveryDifferences(task).isEmpty()) {
                dropProvenNonTests(task, inTask, tests.keySet(), reported);
            }
        });
    }

    /**
     * A class that the graph took for a test class of the task at the baseline, and takes for one in no task now: it
     * was made abstract, or its last test was removed. The graph decides that with the same rules both times, so no
     * test engine is left that could run it, and no report can be expected. That needs an edit of the class, of a
     * nested class, or of a supertype, and the plan has to name it as an edit that is not append-only. Without a commit to compare with no edit is known, and the class stays. It also
     * stays if it left tests behind that no test class runs now.
     */
    private boolean lostItsTests(String task, String test) {
        if (input.baseCommit() == null || !input.base().tests().getOrDefault(task, new TreeSet<>()).contains(test)
                || head.tests().values().stream().anyMatch(tests -> tests.contains(test))) {
            return false;
        }
        return List.of(input.base(), head).stream().flatMap(graph -> TestFamily.members(test, graph).values().stream())
                .anyMatch(info -> edited(info.sourceFile()) || !info.testClass() && input.tree().changes().stream()
                        .anyMatch(change -> change.status() != Status.EXCLUDED && change.path().equals(info.sourceFile())))
                && !TestFamily.leftTestsBehind(test, head);
    }

    /** Without the append-only check a scoped plan could leave out a surviving member's only other runner. */
    private boolean lostMember(String runner, TestCounts counts) {
        for (String type : counts.methods().keySet()) {
            if (!runner.equals(TestOwners.topLevel(type)) && head.classes().containsKey(type.replace('.', '/'))
                    && (!head.classes().containsKey(runner.replace('.', '/'))
                    || new TestFamily(runner, input.base(), head).lostMember(type, this::edited))) {
                return true;
            }
        }
        return false;
    }

    private boolean edited(String source) {
        return source != null && input.weakenedTests().containsKey(source);
    }

    /** What makes a task find other tests than in the recording, whatever the code is. */
    private List<String> discoveryDifferences(String task) {
        TestTaskSetup before = input.baseline().testTasks().get(task);
        TestTaskSetup now = input.testTasks().get(task);
        if (Objects.equals(before, now)) {
            return List.of();
        }
        if (before == null || now == null) {
            return List.of("its setup is unknown");
        }
        SortedSet<String> tests = new TreeSet<>(input.base().tests().getOrDefault(task, new TreeSet<>()));
        tests.addAll(input.baseline().inventory().getOrDefault(task, new TreeMap<>()).keySet());
        tests.removeIf(test -> !head.classes().containsKey(test.replace('.', '/')));
        // Gradle can leave out an individual class file, including a container inherited from a base class.
        SortedSet<String> classes = new TreeSet<>(tests);
        for (String test : tests) {
            TestFamily.members(test, head).keySet().stream().filter(input.base().classes()::containsKey)
                    .forEach(name -> classes.add(name.replace('/', '.')));
        }
        return before.discoveryDifferences(now, classes);
    }

    /**
     * The scanner lists a class that it cannot decide on, and a task can exclude tests by tag. The complete recording
     * settled both: a class without a report has nothing to run in that task, until something changes that decides
     * what its tests are. Call it only for a task that still finds its tests in the same way: a filter of the recording
     * proves nothing about a run without it.
     *
     * <p>A baseline that may not narrow the run takes no class out of it. Such a class may still be without a result,
     * as far as the baseline can tell: else every complete run of a project with such a class would fail.
     */
    private void dropProvenNonTests(String task, SortedSet<String> inTask, Set<String> recorded,
            Set<String> reported) {
        SortedSet<String> before = input.base().tests().getOrDefault(task, new TreeSet<>());
        SortedSet<String> undecided = new TreeSet<>();
        inTask.removeIf(test -> {
            if (recorded.contains(test) || !before.contains(test)) {
                return false;
            }
            TestFamily family = new TestFamily(test, input.base(), head);
            if (!family.sameShapes()) {
                // This task ran the member through its suite only. The suite still owes the member's methods.
                if (reported.contains(test)) {
                    undecided.add(test);
                }
                return false;
            }
            if (comparable && family.sameBodies()) {
                provenNonTests.computeIfAbsent(task, key -> new TreeSet<>()).add(test);
                return true;
            }
            undecided.add(test);
            return false;
        });
        if (!undecided.isEmpty()) {
            mayNotRun.put(task, undecided);
        }
    }

    private void requireKnown(String option, Set<String> tests) {
        for (String test : tests) {
            if (known.values().stream().noneMatch(inTask -> inTask.contains(test))) {
                throw new ConfigurationException(option, test + " is not a test class of this project. Give the "
                        + "binary name of a top-level class, for example com.example.OrderTest.");
            }
        }
    }

    /** @return the local files that a rule already gave a reason for */
    private Set<String> checkPolicy(List<ChangedFile> changes) {
        Set<String> local = new HashSet<>();
        for (ChangedFile change : changes) {
            String path = change.path();
            boolean ignored = matches(userIgnored, path);
            boolean unrelated = isUnrelated(change);
            for (PolicyRule rule : input.policy().rules()) {
                if (!Glob.of(rule.glob()).matches(path) || unrelated && !PolicyRules.appliesToUnrelated(rule)) {
                    continue;
                }
                if (ignored && isLocal(path) && !rule.id().equals(PolicyRules.USER_RULE)) {
                    // A file that the build writes cannot be told from one that it reads, so the build
                    // configuration says which one it is. About a file of the commit it has no such say.
                    ignoredChanges.add(path);
                    continue;
                }
                String node = NodeIds.fileNode(path);
                escalations.add(new Reason("POLICY_PATH", node, path + " matches the rule " + rule.id() + " ("
                        + rule.glob() + "): " + rule.reason() + (isLocal(path) ? LOCAL : ignored
                                ? " policy.ignored leaves this rule in place for files in the checked-out commit "
                                        + "and deletions reported by Git."
                                : ""), List.of(node)));
                if (isLocal(path)) {
                    local.add(path);
                }
                break;
            }
        }
        return local;
    }

    /**
     * Adds to a reason that begins at a file which Git calls unchanged why it is a changed file, and what to do. Only
     * the message changes.
     */
    private Reason withHiddenChange(Reason reason) {
        String start = reason.path().isEmpty() ? reason.subject() : reason.path().getFirst();
        if (!start.startsWith(NodeIds.FILE)) {
            return reason;
        }
        String path = start.substring(NodeIds.FILE.length());
        if (!input.tree().hiddenFromGit(path)) {
            return reason;
        }
        String message = reason.message() + (reason.message().endsWith(".") ? "" : ".") + " Git reports " + path
                + " as unchanged, but its bytes, usually its line endings, differ from the recording. Delete the file "
                + "and restore it with git checkout. If it still differs, record a new baseline from a fresh checkout.";
        return new Reason(reason.code(), reason.subject(), message, reason.path());
    }

    /** In a source or resource directory and not in the checked-out commit: a local setting, or output of a build. */
    private boolean isLocal(String path) {
        return input.tree().localFiles().contains(path)
                && !(input.tree().digests().containsKey(path) && input.tree().digests().get(path) == null);
    }

    /**
     * @param explained local files with a reason of a rule. That reason says what the file is and what to do about it,
     *                  and a second one about the same file would only say that nothing uses it
     */
    private void checkFiles(List<ChangedFile> changes, Set<String> explained) {
        Set<String> headSources = ImpactGraph.sources(head);
        for (ChangedFile change : changes) {
            String path = change.path();
            String node = NodeIds.fileNode(path);
            boolean unanalyzable = false;
            for (DependencyGraph graph : graphs) {
                String why = graph.unanalyzableFiles().get(path);
                String users = graph.unknownUsers().get(path);
                if ((why != null || users != null) && !unanalyzable) {
                    unanalyzable = true;
                    escalations.add(new Reason("UNANALYZABLE_FILE", node, why != null
                            ? path + " cannot be analyzed: " + why
                            : "It is unknown what uses " + path + ": " + users, List.of(node)));
                }
            }
            if (unanalyzable) {
                continue;
            }
            String problem = null;
            if (GIT_ATTRIBUTES.matches(path)) {
                // No option turns this off: the comparison of the sources takes two files with the same text for
                // the same if each has the line ending of a checkout, and this file decides what that is.
                problem = path + " changed. It decides which bytes a checkout writes for other files, and Git calls a "
                        + "file the same after such a change.";
            } else if (change.status() == Status.DELETED && headSources.contains(path)) {
                problem = path + " was deleted, but compiled classes still come from it.";
            } else if (input.policy().notFollowed().test(change) && !explained.contains(path)) {
                if (matches(userIgnored, path)) {
                    ignoredChanges.add(path);
                } else if (change.status() == Status.DELETED) {
                    problem = path + " was deleted. It belongs to another project or is in no source directory of this "
                            + "build, and a task that did more than compile it can have named a pattern, which "
                            + "leaves no trace of the file.";
                } else {
                    problem = path + " changed. The build does more with the sources of that project than compile them, "
                            + "so it is not known what uses the change. The output of testGatePlan has a note that "
                            + "says why.";
                }
            } else if (!modeled.contains(path) && !explained.contains(path)
                    && (inInventory(path) || !matches(DEFAULT_IGNORED, path))) {
                if (!matches(userIgnored, path) && !isUnrelated(change)) {
                    problem = NOTHING_KNOWN + path + "." + (isLocal(path) ? LOCAL : "");
                } else {
                    ignoredChanges.add(path);
                }
            }
            if (problem != null) {
                escalations.add(new Reason("UNMAPPED_FILE", node, problem, List.of(node)));
            }
        }
    }

    /**
     * A file that the graph or the baseline knows is none, whatever the build says about its directory. Neither is a
     * deleted one: the build looked at the files that tasks read, and one that is gone may have been among them.
     */
    private boolean isUnrelated(ChangedFile change) {
        String path = change.path();
        return input.policy().unrelated().test(path) && change.status() != Status.DELETED && !modeled.contains(path)
                && !inInventory(path);
    }

    private boolean inInventory(String path) {
        return input.tree().sourceFiles().containsKey(path)
                || input.baseline() != null && input.baseline().sourceFiles().containsKey(path);
    }

    private void checkTasks() {
        SortedMap<String, SortedMap<String, TestCounts>> inventory = input.baseline().inventory();
        known.forEach((task, tests) -> {
            if (!tests.isEmpty() && !inventory.containsKey(task)) {
                escalations.add(new Reason("NEW_TEST_TASK", task, "The baseline has no results of the test task "
                        + task + ".", List.of()));
            }
        });
        inventory.forEach((task, tests) -> {
            if (!tests.isEmpty() && !known.containsKey(task)) {
                escalations.add(new Reason("TEST_TASK_MISSING", task, "The baseline has results of the test task "
                        + task + ", which does not take part any more.", List.of()));
            }
            if (known.containsKey(task)) {
                List<String> moved = tests.keySet().stream().filter(test -> head.movedFrom(task, test)).toList();
                if (!moved.isEmpty()) {
                    escalations.add(new Reason("TEST_DISCOVERY_CHANGED", task, task
                            + " no longer includes these tests of the baseline: " + String.join(", ", moved) + ".",
                            List.of()));
                }
            }
            if (!input.testTasks().containsKey(task)) {
                return;
            }
            List<String> discovery = discoveryDifferences(task);
            if (!discovery.isEmpty()) {
                escalations.add(new Reason("TEST_DISCOVERY_CHANGED", task, task + " finds its tests in another way than "
                        + "in the baseline: " + String.join("; ", discovery) + ".", List.of()));
            }
            List<String> classpath = input.baseline().testTasks().containsKey(task)
                    ? input.baseline().testTasks().get(task).classpathDifferences(input.testTasks().get(task)) : List.of();
            if (!classpath.isEmpty()) {
                escalations.add(new Reason("TEST_CLASSPATH_CHANGED", task, "The class path of " + task
                        + " differs from the baseline: " + String.join(", ", classpath) + ".", List.of()));
            }
        });
    }

    private void followChanges(List<ChangedFile> changes) {
        DependencyGraph base = input.base();
        CoverageBaseline baseline = input.baseline();
        Set<String> pages = ImpactGraph.pageClasses(List.of(base, head));
        List<ChangedClass> changedClasses = ChangedClass.between(base, head).stream()
                .filter(changed -> !pages.contains(changed.name())).toList();
        if (changes.isEmpty() && changedClasses.isEmpty()) {
            return;
        }
        Set<String> fileNodes = changedFileNodes(changes, changedClasses, base);
        Set<String> starts = new TreeSet<>(fileNodes);
        Set<String> classNodes = new TreeSet<>();
        changedClasses.forEach(changed -> classNodes.add(NodeIds.classNode(changed.name())));
        starts.addAll(classNodes);
        String seenByReaders = seenByClassReaders(changes, changedClasses);
        if (seenByReaders != null) {
            starts.add(NodeIds.PROJECT_CLASSES);
        }

        // Edges of a file that could not be analyzed are missing, so it may depend on whatever changed. The edges of a
        // file with unknown users are complete.
        SortedSet<String> opaque = new TreeSet<>();
        input.base().unanalyzableFiles().keySet().forEach(path -> opaque.add(NodeIds.fileNode(path)));
        input.head().unanalyzableFiles().keySet().forEach(path -> opaque.add(NodeIds.fileNode(path)));
        if (!starts.isEmpty()) {
            starts.addAll(opaque);
        }
        if (!fileNodes.isEmpty()) {
            fileNodes.addAll(opaque);
        }

        BootRules rules = new BootRules(baseline, base, head, input.libraries());
        RecordedUse recording = input.policy().bodyChanges() == BodyChanges.RECORDED
                ? new RecordedUse(baseline, List.of(base, head)) : null;
        // The start of a context cannot have used an object of a test class that ran only outside of it, and neither can
        // it use one that only a new test can make.
        ImpactGraph graph = new ImpactGraph(List.of(base, head), baseline, name -> recording != null
                && rules.isUnusedTestClass(name) && (recording.hasTrace(name)
                || !base.classes().containsKey(ownerOf(name)) && rules.isTestContainer(name)));
        List<Reason> boot = new ArrayList<>();
        SortedMap<String, List<ChangedClass>> changedTypes = new TreeMap<>();
        Set<String> bootTypes = new HashSet<>();
        for (ChangedClass changed : changedClasses) {
            String type = ImpactGraph.topLevel(changed.name());
            changedTypes.computeIfAbsent(type, key -> new ArrayList<>()).add(changed);
            List<Reason> reasons = rules.check(changed);
            if (!reasons.isEmpty()) {
                bootTypes.add(type);
            }
            boot.addAll(reasons);
        }
        boot.addAll(rules.checkClassReaders(seenByReaders));
        boot.addAll(rules.check(graph.atBoot(rules.mayMatterAtBoot(fileNodes))));

        SortedMap<String, Reason> bootTasks = input.policy().escalateOnBootSetTouch()
                ? tasksWithBoot(rules, changedClasses, seenByReaders, fileNodes, graph) : new TreeMap<>();

        // A class that reads all classes at boot is a reason for its task whatever changed. So every change could have
        // been startup code there, and counts as such for the other tasks.
        boolean readAtBoot = !bootTasks.isEmpty() && !rules.checkClassReaders(seenByReaders).isEmpty();

        // Everything that is connected with a change. For a test with a complete recording, the recording decides about
        // the classes of which only bodies changed and about pages, and it ends the walk from most other changes. What
        // is left of the complete walk is a change that no recording can answer for.
        ReverseClosure.Reached connected = graph.withOwners(starts);
        ReverseClosure.Reached complete = connected;
        ReverseClosure.Reached connectedAtBoot = connected;
        SortedMap<String, RecordedWalk.Found> reached = new TreeMap<>();
        ReverseClosure.Reached inspected = graph.withOwners(Set.of());
        ReverseClosure.Reached inspectedNested = inspected;
        SortedMap<String, String> decidedByRecording = new TreeMap<>();
        SortedMap<String, String> decidedPages = new TreeMap<>();
        // Changed classes and pages for which the connections count too. What ran them needs no connection.
        SortedMap<String, String> otherTypes = new TreeMap<>();
        SortedMap<String, String> otherPages = new TreeMap<>();
        SortedMap<String, String> whyConnected = new TreeMap<>();
        if (recording != null) {
            for (var entry : changedTypes.entrySet()) {
                String why = whyNotDecidedByRecording(entry.getKey(), entry.getValue(), bootTypes, recording);
                if (why == null && readAtBoot) {
                    why = "Startup code reads all classes";
                }
                if (why == null) {
                    decidedByRecording.put(entry.getKey(), entry.getValue().getFirst().name());
                } else {
                    otherTypes.put(entry.getKey(), entry.getValue().getFirst().name());
                }
                for (ChangedClass changed : entry.getValue()) {
                    String node = NodeIds.classNode(changed.name());
                    if (why == null) {
                        starts.remove(node);
                    } else {
                        whyConnected.put(node, why);
                    }
                }
            }
            for (String node : fileNodes) {
                String page = recording.pageOf(node, bootTasks.keySet());
                String rendered = recording.renderedPage(node);
                if (rendered != null) {
                    otherPages.put(node, rendered);
                }
                if (page != null && recording.sameReferences(node)) {
                    decidedPages.put(node, page);
                    starts.remove(node);
                } else if (page != null) {
                    whyConnected.put(node, "It refers to other pages, tags, or controllers than before");
                }
            }
            if (!bootTasks.isEmpty() && !decidedPages.isEmpty()) {
                // The contexts of the other tasks rendered none of these pages, and nothing at their start read one.
                Set<String> others = new TreeSet<>(fileNodes);
                others.addAll(classNodes);
                if (seenByReaders != null) {
                    others.add(NodeIds.PROJECT_CLASSES);
                }
                others.addAll(opaque);
                others.removeAll(decidedPages.keySet());
                connectedAtBoot = graph.withOwners(others);
            }
            Set<String> unanswered = new TreeSet<>(opaque);
            unanswered.add(NodeIds.PROJECT_CLASSES);
            unanswered.retainAll(starts);
            complete = graph.withOwners(unanswered);
            starts.removeAll(unanswered);
            Set<String> bodies = new TreeSet<>();
            for (List<ChangedClass> unit : changedTypes.values()) {
                if (onlyBodiesChanged(unit, recording)) {
                    unit.forEach(changed -> bodies.add(NodeIds.classNode(changed.name())));
                }
            }
            changes.stream().filter(change -> change.status() == Status.MODIFIED)
                    .forEach(change -> bodies.add(NodeIds.fileNode(change.path())));
            bodies.retainAll(starts);
            starts.removeAll(bodies);
            RecordedWalk recorded = new RecordedWalk(graph, recording, baseline, List.of(base, head));
            if (!bootTasks.isEmpty()) {
                // The tasks that did not run the change at boot still have it in what else their tests share.
                Set<String> others = new TreeSet<>();
                known.forEach((task, tests) -> others.addAll(bootTasks.containsKey(task) ? Set.of() : tests));
                recorded.followState(readAtBoot ? changedTypes.keySet() : bootTypes, others);
            }
            reached.putAll(recorded.fromBodies(bodies));
            recorded.fromStructure(starts).forEach(reached::putIfAbsent);
            // Whoever lists the members of types also sees what the compiler makes for a body: the methods of lambdas with
            // their modifiers, and fields for literals. If all of that is as before, there is nothing new to see. A closure,
            // or an anonymous class that is new or gone, is seen only by code that ran the class around it, which the
            // recording shows, or that lists nested classes.
            Set<String> withOtherMembers = new TreeSet<>(classNodes);
            Set<String> withOtherNested = new TreeSet<>(classNodes);
            for (List<ChangedClass> unit : changedTypes.values()) {
                if (!onlyBodiesChanged(unit, recording)) {
                    continue;
                }
                if (unit.stream().allMatch(ChangedClass::sameMembers)) {
                    unit.forEach(changed -> withOtherNested.remove(NodeIds.classNode(changed.name())));
                }
                if (unit.stream().allMatch(changed -> changed.partOfABody() || changed.sameMembers())) {
                    unit.forEach(changed -> withOtherMembers.remove(NodeIds.classNode(changed.name())));
                }
            }
            inspected = graph.withOwners(withOtherMembers);
            inspectedNested = graph.withOwners(withOtherNested);
        }
        Set<String> changedNames = changedTypes.keySet();
        for (SortedSet<String> tests : known.values()) {
            for (String test : tests) {
                String node = NodeIds.testNode(test);
                String gap = recording == null ? null : recording.gap(test);
                ReverseClosure.Reached walk = gap == null ? complete : connected;
                RecordedWalk.Found found = gap == null && connected.contains(node) ? reached.get(test) : null;
                Reason recorded = recording == null ? null : usedInRecording(test, decidedByRecording,
                        decidedPages, recording);
                if (changedNames.contains(test)) {
                    choose(test, "TEST_CHANGED", "The test itself changed.", ImpactGraph.path(connected, node));
                } else if (recorded != null) {
                    choose(test, recorded.code(), recorded.message(), recorded.path());
                } else if (walk.contains(node)) {
                    List<String> path = ImpactGraph.path(walk, node);
                    String start = path.getFirst();
                    if (start.equals(NodeIds.PROJECT_CLASSES)) {
                        path.addFirst(seenByReaders);
                        choose(test, "DEPENDENCY_CHANGED", "It reads the classes of the project, and "
                                + NodeIds.describe(seenByReaders) + " changed.", path);
                    } else {
                        String why = whyConnected.get(start);
                        if (why == null && gap != null
                                && (classNodes.contains(start) || decidedPages.containsKey(start))) {
                            why = gap;
                        }
                        choose(test, "DEPENDENCY_CHANGED", "It depends on " + start + (opaque.contains(start)
                                ? ", which cannot be analyzed." : ", which changed.")
                                + (why == null ? "" : " " + why + ", so every connection counts."), path);
                    }
                } else if (found != null) {
                    String start = found.path().getFirst();
                    String why = whyConnected.get(start);
                    choose(test, "DEPENDENCY_CHANGED", (found.message() == null ? "It depends on " + start
                            + ", which changed." : found.message()) + (why == null ? "" : " " + why + "."),
                            found.path());
                } else if (inspectedNested.contains(node) && recording.inspector(test) != null
                        && (inspected.contains(node) || recording.listsNestedTypes(test))) {
                    List<String> path = ImpactGraph.path(inspected.contains(node) ? inspected : inspectedNested, node);
                    choose(test, "DEPENDENCY_CHANGED", "It depends on " + path.getFirst() + ", which changed. It uses "
                            + recording.inspector(test) + ", which can look at the members of types without running "
                            + "them, so every connection counts.", path);
                } else if (recording != null) {
                    Reason ran = usedInRecording(test, otherTypes, otherPages, recording);
                    if (ran != null) {
                        choose(test, ran.code(), ran.message(), ran.path());
                    }
                }
            }
        }
        input.policy().sourceReadingTests().forEach((test, globs) -> {
            List<Glob> watched = globs.stream().map(Glob::of).toList();
            changes.stream().filter(change -> matches(watched, change.path())).findFirst()
                    .ifPresent(change -> choose(test, "SOURCE_READING_TEST", "It reads " + change.path() + ".",
                            List.of(NodeIds.fileNode(change.path()), NodeIds.testNode(test))));
        });
        bootTasks.forEach(this::chooseTask);
        if (!bootTasks.isEmpty()) {
            chooseContextTests(rules, bootTasks.keySet(), connectedAtBoot);
        }
        for (Reason reason : boot) {
            if (!bootTasks.isEmpty() && BootRules.OF_A_TASK.contains(reason.code())) {
                continue;
            }
            // A module and the state of a static initializer matter to all tests, not only to those with a context.
            if (input.policy().escalateOnBootSetTouch() || reason.code().equals(BootRules.INITIALIZER_CHANGED)
                    || reason.code().equals(BootRules.MODULE_CHANGED)) {
                escalations.add(reason);
            } else {
                for (String test : baseline.contextTests()) {
                    List<String> path = new ArrayList<>(reason.path());
                    path.add(NodeIds.testNode(test));
                    choose(test, reason.code(), "It uses a shared context. " + reason.message(), List.copyOf(path));
                }
            }
        }
    }

    /**
     * The tasks in which a context can start in another way than before, each with the reason. All tests of these run,
     * and the tests of the other tasks are chosen as for any other change.
     *
     * @return nothing if that would be every task: then the reasons are ones for a complete run. Also if it is none,
     *         because then the start of a context is not one of a task that takes part
     */
    private SortedMap<String, Reason> tasksWithBoot(BootRules rules, List<ChangedClass> changedClasses, String seenByReaders,
            Set<String> fileNodes, ImpactGraph graph) {
        SortedMap<String, Reason> affected = new TreeMap<>();
        int tasks = 0;
        for (var entry : known.entrySet()) {
            if (entry.getValue().isEmpty()) {
                continue;
            }
            tasks++;
            BootRules ofTask = rules.inTask(entry.getKey());
            if (ofTask == null) {
                return new TreeMap<>();
            }
            List<Reason> reasons = new ArrayList<>();
            changedClasses.forEach(changed -> reasons.addAll(ofTask.checkBoot(changed)));
            reasons.addAll(ofTask.checkClassReaders(seenByReaders));
            reasons.addAll(ofTask.check(graph.atBoot(ofTask.mayMatterAtBoot(fileNodes))));
            if (!reasons.isEmpty()) {
                affected.put(entry.getKey(), reasons.getFirst());
            }
        }
        return affected.size() == tasks ? new TreeMap<>() : affected;
    }

    private void chooseTask(String task, Reason reason) {
        // A condition can have disabled a class with what the context gave it at its start.
        // One that the filter of the task leaves out by its name has nothing to do with a condition.
        SortedSet<String> nonTests = new TreeSet<>(provenNonTests.getOrDefault(task, new TreeSet<>()));
        TestTaskSetup setup = input.testTasks().get(task);
        nonTests.removeIf(test -> setup != null && setup.filterLeavesOut(test, head.classes().keySet(),
                () -> TestFamily.members(test, head).values()));
        known.get(task).addAll(nonTests);
        if (!nonTests.isEmpty()) {
            mayNotRun.computeIfAbsent(task, key -> new TreeSet<>()).addAll(nonTests);
        }
        for (String test : known.get(task)) {
            List<String> path = new ArrayList<>(reason.path());
            path.add(NodeIds.testNode(test));
            if (!chosen.containsKey(test)) {
                chosen.put(test, new Reason(reason.code(), NodeIds.testNode(test), "All tests of " + task + " run. "
                        + reason.message(), List.copyOf(path)));
                chosenOnlyIn.put(test, new HashSet<>(Set.of(task)));
            } else if (chosenOnlyIn.containsKey(test)) {
                chosenOnlyIn.get(test).add(task);
            }
        }
    }

    /**
     * The start of a context can use a class without running it: it reads its members, or a static field with a value
     * that an earlier test made. What it found can get to a test that has no connection with the class. So in the tasks
     * that do not run completely, the tests with a context count if anything that is connected with a change ran at boot.
     */
    private void chooseContextTests(BootRules rules, Set<String> done, ReverseClosure.Reached connected) {
        known.forEach((task, tests) -> {
            String atBoot = done.contains(task) || tests.isEmpty() ? null : rules.inTask(task).firstAtBoot(connected.nodes());
            if (atBoot == null) {
                return;
            }
            List<String> path = ImpactGraph.path(connected, atBoot);
            for (String test : input.baseline().contextTests()) {
                if (tests.contains(test)) {
                    List<String> toTest = new ArrayList<>(path);
                    toTest.add(NodeIds.testNode(test));
                    choose(test, "DEPENDENCY_CHANGED", "It uses a shared context. " + NodeIds.describe(atBoot)
                            + " ran at the start of one and depends on " + NodeIds.describe(path.getFirst())
                            + ", which changed.", List.copyOf(toTest));
                }
            }
        });
    }

    /**
     * The recording decides about a class, taken together with its nested classes, closures, and trait helpers, if it
     * existed before and only method bodies differ, with the closures and anonymous classes in them, and if the
     * recording has seen it at all.
     *
     * @param type    name of the top-level class
     * @param changes the changed classes of it
     * @param boot    names of the top-level classes to which a rule of {@link BootRules} applies
     * @return the beginning of a sentence that says why the recording alone does not decide, or {@code null}
     */
    private static String whyNotDecidedByRecording(String type, List<ChangedClass> changes, Set<String> boot,
            RecordedUse recording) {
        if (!onlyBodiesChanged(changes, recording)) {
            return "More than method bodies changed in it";
        }
        if (boot.contains(type)) {
            return "It ran at the start of a shared context";
        }
        return recording.seen(type) ? null : "Nothing ran it in the recording";
    }

    /** @param unit the changed classes of a top-level class */
    private static boolean onlyBodiesChanged(List<ChangedClass> unit, RecordedUse recording) {
        return unit.stream().allMatch(changed -> changed.onlyBodiesChanged()
                || changed.partOfABody() && !recording.usedByOthers(changed.name()));
    }

    /** Internal name of the top-level class. */
    private static String ownerOf(String name) {
        return ImpactGraph.topLevel(name).replace('.', '/');
    }

    /**
     * @param types top-level classes that the recording decides about, each with a changed class of it
     * @param pages nodes of the changed pages that it decides about, each with its page class
     */
    private static Reason usedInRecording(String test, SortedMap<String, String> types, SortedMap<String, String> pages,
            RecordedUse recording) {
        String node = NodeIds.testNode(test);
        for (var type : types.entrySet()) {
            if (recording.ran(test, type.getKey())) {
                List<String> path = new ArrayList<>(List.of(NodeIds.classNode(type.getValue())));
                if (!NodeIds.classNode(type.getKey()).equals(path.getFirst())) {
                    path.add(NodeIds.classNode(type.getKey()));
                }
                path.add(node);
                return new Reason("DEPENDENCY_CHANGED", node, "It ran " + type.getKey() + " in the recording, and "
                        + BootRules.dotted(type.getValue()) + " changed.", path);
            }
        }
        for (var page : pages.entrySet()) {
            if (recording.ran(test, page.getValue())) {
                return new Reason("DEPENDENCY_CHANGED", node, "It rendered " + NodeIds.describe(page.getKey())
                        + " in the recording, which changed.",
                        List.of(page.getKey(), NodeIds.classNode(page.getValue()), node));
            }
        }
        for (var type : types.entrySet()) {
            if (recording.refers(test, type.getKey())) {
                return new Reason("DEPENDENCY_CHANGED", node, "It refers to " + type.getKey() + " itself, and "
                        + BootRules.dotted(type.getValue()) + " changed. It did not run it in the recording.",
                        List.of(NodeIds.classNode(type.getValue()), node));
            }
        }
        for (String page : pages.keySet()) {
            if (recording.refers(test, page)) {
                return new Reason("DEPENDENCY_CHANGED", node, "It refers to " + NodeIds.describe(page)
                        + " itself, which changed. It did not render it in the recording.", List.of(page, node));
            }
            String reader = recording.readerThatRan(test, page);
            if (reader != null) {
                return new Reason("DEPENDENCY_CHANGED", node, "It ran " + reader + " in the recording, which can read "
                        + NodeIds.describe(page) + " as text, and that changed.",
                        List.of(page, NodeIds.classNode(reader), node));
            }
        }
        return null;
    }

    /**
     * What a class that reads class files can see of this change set: a class that differs, or a file that classes are
     * compiled from. The digests of a class leave out the line numbers and other debug information, which such a
     * reader still sees, so the source file counts even if all of its classes are the same. Precompiled pages do not
     * count, as everywhere.
     *
     * @return the node of the first of them, or {@code null}
     */
    private String seenByClassReaders(List<ChangedFile> changes, List<ChangedClass> changedClasses) {
        if (!changedClasses.isEmpty()) {
            return NodeIds.classNode(changedClasses.getFirst().name());
        }
        Set<String> withClasses = ImpactGraph.sources(input.base());
        withClasses.addAll(ImpactGraph.sources(head));
        for (ChangedFile change : changes) {
            if (withClasses.contains(change.path())) {
                return NodeIds.fileNode(change.path());
            }
        }
        return null;
    }

    /**
     * Files that can matter in themselves. An undeclared source file matters through its classes: if they are all the
     * same, only comments or formatting changed, which nothing but a test that reads the file can see.
     */
    private Set<String> changedFileNodes(List<ChangedFile> changes, List<ChangedClass> changedClasses,
            DependencyGraph base) {
        Set<String> withClasses = ImpactGraph.sources(base);
        withClasses.addAll(ImpactGraph.sources(head));
        Set<String> withChangedClasses = new HashSet<>();
        changedClasses.forEach(changed -> withChangedClasses.addAll(changed.sources()));
        Set<String> modeled = new HashSet<>();
        for (DependencyGraph graph : List.of(base, head)) {
            graph.declaredFiles().forEach(path -> modeled.add(NodeIds.fileNode(path)));
            for (Edge edge : graph.edges()) {
                if (edge.kind().equals(EdgeKinds.READS)) {
                    modeled.add(edge.target());
                }
            }
        }
        Set<String> nodes = new TreeSet<>();
        for (ChangedFile change : changes) {
            String node = NodeIds.fileNode(change.path());
            if (!ImpactGraph.isJvmSource(change.path()) || !withClasses.contains(change.path())
                    || withChangedClasses.contains(change.path()) || modeled.contains(node)) {
                nodes.add(node);
            }
        }
        return nodes;
    }

    /**
     * @param changed whether any file differs from the baseline. A class whose tests were all skipped then has no
     *                recorded code that could tell whether the change is one that lets them run
     */
    private void addTestsWithoutHistory(boolean changed) {
        CoverageBaseline baseline = input.baseline();
        known.forEach((task, tests) -> {
            SortedMap<String, TestCounts> recorded = baseline.inventory().getOrDefault(task, new TreeMap<>());
            for (String test : tests) {
                if (chosenOnlyIn.getOrDefault(test, Set.of()).contains(task)) {
                    // It runs in this task already, and what this task lacks is no reason for another one.
                    continue;
                }
                TestCounts counts = recorded.get(test);
                if (counts == null) {
                    choose(test, "NEW_TEST", "The baseline has no result of it.", List.of(NodeIds.testNode(test)));
                } else if (!baseline.testCoverage().containsKey(test)) {
                    choose(test, "NO_COVERAGE", "The baseline does not say what it depends on.",
                            List.of(NodeIds.testNode(test)));
                } else if (changed && counts.skipped() == counts.tests()) {
                    choose(test, "NO_COVERAGE", "The baseline skipped every test of it, so it does not say what they "
                            + "depend on.", List.of(NodeIds.testNode(test)));
                }
            }
        });
    }

    private void choose(String test, String code, String message, List<String> path) {
        if (known.values().stream().anyMatch(tests -> tests.contains(test))) {
            Reason reason = new Reason(code, NodeIds.testNode(test), message, path);
            if (chosenOnlyIn.remove(test) == null) {
                chosen.putIfAbsent(test, reason);
            } else {
                chosen.put(test, reason);
            }
        }
    }

    private SortedMap<String, SortedSet<String>> restrictToChosen() {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        known.forEach((task, tests) -> {
            SortedSet<String> selected = new TreeSet<>(tests);
            selected.removeIf(test -> !chosen.containsKey(test)
                    || chosenOnlyIn.containsKey(test) && !chosenOnlyIn.get(test).contains(task));
            result.put(task, selected);
        });
        return result;
    }


    private static boolean matches(List<Glob> globs, String path) {
        return globs.stream().anyMatch(glob -> glob.matches(path));
    }
}
