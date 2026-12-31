package com.triumphinteractive.testgate.core.selection;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.FileContent;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.policy.PolicyRules;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

class ImpactSelectorTest {

    private static final String A = "src/main/java/p/A.java";
    private static final String CONTROLLER = "p/OrderController";
    private static final String SHOW = "grails-app/views/order/show.gsp";
    private static final String ROW = "grails-app/views/order/_row.gsp";

    private GraphFixture base = new GraphFixture()
            .production("p/A", "<init>()V=1", "run()V=1", "boot()V=1")
            .production("p/B", "run()V=1")
            .test(":test", "p/ATest", "p/A")
            .test(":test", "p/BTest", "p/B")
            .test(":it", "p/WebTest");
    private GraphFixture head;

    private final SortedMap<String, SortedSet<String>> boot = new TreeMap<>();
    /** What ran at boot in each task. If it is empty, all of {@link #boot} did in every task. */
    private final SortedMap<String, SortedMap<String, SortedSet<String>>> taskBoot = new TreeMap<>();
    private final SortedSet<String> initialized = new TreeSet<>();
    private final SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
    private final SortedSet<String> contextTests = set("p.WebTest");
    private final SortedSet<String> compilingTests = new TreeSet<>();
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
    private final SortedMap<String, TestTaskSetup> testTasks = new TreeMap<>();
    private final List<ChangedFile> changes = new ArrayList<>();
    private final List<Reason> baselineProblems = new ArrayList<>();
    /** Changed files of which Git reports no change. */
    private final SortedSet<String> hidden = new TreeSet<>();
    private final SortedMap<String, String> weakened = new TreeMap<>();
    private final List<String> alwaysFull = new ArrayList<>();
    private final List<String> ignored = new ArrayList<>();
    private final SortedSet<String> localFiles = new TreeSet<>();
    private final SortedMap<String, FileContent> sources = new TreeMap<>();
    private final SortedSet<String> canaries = new TreeSet<>();
    private final SortedMap<String, List<String>> readers = new TreeMap<>();
    @TempDir
    private Path libraries;
    private boolean escalateOnBoot = true;
    private boolean appendOnly = true;
    private BodyChanges bodyChanges = BodyChanges.RECORDED;
    private boolean noBaseline;
    private String baseCommit = "b";
    private String killSwitch;
    private boolean forceFull;
    private boolean shadow;

    ImpactSelectorTest() {
        ran(":test", "p.ATest");
        ran(":test", "p.BTest");
        ran(":it", "p.WebTest");
        coverage.put("p.ATest", set("p/A", "p/ATest"));
        coverage.put("p.BTest", set("p/B", "p/BTest"));
        coverage.put("p.WebTest", set("p/WebTest"));
    }

    private void ran(String task, String test) {
        inventory.computeIfAbsent(task, key -> new TreeMap<>())
                .put(test, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>()));
    }

    private GraphFixture head() {
        if (head == null) {
            head = base.copy();
        }
        return head;
    }

    private void changed(String path) {
        changes.add(new ChangedFile(path, Status.MODIFIED));
    }

    private Selection select() {
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), boot, initialized, coverage,
                contextTests, inventory, new TreeMap<>());
        baseline = new CoverageBaseline("b", new TreeMap<>(), boot, initialized, coverage, contextTests,
                compilingTests, inventory, testTasks, new TreeMap<>(),
                taskBoot.isEmpty() ? baseline.taskBoot() : taskBoot);
        SortedMap<String, String> digests = new TreeMap<>();
        changes.stream().filter(change -> !hidden.contains(change.path()) && !localFiles.contains(change.path()))
                .forEach(change -> digests.put(change.path(), change.status() == Status.DELETED ? null : "digest"));
        return ImpactSelector.select(new SelectionInput(noBaseline ? null : baseline,
                noBaseline ? null : base.data("b"), head().data(null), baselineProblems, testTasks, baseCommit,
                new WorkingTree("h", true, List.copyOf(changes), digests, sources, localFiles), weakened,
                appendOnly, new SelectionPolicy(PolicyRules.load("", Set.of(), List.of(), alwaysFull), ignored, escalateOnBoot,
                        bodyChanges, canaries, readers, ".test-gate/baseline/graph.json"::equals,
                        path -> path.startsWith("elsewhere/"), change -> change.path().startsWith("src/main/java/read/")),
                killSwitch, forceFull, shadow, new LibraryAnnotations(List.of(libraries))));
    }

    private Selection scoped(String... tests) {
        Selection selection = select();
        assertEquals(List.of(), selection.escalations());
        assertEquals(Decision.SCOPED, selection.decision());
        assertEquals(Decision.SCOPED, selection.naturalDecision());
        assertEquals(selection.wouldSelect(), selection.selectedTests());
        assertEquals(set(tests), selected(selection));
        assertEquals(selected(selection), new TreeSet<>(selection.testReasons().keySet()));
        return selection;
    }

    @Test
    void pageAndControllerLookupsDoNotScanEveryBootClassForEachFile() {
        class BootMethods extends TreeMap<String, SortedSet<String>> {
            private static final long serialVersionUID = 1L;
            int scans;

            @Override
            public Set<String> keySet() {
                scans++;
                return super.keySet();
            }

            @Override
            public Set<Map.Entry<String, SortedSet<String>>> entrySet() {
                scans++;
                return super.entrySet();
            }
        }
        BootMethods methods = new BootMethods();
        Set<String> files = new TreeSet<>();
        for (int i = 0; i < 50; i++) {
            String file = "file:page" + i;
            files.add(file);
            base.edge("class:Page" + i, file, EdgeKinds.GSP_CLASS)
                    .edge("route:views/" + i, "class:Controller" + i, EdgeKinds.ROUTE_OWNER);
            methods.put("Controller" + i, set("<init>()V"));
        }
        methods.put("Controller1$Helper$Nested", set("show()V"));
        methods.put("Page1$Nested", set("run()V"));
        methods.put("Page10Extra", set("run()V"));
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), methods, initialized, coverage,
                contextTests, inventory, new TreeMap<>());
        BootRules rules = new BootRules(baseline, base.data("b"), head().data(null), new LibraryAnnotations(List.of()));
        assertEquals(Set.of("file:page1"), rules.mayMatterAtBoot(files));
        ImpactGraph graph = new ImpactGraph(List.of(base.data("b")), baseline);
        assertEquals(Set.of("route:views/1", "class:Controller1$Helper$Nested"),
                graph.atBoot(Set.of("route:views/1")).nodes());
        assertTrue(methods.scans <= 3, "full boot map lookups: " + methods.scans);
    }

    /** BTest is still a class, and the graph finds no test in it any more. */
    @Test
    void classThatLostItsTestsIsNoTestIfThePlanNamesTheEdit() {
        String source = "src/test/java/p/BTest.java";
        head().shape("p/BTest", "abstract").tests.get(":test").remove("p.BTest");
        changed(source);
        // The edit is not known as one that can remove a test: another test engine may run the class.
        assertEquals(set("p.BTest"), scoped("p.BTest").selectedTests().get(":test"));
        weakened.put(source, "modifiers");
        assertEquals(set("p.ATest"), full("TEST_WEAKENED").selectedTests().get(":test"));
        // Without the append-only check the same edit explains it, and nothing runs for it.
        appendOnly = false;
        assertEquals(set(), select().selectedTests().get(":test"));
        // An edit of another test does not, and neither does one that only adds something.
        weakened.clear();
        assertEquals(set("p.BTest"), select().wouldSelect().get(":test"));
        changes.clear();
        changed("src/test/java/p/ATest.java");
        weakened.put("src/test/java/p/ATest.java", "test() changed.");
        assertEquals(set("p.BTest"), select().wouldSelect().get(":test"));

        // The edit of a base class explains it too.
        head().put("p/Base", "src/test/java/p/Base.java", true).supertypes("p/BTest", "p/Base");
        changes.clear();
        changed("src/test/java/p/Base.java");
        weakened.clear();
        weakened.put("src/test/java/p/Base.java", "modifiers");
        assertEquals(set(), select().wouldSelect().get(":test"));

        // Without a commit to compare with no edit is known.
        weakened.put(source, "modifiers");
        appendOnly = true;
        baseCommit = null;
        assertEquals(set("p.ATest", "p.BTest"), select().selectedTests().get(":test"));
        // A class that the graph did not take for a test at the baseline either: the recording ran it anyway.
        baseCommit = "b";
        base.tests.get(":test").remove("p.BTest");
        assertEquals(set("p.ATest", "p.BTest"), select().selectedTests().get(":test"));
    }

    private Selection full(String... codes) {
        Selection selection = select();
        assertEquals(set(codes), codes(selection), () -> selection.escalations().toString());
        assertEquals(Decision.FULL, selection.decision());
        return selection;
    }

    private static SortedSet<String> selected(Selection selection) {
        SortedSet<String> result = new TreeSet<>();
        selection.selectedTests().values().forEach(result::addAll);
        return result;
    }

    private static SortedSet<String> codes(Selection selection) {
        SortedSet<String> codes = new TreeSet<>();
        selection.escalations().forEach(reason -> codes.add(reason.code()));
        return codes;
    }

    @Test
    void nothingChanged() {
        Selection selection = scoped();
        assertEquals(Set.of(":it", ":test"), selection.selectedTests().keySet());
    }

    @Test
    void bodyChangeSelectsDependentTestsWithShortestPath() {
        head().body("p/A", "run()V", "2");
        changed(A);
        Reason reason = scoped("p.ATest").testReasons().get("p.ATest");
        assertEquals("DEPENDENCY_CHANGED", reason.code());
        assertEquals(List.of("class:p/A", "test:p.ATest"), reason.path());
    }

    @Test
    void coverageFindsWhatTheStaticGraphDoesNot() {
        coverage.put("p.WebTest", set("p/A"));
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest", "p.WebTest");
    }

    @Test
    void commentChangeAffectsNothing() {
        changed(A);
        scoped();
    }

    @Test
    void edgesOfTheBaseGraphCountForDeletedCode() {
        base.production("p/Gone", "x()V=1").uses("p/BTest", "p/Gone");
        head().remove("p/Gone");
        base.uses("p/B", "p/Gone");
        changes.add(new ChangedFile("src/main/java/p/Gone.java", Status.DELETED));
        assertEquals(set("p.BTest"), selectedByImpact(select()));
    }

    private static SortedSet<String> selectedByImpact(Selection selection) {
        return new TreeSet<>(selection.testReasons().keySet());
    }

    @Test
    void newImplementationReachesCallersOfItsInterface() {
        base.production("p/Port").interfaceType("p/Port").uses("p/B", "p/Port")
                .edge("class:p/B", "dispatch:p/Port", "dispatch");
        head().production("p/Impl", "run()V=1").uses("p/A", "p/Impl")
                .edge("dispatch:p/Port", "class:p/Impl", "dispatch");
        changes.add(new ChangedFile("src/main/java/p/Impl.java", Status.ADDED));
        scoped("p.ATest", "p.BTest");
    }

    @Test
    void killSwitchDoesNotAffectNaturalDecision() {
        killSwitch = "Tripped.";
        head().body("p/A", "run()V", "2");
        changed(A);
        Selection selection = full("KILLSWITCH_ACTIVE");
        assertEquals(Decision.SCOPED, selection.naturalDecision());
        assertEquals(set("p.ATest", "p.BTest", "p.WebTest"), selected(selection));
        assertEquals(set("p.ATest"), selection.wouldSelect().get(":test"));
        assertEquals(set(), selection.wouldSelect().get(":it"));
    }

    @Test
    void forcedAndShadowRunsKeepTheNaturalDecision() {
        forceFull = true;
        shadow = true;
        assertEquals(Decision.SCOPED, full("FORCED", "SHADOW_MODE").naturalDecision());
    }

    @Test
    void baselineProblemsRunEverything() {
        noBaseline = true;
        baselineProblems.add(new Reason("BASELINE_UNSEALED", "", "No seal.", List.of()));
        Selection selection = full("BASELINE_UNSEALED");
        assertEquals(Decision.FULL, selection.naturalDecision());
        assertEquals(selection.selectedTests(), selection.wouldSelect());
        assertEquals(set("p.ATest", "p.BTest", "p.WebTest"), selected(selection));
        baselineProblems.clear();
        full("BASELINE_MISSING");
    }

    @Test
    void policyPathEscalatesForOldAndNewName() {
        changes.add(new ChangedFile("build.gradle", Status.DELETED));
        assertEquals("file:build.gradle", full("POLICY_PATH", "UNMAPPED_FILE").escalations().getFirst().subject());
        changes.clear();
        changed(A);
        alwaysFull.add("**/p/A.java");
        full("POLICY_PATH");
        alwaysFull.set(0, "**/p/Z.java");
        scoped();
    }

    @Test
    void baselineFilesAreExemptFromEveryRule() {
        changed(".test-gate/baseline/graph.json");
        alwaysFull.add("**/*.json");
        scoped();
        changed(".test-gate/other.json");
        full("POLICY_PATH", "UNMAPPED_FILE");
    }

    @Test
    void unmappedFileEscalatesUnlessDeclaredOrIgnored() {
        changed("data/x.bin");
        full("UNMAPPED_FILE");
        ignored.add("data/**");
        scoped();
        ignored.clear();
        head().files.add("data/x.bin");
        scoped();
    }

    @Test
    void fileOfAnUnrelatedProjectIsNoReasonForAFullRun() {
        changed("elsewhere/src/main/java/x/X.java");
        changes.add(new ChangedFile("elsewhere/src/main/java/x/New.java", Status.ADDED));
        Selection selection = scoped();
        assertEquals(List.of("elsewhere/src/main/java/x/New.java", "elsewhere/src/main/java/x/X.java"),
                selection.ignoredChanges());

        // The user can name any file. One that is gone may have been read before.
        alwaysFull.add("elsewhere/shared/**");
        changed("elsewhere/shared/A.java");
        changes.add(new ChangedFile("elsewhere/src/main/java/x/Gone.java", Status.DELETED));
        Selection full = full("POLICY_PATH", "UNMAPPED_FILE");
        assertEquals(Set.of("file:elsewhere/shared/A.java", "file:elsewhere/src/main/java/x/Gone.java"),
                full.escalations().stream().map(Reason::subject).collect(Collectors.toSet()));
        assertEquals(selection.ignoredChanges(), full.ignoredChanges());
    }

    /** The graph knows the class, but not what else the build makes of its source. */
    @Test
    void sourceThatTheBuildAlsoUsesInAnotherWayRunsEverything() {
        base.put("read/Word", "src/main/java/read/Word.java", false);
        changed("src/main/java/read/Word.java");
        Reason reason = full("UNMAPPED_FILE").escalations().iterator().next();
        assertTrue(reason.message().contains("does more with the sources of that project than compile them"),
                reason.message());
        ignored.add("src/main/java/read/**");
        assertEquals(List.of("src/main/java/read/Word.java"), select().ignoredChanges());
    }

    /** A test that reads a file of another project selects it as for every other file. */
    @Test
    void fileOfAnUnrelatedProjectStillSelectsTheTestsThatReadIt() {
        readers.put("p.WebTest", List.of("elsewhere/src/**"));
        changed("elsewhere/src/main/java/x/X.java");
        assertEquals("SOURCE_READING_TEST", scoped("p.WebTest").testReasons().get("p.WebTest").code());
    }

    /** What the graph or the inventory knows takes part in the tests, whatever the build says about its directory. */
    @Test
    void knownFileInTheDirectoryOfAnUnrelatedProjectCountsAsEveryOther() {
        base.unanalyzable.put("elsewhere/x.gsp", "bad syntax");
        changed("elsewhere/x.gsp");
        full("UNANALYZABLE_FILE");
        changes.clear();
        changed("elsewhere/data.txt");
        sources.put("elsewhere/data.txt", new FileContent("digest", null, null));
        full("UNMAPPED_FILE");
        sources.clear();
        scoped();
    }

    @Test
    void familyComparesBothDirectionsThroughNestedSupertypesInterfacesAndAnnotations() {
        base.production("p/Base").supertypes("p/ATest", "p/Base")
                .production("p/Base$Cases").supertypes("p/Base$Cases", "p/Contract")
                .production("p/Contract", "one()V=1").interfaceType("p/Contract").annotate("p/Contract", "p/Label")
                .production("p/Label").annotate("p/Label", "p/Meta").production("p/Meta");
        var before = base.data("b");
        head().body("p/Contract", "one()V", "2");
        TestFamily body = new TestFamily("p.ATest", before, head().data(null));
        assertTrue(body.sameShapes());
        assertEquals(false, body.sameBodies());
        head().remove("p/Meta");
        var after = head().data(null);
        for (TestFamily family : List.of(new TestFamily("p.ATest", before, after),
                new TestFamily("p.ATest", after, before))) {
            assertEquals(false, family.sameShapes());
            assertEquals(false, family.sameBodies());
        }
    }

    @Test
    void documentationIsIgnoredOutsideOfSourceDirectories() {
        changed("README.md");
        changed("docs/guide.adoc");
        changed("LICENSE");
        changed(".gitignore");
        scoped();
        changed("src/main/resources/help.md");
        sources.put("src/main/resources/help.md", new FileContent("digest", null, null));
        full("UNMAPPED_FILE");
    }

    /** No listing of Git shows a file that it ignores, so the message says where the change comes from. */
    @Test
    void changedFileThatNoCommitContainsSaysWhatItWasComparedWith() {
        String local = "src/main/resources/x.local";
        localFiles.add(local);
        assertEquals(List.of(), scoped().changedFiles());

        changed(local);
        Selection changed = full("UNMAPPED_FILE");
        assertEquals("Nothing is known about what depends on " + local + ". The checked-out commit does not contain "
                + "this path. The gate compares it with the baseline inventory. If the build generates it, "
                + "let it write the same content each time. policy.ignored may name it only if no production code "
                + "depends on what changes in it.", changed.escalations().getFirst().message());
        assertEquals(List.of(local), changed.changedFiles());
        localFiles.clear();
        assertEquals("Nothing is known about what depends on " + local + ".",
                full("UNMAPPED_FILE").escalations().getFirst().message());

        ignored.add("**/*.local");
        assertEquals(List.of(local), scoped().changedFiles());
    }

    /** Skipped tests ran no code, so nothing says which change lets them run. */
    @Test
    void classWhoseTestsWereAllSkippedRunsWithAnyChange() {
        inventory.get(":test").put("p.BTest", new TestCounts(2, 2, 0, new TreeMap<>(), new TreeMap<>()));
        coverage.put("p.BTest", set());
        scoped();
        changed("README.md");
        Selection selection = scoped("p.BTest");
        assertEquals("NO_COVERAGE", selection.testReasons().get("p.BTest").code());
        assertEquals("The baseline skipped every test of it, so it does not say what they depend on.",
                selection.testReasons().get("p.BTest").message());

        inventory.get(":test").put("p.BTest", new TestCounts(2, 1, 0, new TreeMap<>(), new TreeMap<>()));
        scoped();
    }

    @Test
    void staleClassesOfDeletedSourceEscalate() {
        changes.add(new ChangedFile(A, Status.DELETED));
        full("UNMAPPED_FILE");
    }

    @Test
    void testThatReadsAnIgnoredFileIsSelected() {
        base.edge("class:p/BTest", "file:README.md", "reads");
        changed("README.md");
        scoped("p.BTest");
    }

    @Test
    void testThatReadsClassFilesIsSelectedForEveryChangedClass() {
        base.edge("class:p/BTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        scoped();
        changed("README.md");
        scoped();

        head().body("p/A", "run()V", "2");
        changed(A);
        Reason reason = scoped("p.ATest", "p.BTest").testReasons().get("p.BTest");
        assertEquals("DEPENDENCY_CHANGED", reason.code());
        assertEquals("It reads the classes of the project, and p.A changed.", reason.message());
        assertEquals(List.of("class:p/A", NodeIds.PROJECT_CLASSES, "class:p/BTest", "test:p.BTest"), reason.path());
    }

    /**
     * The digests of a class leave out what a reader of the class file still sees, such as the line numbers. So the
     * file counts, whatever became of its classes.
     */
    @Test
    void testThatReadsClassFilesIsSelectedForAChangeThatLeavesTheClassesAlike() {
        base.edge("class:p/BTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        changed(A);
        Reason reason = scoped("p.BTest").testReasons().get("p.BTest");
        assertEquals("DEPENDENCY_CHANGED", reason.code());
        assertEquals("It reads the classes of the project, and " + A + " changed.", reason.message());
        assertEquals(List.of("file:" + A, NodeIds.PROJECT_CLASSES, "class:p/BTest", "test:p.BTest"), reason.path());
    }

    /** A known limit: a reader that lists resources. Pages stand for their file and are no classes for the gate. */
    @Test
    void testThatReadsClassFilesIsNotSelectedForResourcesAndPages() {
        base.edge("class:p/BTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS)
                .edge("class:gsp_order_show", "file:" + SHOW, "gsp-class").put("gsp_order_show", null, false, "run()V=1");
        base.files.addAll(List.of("src/main/resources/messages.properties", SHOW));
        changed("src/main/resources/messages.properties");
        changed(SHOW);
        head().body("gsp_order_show", "run()V", "2");
        scoped();
    }

    @Test
    void testThatReadsClassFilesIsSelectedForAnAddedClass() {
        base.edge("class:p/BTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        head().production("p/New", "run()V=1").edge("class:p/A", "class:p/New", "type");
        changes.add(new ChangedFile("src/main/java/p/New.java", Status.ADDED));
        assertEquals(List.of("class:p/New", NodeIds.PROJECT_CLASSES, "class:p/BTest", "test:p.BTest"),
                scoped("p.ATest", "p.BTest").testReasons().get("p.BTest").path());
    }

    @Test
    void testThatReadsClassFilesIsSelectedForADeletedClass() {
        base.production("p/Unused", "run()V=1").edge("class:p/A", "class:p/Unused", "type")
                .edge("class:p/BTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        head().remove("p/Unused");
        changes.add(new ChangedFile("src/main/java/p/Unused.java", Status.DELETED));
        Reason reason = scoped("p.ATest", "p.BTest").testReasons().get("p.BTest");
        assertEquals("It reads the classes of the project, and p.Unused changed.", reason.message());
        assertEquals(List.of("class:p/Unused", NodeIds.PROJECT_CLASSES, "class:p/BTest", "test:p.BTest"),
                reason.path());
    }

    @Test
    void testThatStartsToReadClassFilesIsSelected() {
        head().edge("class:p/WebTest", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS).body("p/B", "run()V", "2");
        changed("src/main/java/p/B.java");
        scoped("p.BTest", "p.WebTest");
    }

    @Test
    void classThatReadsClassFilesAtBootEscalatesEveryChangedClass() {
        base.edge("class:p/A", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        boot.put("p/A", set("<init>()V"));
        scoped();
        changed("README.md");
        scoped();

        head().body("p/B", "run()V", "2");
        changed("src/main/java/p/B.java");
        Reason reason = full("BOOT_READS_CLASSES").escalations().getFirst();
        assertEquals("class:p/A", reason.subject());
        assertEquals("p.A reads the classes of the project and ran while a shared context booted or helped compute "
                + "a result that a framework keeps. p.B changed.",
                reason.message());
        assertEquals(List.of("class:p/B", NodeIds.PROJECT_CLASSES, "class:p/A"), reason.path());

        escalateOnBoot = false;
        assertEquals("BOOT_READS_CLASSES",
                scoped("p.ATest", "p.BTest", "p.WebTest").testReasons().get("p.WebTest").code());
        boot.clear();
        scoped("p.ATest", "p.BTest");
    }

    @Test
    void classThatReadsClassFilesAtBootEscalatesAChangeThatLeavesTheClassesAlike() {
        base.edge("class:p/A", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        boot.put("p/A", set("<init>()V"));
        changed("src/main/java/p/B.java");
        Reason reason = full("BOOT_READS_CLASSES").escalations().getFirst();
        assertEquals("p.A reads the classes of the project and ran while a shared context booted or helped compute "
                + "a result that a framework keeps. "
                + "src/main/java/p/B.java changed.", reason.message());
        assertEquals(List.of("file:src/main/java/p/B.java", NodeIds.PROJECT_CLASSES, "class:p/A"), reason.path());
    }

    @Test
    void sourceReadingTestIsSelectedForWatchedPaths() {
        readers.put("p.WebTest", List.of("docs/**"));
        changed("docs/guide.md");
        assertEquals("SOURCE_READING_TEST", scoped("p.WebTest").testReasons().get("p.WebTest").code());
        changes.clear();
        changed("README.md");
        scoped();
        readers.put("p.Typo", List.of("**"));
        assertThrows(IllegalArgumentException.class, this::select);
    }

    @Test
    void unanalyzableFileEscalatesWhenItChanges() {
        base.unanalyzable.put("views/x.gsp", "bad syntax");
        changed("views/x.gsp");
        full("UNANALYZABLE_FILE");
    }

    @Test
    void unchangedUnanalyzableFileMayDependOnAnyChange() {
        base.unanalyzable.put("views/x.gsp", "bad syntax");
        base.edge("class:p/BTest", "file:views/x.gsp", "view");
        scoped();
        head().body("p/A", "run()V", "2");
        changed(A);
        assertTrue(scoped("p.ATest", "p.BTest").testReasons().get("p.BTest").message().contains("cannot be analyzed"));
    }

    @Test
    void fileWithUnknownUsersEscalatesOnlyThroughItsOwnDependencies() {
        base.files.add("views/part.html");
        base.unknownUsers.put("views/x.html", "nobody names it");
        base.edge("class:p/BTest", "file:views/x.html", "view");
        base.edge("class:p/Warmer", "file:views/x.html", "view");
        base.edge("file:views/x.html", "file:views/part.html", "template");
        boot.put("p/Warmer", set("run()V"));
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest");
        changed("views/part.html");
        full("BOOT_VIEW_CHANGED");
        changes.clear();
        boot.remove("p/Warmer");
        changed("views/x.html");
        full("UNANALYZABLE_FILE");
    }

    @Test
    void lookupInAMethodThatDidNotRunAtBootStaysScoped() {
        base.files.add("templates/mail.html");
        base.edge("class:p/B", "file:templates/mail.html", "view-dynamic@render(I)V");
        base.uses("p/A", "p/B");
        boot.put("p/A", set("warmUp()V"));
        boot.put("p/B", set("<init>()V", "check()V"));
        changed("templates/mail.html");
        // ATest ran A, and no test gets from there to the template without running B.
        scoped("p.BTest");
        boot.remove("p/B");
        scoped("p.BTest");
        bodyChanges = BodyChanges.GRAPH;
        scoped("p.ATest", "p.BTest");
        for (String method : List.of("render(I)V", "*")) {
            boot.put("p/B", set("<init>()V", method));
            full("BOOT_VIEW_CHANGED");
        }
        boot.put("p/B", set());
        full("BOOT_VIEW_CHANGED");
    }

    @Test
    void weakenedTestEscalates() {
        weakened.put("src/test/java/p/ATest.java", "test() changed.");
        full("TEST_WEAKENED");
    }

    @Test
    void appendedTestIsSelected() {
        head().shape("p/ATest", "2").body("p/ATest", "more()V", "1");
        changed("src/test/java/p/ATest.java");
        assertEquals("TEST_CHANGED", scoped("p.ATest").testReasons().get("p.ATest").code());
    }

    @Test
    void changedNestedClassAndBaseClassSelectTheTest() {
        base.put("p/ATest$Inner", "src/test/java/p/ATest.java", true, "t()V=1");
        base.put("p/Base", "src/test/java/p/Base.java", true, "t()V=1").uses("p/BTest", "p/Base");
        head().body("p/ATest$Inner", "t()V", "2").body("p/Base", "t()V", "2");
        scoped("p.ATest", "p.BTest");
    }

    @Test
    void missingOutputOfASuiteMemberTriggersACompleteRun() {
        base.test(":test", "p/MemberTest");
        inventory.get(":test").put("p.ATest", new TestCounts(1, 0, 0,
                new TreeMap<>(Map.of("p.MemberTest", new TreeMap<>(Map.of("test()", 1)))), new TreeMap<>()));
        head().remove("p/MemberTest");
        Selection selection = full("TEST_DISCOVERY_CHANGED");
        assertEquals(set("p.ATest", "p.BTest"), selection.selectedTests().get(":test"));
    }

    @Test
    void newTestIsSelectedAndDeletedTestIsNot() {
        head().test(":test", "p/NewTest").remove("p/BTest");
        appendOnly = false;
        changes.add(new ChangedFile("src/test/java/p/BTest.java", Status.DELETED));
        weakened.put("src/test/java/p/BTest.java", "it was deleted or renamed.");
        Selection selection = scoped("p.NewTest");
        assertEquals("NEW_TEST", selection.testReasons().get("p.NewTest").code().replace("TEST_CHANGED", "NEW_TEST"));
        coverage.remove("p.WebTest");
        assertEquals("NO_COVERAGE", scoped("p.NewTest", "p.WebTest").testReasons().get("p.WebTest").code());
    }

    @Test
    void classThatTheRecordingProvedToBeNoTestIsNotSelectedUntilItsShapeChanges() {
        base.put("p/Base", "src/test/java/p/Base.java", true).test(":test", "p/Undecided", "p/A")
                .supertypes("p/Undecided", "p/Base");
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest");
        forceFull = true;
        assertEquals(set("p.ATest", "p.BTest"), select().selectedTests().get(":test"));
        forceFull = false;
        head().shape("p/Undecided", "2");
        assertEquals(new TreeMap<>(), scoped("p.ATest", "p.Undecided").mayNotRun());
        head().shape("p/Undecided", "shape").shape("p/Base", "2");
        assertEquals(new TreeMap<>(), scoped("p.ATest", "p.Undecided").mayNotRun());
    }

    /**
     * A baseline that can be read and may not narrow the run takes no class out of it. It still says which class the
     * recording found no test in, so that a complete run does not fail for a class that a task leaves out by its tag.
     */
    @Test
    void baselineThatMayNotNarrowTheRunSaysWhichClassNeedsNoResult() {
        base.test(":test", "p/Undecided");
        baseCommit = null;
        baselineProblems.add(new Reason("BASELINE_UNSEALED", "", "No seal.", List.of()));
        head().body("p/A", "run()V", "2");
        changed(A);
        Selection selection = full("BASELINE_UNSEALED");
        assertEquals(set("p.ATest", "p.BTest", "p.Undecided"), selection.selectedTests().get(":test"));
        assertEquals(selection.selectedTests(), selection.wouldSelect());
        assertEquals(set("p.Undecided"), selection.mayNotRun().get(":test"));
        head().shape("p/Undecided", "2");
        assertEquals(new TreeMap<>(), select().mayNotRun());
    }

    @Test
    void bodyChangeOfAClassWithoutTestsSelectsItButDoesNotExpectIt() {
        base.test(":test", "p/Factory");
        head().body("p/Factory", "test()V", "2");
        assertEquals(set("p.Factory"), scoped("p.Factory").mayNotRun().get(":test"));
    }

    @Test
    void declaredSourceFileStartsTheWalkAlthoughItsClassesAreTheSame() {
        base.edge("class:p/BTest", "file:" + A, "view");
        changed(A);
        scoped();
        base.files.add(A);
        scoped("p.BTest");
    }

    @Test
    void unusedNestedClassIsDiscoverable() {
        head().production("p/A$Extra").edge("class:p/A", "class:p/A$Extra", "nest");
        full("DISCOVERABLE_CLASS");
    }

    @Test
    void testThatOnlyTheRecordingKnowsCanBeSelected() {
        base.put("p/Feature", "src/test/java/p/Feature.java", true, "x()V=1");
        ran(":test", "p.Feature");
        coverage.put("p.Feature", set("p/A"));
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest", "p.Feature");
        ran(":test", "some scenario");
        full("UNMAPPED_TEST");
    }

    @Test
    void newTestTaskEscalatesAndSoDoesAMissingOne() {
        head().test(":smoke", "p/ATest");
        full("NEW_TEST_TASK");
        head = base.copy();
        head.tests.remove(":it");
        full("TEST_TASK_MISSING");
    }

    @Test
    void emptyNewTaskIsFine() {
        head().tests.put(":smoke", new TreeSet<>());
        scoped();
    }

    @Test
    void canaryIsAlwaysSelectedAndMustExist() {
        canaries.add("p.WebTest");
        assertEquals("CANARY", scoped("p.WebTest").testReasons().get("p.WebTest").code());
        canaries.add("p.Typo");
        assertThrows(IllegalArgumentException.class, this::select);
    }

    /** Nothing says what the text depends on, so it runs also without a change, or with one of something else. */
    @Test
    void aTestThatCompilesAClassOfTheProjectAlwaysRuns() {
        compilingTests.add("p.WebTest");
        Reason reason = scoped("p.WebTest").testReasons().get("p.WebTest");
        assertEquals("COMPILES_PROJECT_CLASS", reason.code());
        assertEquals("In the recording it compiled another version of a class of the project at run time, or ran one. "
                + "What that version depends on is not known, so the test runs each time.", reason.message());
        assertEquals(List.of("test:p.WebTest"), reason.path());
        head().body("p/A", "run()V", "2");
        assertEquals("COMPILES_PROJECT_CLASS",
                scoped("p.ATest", "p.WebTest").testReasons().get("p.WebTest").code());
        // It is gone, or a rename gave it another name.
        compilingTests.add("p.Deleted");
        scoped("p.ATest", "p.WebTest");
    }

    @Test
    void changedBootMethodEscalatesAndOtherMethodDoesNot() {
        boot.put("p/A", set("<init>()V", "boot()V"));
        head().body("p/A", "run()V", "2");
        scoped("p.ATest");
        head().body("p/A", "boot()V", "2");
        Reason reason = full("BOOT_METHOD_CHANGED").escalations().getFirst();
        assertEquals("p.A.boot()V changed. It ran while a shared context booted or helped compute a result that a "
                + "framework keeps. That includes code that completes such a result later, as a future does.",
                reason.message());
        assertEquals(List.of("file:" + A, "class:p/A"), reason.path());
    }

    @Test
    void unknownBootMethodsEscalateOnAnyChange() {
        boot.put("p/A", set("*"));
        head().body("p/A", "run()V", "2");
        assertTrue(full("BOOT_METHOD_CHANGED").escalations().getFirst().message().contains("framework keeps"));
    }

    private void bootIn(String task, String type, String... methods) {
        boot.computeIfAbsent(type, key -> new TreeSet<>()).addAll(set(methods));
        taskBoot.computeIfAbsent(task, key -> new TreeMap<>()).put(type, set(methods));
    }

    /** The tests of the other task run in other JVMs, and none of their contexts ran the method. */
    @Test
    void changeAtTheBootOfOneTaskRunsThatTaskAndWhatTheChangeReachesInOthers() {
        base.test(":it", "p/OtherWebTest");
        ran(":it", "p.OtherWebTest");
        coverage.put("p.OtherWebTest", set("p/OtherWebTest"));
        bootIn(":it", "p/A", "<init>()V", "boot()V");
        bootIn(":test", "p/A", "<init>()V");
        head().body("p/A", "boot()V", "2");
        changed(A);
        Selection selection = scoped("p.ATest", "p.WebTest", "p.OtherWebTest");
        assertEquals("BOOT_METHOD_CHANGED", selection.testReasons().get("p.OtherWebTest").code());
        assertTrue(selection.testReasons().get("p.OtherWebTest").message().startsWith("All tests of :it run. p.A.boot()V"));

        head().shape("p/A", "2");
        full("BOOT_METHOD_CHANGED", "BOOT_SHAPE_CHANGED");
        taskBoot.get(":test").clear();
        scoped("p.ATest", "p.WebTest", "p.OtherWebTest");

        bootIn(":test", "p/A", "boot()V");
        full("BOOT_METHOD_CHANGED", "BOOT_SHAPE_CHANGED");
        // Nothing is known about the contexts of a task.
        taskBoot.remove(":test");
        full("BOOT_METHOD_CHANGED", "BOOT_SHAPE_CHANGED");
    }

    @Test
    void differentTasksCanBeAffectedByDifferentChanges() {
        bootIn(":it", "p/A", "boot()V");
        bootIn(":test", "p/B", "run()V");
        head().body("p/A", "boot()V", "2");
        scoped("p.ATest", "p.WebTest");
        head().body("p/B", "run()V", "2");
        full("BOOT_METHOD_CHANGED", "BOOT_METHOD_CHANGED");
    }

    /** Frameworks can see the class in the contexts of every task, and any test can depend on a static initializer. */
    @Test
    void otherStartupRulesStillRunEveryTask() {
        base.production("p/A", "<init>()V=1", "run()V=1", "boot()V=1", "<clinit>()V=1");
        bootIn(":it", "p/A", "boot()V");
        bootIn(":test", "p/B");
        taskBoot.get(":test").clear();
        initialized.add("p/A");
        head().body("p/A", "boot()V", "2").body("p/A", "<clinit>()V", "2");
        full("INITIALIZER_CHANGED");
    }

    @Test
    void pageThatRanAtTheBootOfOneTaskRunsThatTask() {
        addViews();
        base.test(":it", "p/OtherWebTest");
        ran(":it", "p.OtherWebTest");
        coverage.put("p.OtherWebTest", set("p/OtherWebTest"));
        boot.clear();
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "gsp_order_row", "run()V");
        changed(ROW);
        Selection selection = select();
        assertEquals(List.of(), selection.escalations());
        assertEquals(set("p.OtherWebTest", "p.WebTest"), selection.selectedTests().get(":it"));
        assertTrue(!selection.selectedTests().get(":test").contains("p.ATest"));
    }

    /** The controller refers to the page, and ran in a test and at the start of a context that did not render it. */
    @Test
    void pageThatRanAtTheBootOfOneTaskSelectsInOthersOnlyWhatRenderedIt() {
        addViews();
        base.test(":it", "p/OtherWebTest");
        ran(":it", "p.OtherWebTest");
        coverage.put("p.OtherWebTest", set("p/OtherWebTest"));
        coverage.put("p.ATest", set("p/ATest", CONTROLLER));
        coverage.put("p.BTest", set("p/BTest", "gsp_order_row"));
        contextTests.add("p.ATest");
        boot.clear();
        bootIn(":test", CONTROLLER, "<init>()V", "show()V");
        bootIn(":it", "gsp_order_row", "run()V");
        changed(ROW);
        assertEquals(set("p.BTest"), select().selectedTests().get(":test"));
        assertEquals(set("p.OtherWebTest", "p.WebTest"), select().selectedTests().get(":it"));

        // It also runs at the start of a context of the task, so nothing is left to decide.
        bootIn(":test", "gsp_order_row", "run()V");
        full("BOOT_VIEW_CHANGED");
        // Only its constructor: that is no reason for the whole task, and the recording does not decide either.
        boot.remove("gsp_order_row");
        bootIn(":it", "gsp_order_row", "run()V");
        bootIn(":test", "gsp_order_row", "<init>()V");
        full("BOOT_VIEW_CHANGED");

        bodyChanges = BodyChanges.GRAPH;
        taskBoot.get(":test").remove("gsp_order_row");
        assertEquals(set("p.ATest", "p.BTest"), select().selectedTests().get(":test"));
    }

    @Test
    void readerOfClassesAtTheBootOfOneTaskRunsThatTask() {
        base.production("p/Reader", "<init>()V=1").edge("class:p/Reader", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/Reader", "<init>()V");
        head().body("p/B", "run()V", "2");
        Selection selection = scoped("p.BTest", "p.WebTest");
        assertEquals("BOOT_READS_CLASSES", selection.testReasons().get("p.WebTest").code());
    }

    /**
     * ATest ran the initializer of Tax, which gets its value from Parser over Tables. The other tests use the value and
     * ran neither of them. Parser is startup code of the other task, so without the tasks all tests would run.
     */
    @Test
    void startupCodeOfOneTaskSelectsWhoeverUsesStaticStateMadeWithItInOthers() {
        base.production("p/Parser", "run()V=1").production("p/Tables", "run()V=1")
                .production("p/Tax", "run()V=1", "<clinit>()V=1").production("p/Format", "run()V=1")
                .production("p/Rates").uses("p/Tables", "p/Parser").uses("p/Tax", "p/Tables").uses("p/Format", "p/Tax")
                .uses("p/A", "p/Tax").uses("p/B", "p/Rates").uses("p/Rates", "p/Tax")
                .test(":test", "p/TaxTest", "p/Tax").test(":test", "p/FormatTest", "p/Format").test(":test", "p/FarTest");
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/Parser", "p/Tables", "p/Tax"));
        coverage.put("p.TaxTest", set("p/TaxTest", "p/Tax"));
        coverage.put("p.FormatTest", set("p/FormatTest", "p/Format"));
        coverage.put("p.FarTest", set("p/FarTest"));
        List.of("p.TaxTest", "p.FormatTest", "p.FarTest").forEach(test -> ran(":test", test));
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/Parser", "run()V");
        head().body("p/Parser", "run()V", "2");
        Selection selection = scoped("p.ATest", "p.BTest", "p.FormatTest", "p.TaxTest", "p.WebTest");
        assertEquals(List.of("class:p/Parser", "class:p/Tables", "class:p/Tax", "test:p.FormatTest"),
                selection.testReasons().get("p.FormatTest").path());

        // Tax calls Tables through an interface.
        head = null;
        base.production("p/Lookup").supertypes("p/Tables", "p/Lookup").production("p/Tax", "run()V=1", "<clinit>()V=1")
                .uses("p/Tax", "p/Lookup");
        head().body("p/Parser", "run()V", "2");
        scoped("p.ATest", "p.BTest", "p.FormatTest", "p.TaxTest", "p.WebTest");

        // Tax calls Tables.load(), which Tables inherits, so nothing of Tables itself runs.
        head = null;
        base.production("p/BaseTables", "run()V=1").supertypes("p/Tables", "p/BaseTables").uses("p/Tables", "p/BaseTables")
                .uses("p/BaseTables", "p/Parser");
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/BaseTables", "p/Parser", "p/Tax"));
        head().body("p/Parser", "run()V", "2");
        scoped("p.ATest", "p.BTest", "p.FormatTest", "p.TaxTest", "p.WebTest");

        // Another test made an object of Tables, and that does not change it.
        coverage.put("p.OtherTest", set("p/OtherTest", "p/Tables"));
        base.test(":test", "p/OtherTest");
        ran(":test", "p.OtherTest");
        head = null;
        head().body("p/Parser", "run()V", "2");
        scoped("p.ATest", "p.BTest", "p.FormatTest", "p.OtherTest", "p.TaxTest", "p.WebTest");
        coverage.put("p.OtherTest", set("p/OtherTest"));

        // The context of the other task ran nothing of it, but reads all classes.
        var boots = new TreeMap<>(boot);
        boot.clear();
        taskBoot.get(":it").clear();
        base.production("p/Reader", "<init>()V=1").edge("class:p/Reader", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        bootIn(":it", "p/Reader", "<init>()V");
        head = null;
        head().body("p/Parser", "run()V", "2");
        scoped("p.ATest", "p.BTest", "p.FormatTest", "p.TaxTest", "p.WebTest");
        boot.clear();
        taskBoot.get(":it").clear();
        boots.forEach((type, methods) -> bootIn(":it", type, methods.toArray(String[]::new)));

        // No test shows that the value came from there: the one that ran the initializer did not run Tables.
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/Parser", "p/Tax"));
        coverage.put("p.FarTest", set("p/FarTest", "p/Tables"));
        scoped("p.ATest", "p.FarTest", "p.WebTest");
    }

    /** Only the other task made an Envelope at boot, so nothing shows that Csv of this one can see Row through it. */
    @Test
    void whatRanAtTheBootOfAnyTaskSelectsAllContextTestsThatAreConnected() {
        base.production("p/Row").production("p/Envelope", "<init>()V=1").production("p/Csv", "<init>()V=1")
                .uses("p/Envelope", "p/Row").uses("p/Csv", "p/Envelope").test(":test", "p/CsvTest", "p/Csv");
        ran(":test", "p.CsvTest");
        coverage.put("p.CsvTest", set("p/CsvTest"));
        contextTests.add("p.CsvTest");
        bootIn(":it", "p/Envelope", "<init>()V");
        bootIn(":test", "p/Csv", "<init>()V");
        head().shape("p/Row", "2");
        scoped("p.CsvTest");
    }

    /** The bean Header lists the members of Row when a context of :test starts, and that runs nothing of Row. */
    @Test
    void startupCodeOfOneTaskSelectsTheContextTestsOfAnotherWhoseStartRefersToIt() {
        base.production("p/Row", "<init>()V=1").production("p/Header", "<init>()V=1").uses("p/Header", "p/Row")
                .test(":test", "p/CsvTest");
        ran(":test", "p.CsvTest");
        coverage.put("p.CsvTest", set("p/CsvTest"));
        contextTests.add("p.CsvTest");
        bootIn(":it", "p/Row", "<init>()V");
        bootIn(":test", "p/Header", "<init>()V");
        head().shape("p/Row", "2");
        Reason reason = scoped("p.CsvTest", "p.WebTest").testReasons().get("p.CsvTest");
        assertEquals("It uses a shared context. p.Header ran at the start of one and depends on p.Row, which "
                + "changed.", reason.message());
        assertEquals(List.of("class:p/Row", "class:p/Header", "test:p.CsvTest"), reason.path());
        bodyChanges = BodyChanges.GRAPH;
        scoped("p.CsvTest", "p.WebTest");
        bodyChanges = BodyChanges.RECORDED;

        // Another change that also gets to Header, from a class that no context ran.
        head = null;
        base.production("p/Address").uses("p/Header", "p/Address");
        head().shape("p/Row", "2").shape("p/Address", "2");
        scoped("p.CsvTest", "p.WebTest");

        // An earlier test of :test can have made a static value with it that Header reads.
        head = null;
        head().body("p/Row", "<init>()V", "2");
        scoped("p.CsvTest", "p.WebTest");

        // No context ran Row, and only the one of :it reads all classes.
        head = null;
        boot.clear();
        taskBoot.clear();
        base.production("p/Reader", "<init>()V=1").edge("class:p/Reader", NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS);
        bootIn(":it", "p/Reader", "<init>()V");
        bootIn(":test", "p/Header", "<init>()V");
        head().shape("p/Row", "2");
        scoped("p.CsvTest", "p.WebTest");

        // Nothing connected with the change ran in the context of :test.
        taskBoot.get(":test").clear();
        scoped("p.WebTest");
    }

    /** A condition can have disabled the class with something that the context made at its start. */
    @Test
    void startupCodeOfATaskSelectsItsClassesWithoutTestsInTheRecordingToo() {
        base.test(":it", "p/Undecided");
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/B", "run()V");
        head().body("p/B", "run()V", "2");
        Selection selection = scoped("p.BTest", "p.Undecided", "p.WebTest");
        assertEquals(set("p.Undecided", "p.WebTest"), selection.selectedTests().get(":it"));
        assertEquals(Map.of(":it", set("p.Undecided")), selection.mayNotRun());
    }

    /** Both tasks look at the same classes, and each one has its own of them. */
    @Test
    void startupCodeOfATaskDoesNotSelectItsClassesInAnotherTask() {
        base.test(":it", "p/BTest").test(":it", "p/ATest");
        ran(":it", "p.ATest");
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/C", "run()V");
        base.production("p/C", "run()V=1");
        head().body("p/C", "run()V", "2");
        Selection selection = scoped("p.ATest", "p.BTest", "p.WebTest");
        // ATest ran in both tasks, and BTest only in the other one.
        assertEquals(set("p.ATest", "p.BTest", "p.WebTest"), selection.selectedTests().get(":it"));
        assertEquals(set(), selection.selectedTests().get(":test"));
        assertEquals(Map.of(":it", set("p.BTest")), selection.mayNotRun());

        // What is a reason for the class itself holds in each task.
        head().body("p/B", "run()V", "2");
        selection = scoped("p.ATest", "p.BTest", "p.WebTest");
        assertEquals(set("p.BTest"), selection.selectedTests().get(":test"));
        canaries.add("p.ATest");
        assertEquals("CANARY", select().testReasons().get("p.ATest").code());
        assertEquals(set("p.ATest", "p.BTest"), select().selectedTests().get(":test"));
    }

    @Test
    void startupCodeOfATaskDoesNotSelectWhatItsFilterLeavesOut() {
        base.test(":it", "p/Undecided").test(":it", "p/BTest");
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/C", "run()V");
        base.production("p/C", "run()V=1");
        head().body("p/C", "run()V", "2");
        SortedMap<String, String> filter = new TreeMap<>();
        testTasks.put(":it", new TestTaskSetup(filter, set(), List.of()));
        assertEquals(set("p.BTest", "p.Undecided", "p.WebTest"), select().selectedTests().get(":it"));
        filter.put("filter.excludePatterns", "[\"*BTest\"]");
        assertEquals(set("p.Undecided", "p.WebTest"), select().selectedTests().get(":it"));
        filter.put("filter.includePatterns", "[\"*WebTest\"]");
        assertEquals(set("p.WebTest"), select().selectedTests().get(":it"));
        // It can name a method.
        filter.put("filter.includePatterns", "[\"*WebTest\",\"*works\"]");
        assertEquals(set("p.Undecided", "p.WebTest"), select().selectedTests().get(":it"));
    }

    /** With this option the tests with a context stand for all that startup code can matter to. */
    @Test
    void startupCodeOfOneTaskSelectsAllContextTestsIfItDoesNotEscalate() {
        base.test(":it", "p/OtherWebTest");
        ran(":it", "p.OtherWebTest");
        coverage.put("p.OtherWebTest", set("p/OtherWebTest"));
        taskBoot.put(":test", new TreeMap<>());
        bootIn(":it", "p/B", "run()V");
        escalateOnBoot = false;
        head().body("p/B", "run()V", "2");
        scoped("p.BTest", "p.WebTest");
    }

    @Test
    void bootMethodWithoutDigestEscalates() {
        boot.put("p/A", set("unknown()V"));
        head().body("p/A", "run()V", "2");
        full("BOOT_METHOD_CHANGED");
    }

    @Test
    void shapeChangeEscalatesForBootClassAndItsSubtypes() {
        head().shape("p/A", "2");
        scoped("p.ATest");
        boot.put("p/B", set("<init>()V"));
        base.supertypes("p/B", "p/Middle").production("p/Middle").supertypes("p/Middle", "p/A");
        head = base.copy().shape("p/A", "2");
        Reason reason = full("BOOT_SHAPE_CHANGED").escalations().getFirst();
        assertEquals(List.of("file:" + A, "class:p/A", "class:p/Middle", "class:p/B"), reason.path());
    }

    @Test
    void shapeOfInterfaceUsedByBootClassEscalates() {
        boot.put("p/B", set("<init>()V"));
        base.production("p/Port").uses("p/B", "p/Port").uses("p/ATest", "p/Port");
        head().shape("p/Port", "2");
        scoped("p.ATest", "p.BTest");
        base.interfaceType("p/Port");
        head = base.copy().shape("p/Port", "2");
        full("BOOT_SHAPE_CHANGED");
    }

    @Test
    void shapeOfMetaAnnotationOnBootClassEscalates() {
        boot.put("p/B", set("<init>()V"));
        base.production("p/Meta").interfaceType("p/Meta").production("p/Composed").interfaceType("p/Composed")
                .annotate("p/Composed", "p/Meta").annotate("p/B", "p/Composed");
        head().shape("p/Meta", "2");
        full("BOOT_SHAPE_CHANGED");
    }

    @Test
    void frameworkVisibleClassEscalatesOnShapeOnly() {
        base.annotate("p/A", "org/springframework/stereotype/Service");
        head().body("p/A", "run()V", "2");
        scoped("p.ATest");
        head().shape("p/A", "2");
        full("FRAMEWORK_CLASS_CHANGED");
    }

    @Test
    void composedAnnotationAndFrameworkSupertypeAreVisible() {
        base.production("p/UseCase").annotate("p/UseCase", "org/springframework/stereotype/Component")
                .annotate("p/A", "p/UseCase");
        head().shape("p/A", "2");
        full("FRAMEWORK_CLASS_CHANGED");
        base.annotate("p/A").supertypes("p/A", "org/springframework/data/repository/Repository");
        head = base.copy().shape("p/A", "2");
        full("FRAMEWORK_CLASS_CHANGED");
    }

    /**
     * With a shared context, a library can act on its annotation by name. Without one, the annotation counts for what
     * it is composed of, and if nothing says what that is.
     */
    @Test
    void annotationOfALibraryCountsWithABootOrByWhatItIsComposedOf() throws IOException {
        base.annotate("p/A", "com/example/lib/Handler");
        head().shape("p/A", "2");
        library("com/example/lib/Handler", "java/lang/annotation/Documented");
        assertEquals("p.A was added, was deleted, or changed its shape, and frameworks can see it through "
                + "com.example.lib.Handler.", full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message());
        contextTests.clear();
        scoped("p.ATest");

        Files.delete(libraries.resolve("com/example/lib/Handler.class"));
        assertEquals("p.A was added, was deleted, or changed its shape, and frameworks can see it through "
                + "com.example.lib.Handler, which cannot be read from the class path of the tests that the gate was "
                + "given.",
                full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message());

        library("com/example/lib/Handler", "com/example/lib/Role");
        library("com/example/lib/Role", "com/example/lib/Handler", "org/springframework/stereotype/Component");
        assertEquals("p.A was added, was deleted, or changed its shape, and frameworks can see it through "
                + "org.springframework.stereotype.Component, which com.example.lib.Handler is composed of.",
                full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message());
    }

    /** A test class is no bean of a shared context, so only the composition of the annotation decides, boot or not. */
    @Test
    void annotationOfALibraryOnATestClassCountsByWhatItIsComposedOf() throws IOException {
        head().test(":test", "p/NewTest").annotate("p/NewTest", "com/example/lib/Marker");
        assertTrue(full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message()
                .endsWith("through com.example.lib.Marker, which cannot be read from the class path of the tests that "
                        + "the gate was given."));
        library("com/example/lib/Marker", "org/junit/jupiter/api/Tag", "java/lang/annotation/Documented");
        scoped("p.NewTest");
        library("com/example/lib/Marker", "org/springframework/boot/test/context/SpringBootTest");
        scoped("p.NewTest");
        library("com/example/lib/Marker", "com/example/lib/Unknown");
        assertTrue(full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message()
                .endsWith("through com.example.lib.Unknown, which cannot be read from the class path of the tests that "
                        + "the gate was given."));
        library("com/example/lib/Marker", "org/springframework/stereotype/Service");
        assertTrue(full("FRAMEWORK_CLASS_CHANGED").escalations().getFirst().message()
                .endsWith("through org.springframework.stereotype.Service, which com.example.lib.Marker is composed "
                        + "of."));
    }

    /** Writes the class file of an annotation type that carries the given annotations. */
    private void library(String name, String... annotations) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ANNOTATION | Opcodes.ACC_ABSTRACT
                | Opcodes.ACC_INTERFACE, name, null, "java/lang/Object", new String[] {"java/lang/annotation/Annotation"});
        for (String annotation : annotations) {
            writer.visitAnnotation("L" + annotation + ";", true).visitEnd();
        }
        writer.visitEnd();
        Path file = libraries.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    @Test
    void newSpringTestDoesNotEscalateButNewComponentInTestSourcesDoes() {
        head().test(":it", "p/NewWebTest").annotate("p/NewWebTest",
                "org/springframework/boot/test/context/SpringBootTest",
                "org/springframework/beans/factory/annotation/Autowired");
        scoped("p.NewWebTest");
        head().put("p/FakeClock", "src/test/java/p/FakeClock.java", true)
                .annotate("p/FakeClock", "org/springframework/stereotype/Component");
        full("FRAMEWORK_CLASS_CHANGED");
    }

    @Test
    void typesThatOnlyConfigureATestDoNotMakeItVisible() {
        for (String type : List.of("org/springframework/test/annotation/DirtiesContext",
                "org/springframework/boot/webmvc/test/autoconfigure/WebMvcTest",
                "org/springframework/security/test/context/support/WithMockUser",
                "org/springframework/boot/testcontainers/service/connection/ServiceConnection",
                "org/springframework/boot/testcontainers/context/ImportTestcontainers",
                "org/springframework/context/annotation/Import",
                "org/springframework/transaction/annotation/Transactional",
                "jakarta/inject/Inject", "jakarta/annotation/Resource", "jakarta/persistence/PersistenceContext",
                "grails/testing/mixin/integration/Integration", "grails/gorm/transactions/Rollback")) {
            head = null;
            head().test(":it", "p/NewWebTest").annotate("p/NewWebTest", type);
            assertEquals(set(), codes(select()), type);
            scoped("p.NewWebTest");
            head().put("p/FakeClock", "src/test/java/p/FakeClock.java", true).annotate("p/FakeClock", type);
            assertEquals(set("FRAMEWORK_CLASS_CHANGED"), codes(select()), type);
        }
        for (String type : List.of("grails/testing/web/controllers/ControllerUnitTest",
                "grails/plugin/geb/ContainerGebSpec", "org/grails/testing/GrailsUnitTest$Trait$FieldHelper",
                "org/springframework/context/ApplicationContextAware",
                "org/springframework/test/context/junit4/AbstractJUnit4SpringContextTests")) {
            head = null;
            head().test(":it", "p/NewWebTest").supertypes("p/NewWebTest", type);
            assertEquals(set(), codes(select()), type);
        }
    }

    /**
     * Component scanning takes a test class that carries a stereotype, and a test can leave something behind for the
     * whole JVM. Only types that are known to do neither are exempt.
     */
    @Test
    void registeringTypesStayVisibleOnATestClass() {
        for (String type : List.of("jakarta/inject/Named", "jakarta/annotation/ManagedBean",
                "org/springframework/stereotype/Component",
                "org/springframework/context/annotation/Configuration",
                "org/springframework/boot/test/context/TestConfiguration",
                "org/springframework/boot/test/context/TestComponent",
                "org/springframework/boot/testcontainers/properties/TestcontainersPropertySource",
                "org/springframework/kafka/test/context/EmbeddedKafka",
                "org/springframework/modulith/test/ApplicationModuleTest")) {
            head = null;
            head().test(":it", "p/NewWebTest").annotate("p/NewWebTest", type,
                    "org/springframework/boot/test/context/SpringBootTest", "jakarta/persistence/PersistenceContext");
            assertEquals(set("FRAMEWORK_CLASS_CHANGED"), codes(select()), type);
            assertEquals("p.NewWebTest was added, was deleted, or changed its shape, and frameworks can see it "
                    + "through " + type.replace('/', '.') + ".", select().escalations().getFirst().message());
        }
        for (String type : List.of("grails/test/hibernate/HibernateSpec", "grails/artefact/Controller")) {
            head = null;
            head().test(":it", "p/NewWebTest").supertypes("p/NewWebTest", type);
            assertEquals(set("FRAMEWORK_CLASS_CHANGED"), codes(select()), type);
        }
    }

    /**
     * The exemption is for the class that holds the tests: the test class, a class that JUnit runs as a part of it, and
     * their anonymous and local classes, which no scanner takes. A helper class inside a test is a class like any other.
     */
    @Test
    void helperClassInsideATestIsNoTestContainer() throws IOException {
        String injected = "org/springframework/beans/factory/annotation/Autowired";
        String nested = "org/junit/jupiter/api/Nested";
        for (String name : List.of("p/ATest$Inner", "p/ATest$1", "p/ATest$1Local", "p/ATest$Inner$1",
                "p/ATest$Inner$Deeper")) {
            head = null;
            head().put("p/ATest$Inner", "src/test/java/p/ATest.java", true).annotate("p/ATest$Inner", nested);
            head().put(name, "src/test/java/p/ATest.java", true);
            if (name.endsWith("Inner") || name.endsWith("Deeper")) {
                head().annotate(name, nested, injected);
            } else {
                head().annotate(name, injected);
            }
            assertEquals(set(), codes(select()), name);
            scoped("p.ATest");
        }
        for (String name : List.of("p/ATest$Helper", "p/ATest$Helper$1", "p/ATest$Inner$Helper",
                "p/ATest$_closure1")) {
            head = null;
            head().put("p/ATest$Inner", "src/test/java/p/ATest.java", true).annotate("p/ATest$Inner", nested);
            head().put("p/ATest$Helper", "src/test/java/p/ATest.java", true);
            head().put(name, "src/test/java/p/ATest.java", true).annotate(name, injected);
            assertEquals(set("FRAMEWORK_CLASS_CHANGED"), codes(select()), name);
        }
        head = null;
        head().put("p/ATest$Config", "src/test/java/p/ATest.java", true)
                .annotate("p/ATest$Config", "com/example/lib/Handler");
        library("com/example/lib/Handler");
        full("FRAMEWORK_CLASS_CHANGED");
        contextTests.clear();
        scoped("p.ATest");
    }

    @Test
    void addedClassWithoutUsersIsDiscoverable() {
        head().production("p/New", "run()V=1").production("p/New$1", "x()V=1").uses("p/New", "p/New$1")
                .uses("p/New$1", "p/New");
        full("DISCOVERABLE_CLASS");
        head().uses("p/B", "p/New");
        scoped("p.BTest");
    }

    @Test
    void deletedClassThatAStringNamesIsDiscoverable() {
        base.production("p/Feature").uses("p/B", "p/Feature");
        head().remove("p/Feature");
        scoped("p.BTest");
        base.edge("class:p/A", "class:p/Feature", "name");
        full("DISCOVERABLE_CLASS");
    }

    @Test
    void addedTestHelperIsNotDiscoverable() {
        head().put("p/Helper", "src/test/java/p/Helper.java", true);
        scoped();
    }

    @Test
    void changedStaticInitializerEscalatesIfItRan() {
        base.body("p/A", "<clinit>()V", "1");
        head().body("p/A", "<clinit>()V", "2");
        scoped("p.ATest");
        initialized.add("p/A");
        full("INITIALIZER_CHANGED");
        escalateOnBoot = false;
        full("INITIALIZER_CHANGED");
    }

    @Test
    void newStaticInitializerOfAUsedClassEscalates() {
        head().body("p/A", "<clinit>()V", "1");
        full("INITIALIZER_CHANGED");
        coverage.put("p.ATest", set("p/ATest"));
        scoped("p.ATest");
    }

    @Test
    void moduleDescriptorEscalatesAlsoWithoutBootRules() {
        escalateOnBoot = false;
        head().production("module-info");
        full("MODULE_CHANGED");
        base.production("module-info");
        scoped();
        head().shape("module-info", "other");
        full("MODULE_CHANGED");
        head().remove("module-info");
        full("MODULE_CHANGED");
    }

    @Test
    void everySourceOfAnInfoClassIsMapped() {
        String second = "src/test/java/p/package-info.java";
        base.production("p/package-info").uses("p/A", "p/package-info")
                .edge("class:p/package-info", "file:" + second, "source");
        changed(second);
        scoped();
        head().shape("p/package-info", "other");
        scoped("p.ATest");
    }

    @Test
    void generatedInitializerCountsAsAbsent() {
        String generated = ClassInfo.GENERATED_BODY;
        coverage.put("p.ATest", set("p/A", "p/ATest"));
        initialized.add("p/A");
        boot.put("p/A", set("<clinit>()V", "__$swapInit()V", "boot()V"));
        base.body("p/A", "<clinit>()V", generated).body("p/A", "__$swapInit()V", generated);
        head().production("p/A", "<init>()V=1", "run()V=2", "boot()V=1");
        scoped("p.ATest");

        head().body("p/A", "<clinit>()V", "real");
        full("INITIALIZER_CHANGED", "BOOT_METHOD_CHANGED");
        base.body("p/A", "<clinit>()V", "real");
        head().body("p/A", "<clinit>()V", generated);
        full("INITIALIZER_CHANGED", "BOOT_METHOD_CHANGED");
    }

    @Test
    void firstGeneratedInitializerOfAUsedClassIsNotAnInitializer() {
        head().body("p/A", "<clinit>()V", ClassInfo.GENERATED_BODY).body("p/A", "run()V", "2");
        scoped("p.ATest");
    }

    @Test
    void contextTestsReplaceTheFullRunIfConfigured() {
        escalateOnBoot = false;
        boot.put("p/A", set("boot()V"));
        head().body("p/A", "boot()V", "2");
        assertEquals("BOOT_METHOD_CHANGED",
                scoped("p.ATest", "p.WebTest").testReasons().get("p.WebTest").code());
    }

    /** A view without a page class, so nothing recorded whether it was rendered. */
    private void addTemplateOfController() {
        addViews();
        base.files.add("templates/order.html");
        base.edge("route:controller-views/order", "file:templates/order.html", "view");
        changed("templates/order.html");
    }

    @Test
    void viewsOfAControllerThatRanAtBootEscalate() {
        addTemplateOfController();
        for (String method : List.of("prepare()V", "setUp()V", "init(Lp/A;Lp/B;)V", "getShell()Ljava/lang/String;",
                "lambda$prepare$0()V", "*")) {
            boot.put(CONTROLLER, set("<init>()V", method));
            Reason reason = full("BOOT_VIEW_CHANGED").escalations().getFirst();
            assertEquals(List.of("file:templates/order.html", "route:controller-views/order", "class:" + CONTROLLER),
                    reason.path(), method);
        }
        boot.put(CONTROLLER, set());
        full("BOOT_VIEW_CHANGED");
        boot.put(CONTROLLER, set("<init>()V"));
        boot.put(CONTROLLER + "$_closure1", set("doCall()Ljava/lang/Object;"));
        assertEquals("class:" + CONTROLLER + "$_closure1", full("BOOT_VIEW_CHANGED").escalations().getFirst().subject());
    }

    @Test
    void viewsOfAControllerThatWasOnlyCreatedAtBootStayScoped() {
        addTemplateOfController();
        boot.put(CONTROLLER, set("<init>(Lp/A;)V", "<clinit>()V", "setLimit(I)V", "setNames([Ljava/lang/String;)V",
                "setMetaClass(Lgroovy/lang/MetaClass;)V", "$getStaticMetaClass()Lgroovy/lang/MetaClass;",
                "grails_artefact_controller_support_ResponseRenderer__mimeUtility$set(Lp/A;)Lp/A;"));
        boot.put(CONTROLLER + "Advice", set("prepare()V"));
        boot.put(CONTROLLER + "$_closure1", set("<init>(Ljava/lang/Object;Ljava/lang/Object;)V"));
        scoped("p.WebTest");
        boot.remove(CONTROLLER);
        scoped("p.WebTest");
    }

    /** Same edges as GrailsGraphContributor. */
    private void page(String name, String file) {
        base.edge("class:" + name, "file:" + file, "gsp-class").edge("file:" + file, "class:" + name, "gsp-class");
    }

    private void addViews() {
        base.production(CONTROLLER, "<init>()V=1", "show()V=1")
                .annotate(CONTROLLER, "grails/artefact/Artefact")
                .put("gsp_order_show", null, false, "run()V=1").put("gsp_order_show$_run_closure1", null, false)
                .put("gsp_order_row", null, false, "run()V=1")
                .edge("file:" + SHOW, "file:" + ROW, "renders")
                .edge("route:controller-views/order", "file:" + SHOW, "renders")
                .edge("route:controller-views/order", "class:" + CONTROLLER, "route-owner")
                .production("p/UrlMappings", "run()V=1").uses("p/UrlMappings", CONTROLLER);
        page("gsp_order_show", SHOW);
        page("gsp_order_show$_run_closure1", SHOW);
        page("gsp_order_row", ROW);
        base.files.addAll(List.of(SHOW, ROW));
        boot.put(CONTROLLER, set("<init>()V", "show()V"));
        boot.put("p/UrlMappings", set("run()V"));
        coverage.put("p.WebTest", set(CONTROLLER));
    }

    @Test
    void leafViewSelectsTestsOfItsControllerAlthoughTheControllerBooted() {
        addViews();
        changed(ROW);
        assertEquals(List.of("file:" + ROW, "file:" + SHOW, "route:controller-views/order", "class:" + CONTROLLER,
                "test:p.WebTest"), scoped("p.WebTest").testReasons().get("p.WebTest").path());
    }

    @Test
    void leafPartialSelectsTestsWhoseCoverageHasThePageClass() {
        addViews();
        coverage.put("p.BTest", set("gsp_order_row"));
        coverage.put("p.ATest", set("gsp_order_show"));
        changed(ROW);
        bodyChanges = BodyChanges.GRAPH;
        Selection selection = scoped("p.ATest", "p.BTest", "p.WebTest");
        assertEquals(List.of("file:" + ROW, "class:gsp_order_row", "test:p.BTest"),
                selection.testReasons().get("p.BTest").path());
    }

    /** Each rendering runs the page, so a test without it in the recording does not get to the changed text. */
    @Test
    void renderedPageSelectsTheTestsThatRanIt() {
        addViews();
        // With a controller that did something at boot, a deleted page or a template without a page class escalates.
        boot.clear();
        coverage.put("p.BTest", set("gsp_order_show$_run_closure1"));
        coverage.put("p.ATest", set("gsp_order_row"));
        changed(SHOW);
        assertEquals(new Reason("DEPENDENCY_CHANGED", "test:p.BTest", "It rendered " + SHOW
                + " in the recording, which changed.", List.of("file:" + SHOW, "class:gsp_order_show", "test:p.BTest")),
                scoped("p.BTest").testReasons().get("p.BTest"));
        // The test names the page, for example to compare it with the view that a controller chose.
        base.edge("class:p/ATest", "file:" + SHOW, "renders");
        assertEquals("It refers to " + SHOW + " itself, which changed. It did not render it in the recording.",
                scoped("p.ATest", "p.BTest").testReasons().get("p.ATest").message());
        // It may put the name together, but the recording knows which tests rendered a page that was there.
        base.edge("class:p/WebTest", "file:" + SHOW, EdgeKinds.MAY_RENDER);
        scoped("p.ATest", "p.BTest");
        // Several changes add up.
        changed(ROW);
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest", "p.BTest");
        changed("templates/order.html");
        base.files.add("templates/order.html");
        base.edge("route:controller-views/order", "file:templates/order.html", "view");
        scoped("p.ATest", "p.BTest", "p.WebTest");
    }

    @Test
    void pageWithoutCompleteEvidenceFollowsTheGraph() {
        addViews();
        // With a controller that did something at boot, a deleted page or a template without a page class escalates.
        boot.clear();
        coverage.put("p.BTest", set("gsp_order_row"));
        changed(ROW);
        scoped("p.BTest");
        GraphFixture plain = base;

        // The page includes something that it did not include before, or no longer does.
        base.files.add("views/new.gsp");
        head = base.copy().edge("file:" + ROW, "file:views/new.gsp", "renders");
        assertEquals("It ran p.OrderController in the recording, which depends on " + ROW + ", and " + ROW
                + " changed. It refers to other pages, tags, or controllers than before.",
                scoped("p.BTest", "p.WebTest").testReasons().get("p.WebTest").message());
        base = head;
        head = plain;
        scoped("p.BTest", "p.WebTest");

        // Something can read its text, and the recording does not show who used that.
        base = plain.copy().production("p/Paths").uses("p/A", "p/Paths").edge("class:p/Paths", "file:" + ROW, "reads");
        head = base;
        scoped("p.ATest", "p.BTest", "p.WebTest");

        // Nothing rendered it, only its deleted or added class says something, or it ran at boot.
        base = plain.copy();
        head = base;
        coverage.put("p.BTest", set("p/BTest"));
        scoped("p.WebTest");
        coverage.put("p.BTest", set("gsp_order_row"));
        head = base.copy().remove("gsp_order_row");
        scoped("p.BTest", "p.WebTest");
        base = head;
        head = plain;
        scoped("p.BTest", "p.WebTest");
        base = plain;
        boot.put("gsp_order_row", set("run()V"));
        full("BOOT_VIEW_CHANGED");
        escalateOnBoot = false;
        scoped("p.BTest", "p.WebTest");
    }

    /** Whoever reads the text runs a class that has the path, or one that refers to such a class. */
    @Test
    void pageThatClassesCanReadAsTextSelectsTheTestsThatRanThem() {
        addViews();
        boot.clear();
        coverage.put("p.BTest", set("p/B", "gsp_order_row"));
        changed(ROW);
        // A test reads it itself.
        base.edge("class:p/ATest", "file:" + ROW, "reads");
        assertEquals("It refers to " + ROW + " itself, which changed. It did not render it in the recording.",
                scoped("p.ATest", "p.BTest").testReasons().get("p.ATest").message());
        // A test that the recording skipped reads it. That changes nothing for the others.
        base.test(":test", "p/IdleTest").edge("class:p/IdleTest", "file:" + ROW, "reads");
        inventory.get(":test").put("p.IdleTest", new TestCounts(2, 1, 0, new TreeMap<>(), new TreeMap<>()));
        coverage.put("p.IdleTest", set());
        head = null;
        scoped("p.ATest", "p.BTest", "p.IdleTest");
        base.remove("p/IdleTest");
        inventory.get(":test").remove("p.IdleTest");
        coverage.remove("p.IdleTest");
        base.edges.remove(new Edge("class:p/ATest", "file:" + ROW, "reads"));
        head = null;
        // A class that the test ran reads it, in a closure.
        base.edge("class:p/A$_run_closure1", "file:" + ROW, "reads");
        assertEquals(new Reason("DEPENDENCY_CHANGED", "test:p.ATest", "It ran p.A in the recording, which can read "
                + ROW + " as text, and that changed.", List.of("file:" + ROW, "class:p/A", "test:p.ATest")),
                scoped("p.ATest", "p.BTest").testReasons().get("p.ATest"));
        // The other page has no reader.
        changes.clear();
        changed(SHOW);
        coverage.put("p.WebTest", set("gsp_order_show"));
        scoped("p.WebTest");
    }

    /** Nothing of a class runs when another one gets a path from a field of it. */
    @Test
    void readerThatOnlyHoldsThePathCountsThroughItsUsers() {
        addViews();
        boot.clear();
        base.production("p/Paths").production("p/MorePaths").supertypes("p/MorePaths", "p/Paths")
                .production("p/Other", "run()V=1").test(":test", "p/OtherTest", "p/Other")
                .edge("class:p/Paths", "file:" + ROW, "reads");
        ran(":test", "p.OtherTest");
        coverage.put("p.OtherTest", set("p/OtherTest", "p/Other", "gsp_order_row", "p/Paths"));
        changed(ROW);
        scoped("p.OtherTest");
        base.uses("p/A", "p/Paths");
        scoped("p.ATest", "p.OtherTest");
        base.uses("p/B", "p/MorePaths");
        assertEquals(List.of("file:" + ROW, "class:p/B", "test:p.BTest"),
                scoped("p.ATest", "p.BTest", "p.OtherTest").testReasons().get("p.BTest").path());
    }

    @Test
    void readerWithABootMethodKeepsTheConnections() {
        addViews();
        boot.clear();
        coverage.put("p.BTest", set("gsp_order_row"));
        base.edge("class:p/A", "file:" + ROW, "reads").uses("p/B", "p/A");
        changed(ROW);
        scoped("p.ATest", "p.BTest");
        // The reader, a class nested in it, or a class that uses it.
        for (String name : List.of("p/A", "p/A$_closure1", "p/B")) {
            boot.put(name, set("<init>()V"));
            scoped("p.ATest", "p.BTest", "p.WebTest");
            boot.clear();
        }
        boot.put("p/A", set("warmUp()V"));
        full("BOOT_VIEW_CHANGED");
    }

    /** The text cannot have mattered at boot if neither the page nor anything that can read it ran then. */
    @Test
    void readerWithoutABootMethodDoesNotEscalate() {
        addBootRenderer();
        scoped("p.ATest", "p.WebTest");
        base.edge("class:p/BTest", "file:" + ROW, "reads");
        scoped("p.ATest", "p.BTest", "p.WebTest");
        boot.put("p/BTest", set("lambda$properties$0()V"));
        full("BOOT_VIEW_CHANGED");
    }

    /** What a skipped test or another process renders is not in the recording. */
    @Test
    void testWithAnIncompleteRecordingFollowsTheGraphForPagesToo() {
        addViews();
        coverage.put("p.BTest", set("gsp_order_row"));
        changed(ROW);
        base.edge("class:" + CONTROLLER, "route:processes", EdgeKinds.STARTS);
        assertEquals("It depends on file:" + ROW + ", which changed. It uses p.OrderController, which can start "
                + "another process, and the recording does not show what runs there, so every connection counts.",
                scoped("p.BTest", "p.WebTest").testReasons().get("p.WebTest").message());
    }

    /** The class may only put the name of the page together. The recording shows who used a page that was there. */
    @Test
    void possibleRenderingCountsForAnAddedOrDeletedPageOnly() {
        addViews();
        base.edge("class:p/B", "file:" + ROW, EdgeKinds.MAY_RENDER);
        changed(ROW);
        scoped("p.WebTest");
        base.edge("class:p/B", "file:" + SHOW, "renders");
        scoped("p.BTest", "p.WebTest");
    }

    @Test
    void possibleRenderingOfAnAddedPageSelectsTheTestsOfTheClass() {
        String added = SHOW.replace("show", "added");
        head().put("gsp_order_added", null, false, "run()V=1")
                .edge("class:gsp_order_added", "file:" + added, "gsp-class")
                .edge("file:" + added, "class:gsp_order_added", "gsp-class")
                .edge("class:p/B", "file:" + added, EdgeKinds.MAY_RENDER);
        head().files.add(added);
        changes.add(new ChangedFile(added, Status.ADDED));
        scoped("p.BTest");
    }

    @Test
    void pageClassIsNeverJudgedByItself() {
        addViews();
        coverage.put("p.BTest", set("gsp_order_show"));
        boot.put("gsp_order_show", set("run()V"));
        initialized.add("gsp_order_show");
        head().body("gsp_order_show", "run()V", "2").body("gsp_order_show", "<clinit>()V", "2")
                .shape("gsp_order_show", "2").remove("gsp_order_show$_run_closure1");
        head().put("gsp_other", null, false).edge("class:gsp_other", "file:views/other.gsp", "gsp-class");
        scoped();
        head().put("gsp_unmodeled", null, false);
        full("DISCOVERABLE_CLASS");
    }

    @Test
    void addedOrDeletedArtefactIsDiscoverableAlthoughItsSpecRefersToIt() {
        head().production("p/BookService", "find()V=1").test(":test", "p/BookServiceSpec", "p/BookService");
        scoped("p.BookServiceSpec");
        head().edge("route:grails-artefacts", "class:p/BookService", "name");
        full("DISCOVERABLE_CLASS");
        base.edge("route:grails-artefacts", "class:p/A", "name");
        head = base.copy().body("p/A", "run()V", "2");
        scoped("p.ATest");
    }

    @Test
    void routeOwnerEdgeIsIgnoredWhenTheControllerChanges() {
        addViews();
        base.edge("class:p/B", "route:controller-views/order", "link");
        head().body(CONTROLLER, "other()V", "2");
        scoped("p.WebTest");
    }

    @Test
    void viewThatRanAtBootEscalates() {
        addViews();
        boot.put("gsp_order_show", set("<init>()V"));
        changed(SHOW);
        Reason reason = full("BOOT_VIEW_CHANGED").escalations().getFirst();
        assertEquals(List.of("file:" + SHOW, "class:gsp_order_show"), reason.path());
        boot.remove("gsp_order_show");
        boot.put("gsp_order_show$_run_closure1", set("doCall()V"));
        full("BOOT_VIEW_CHANGED");
    }

    /** Grails initializes the class of a page to read its static fields. That writes nothing. */
    @Test
    void pageOfWhichOnlyTheClassWasInitializedAtBootStaysScoped() {
        addViews();
        boot.clear();
        coverage.put("p.BTest", set("gsp_order_show"));
        boot.put("gsp_order_show", set("<clinit>()V"));
        changed(SHOW);
        scoped("p.BTest");
        // The page that includes a changed one did not write anything either.
        coverage.put("p.ATest", set("gsp_order_row"));
        base.edge("class:p/A", "file:" + ROW, "reads");
        boot.put("p/A", set("<init>()V"));
        changed(ROW);
        scoped("p.ATest", "p.BTest");
        for (SortedSet<String> methods : List.of(set("<clinit>()V", "<init>()V"), set("<clinit>()V", "run()V"), set("*"),
                set())) {
            boot.put("gsp_order_show", methods);
            full("BOOT_VIEW_CHANGED");
        }
        boot.put("gsp_order_show", set("<clinit>()V"));
        boot.put("gsp_order_show$_run_closure1", set("<clinit>()V"));
        full("BOOT_VIEW_CHANGED");
    }

    /** A class that did something at boot refers to the partial. */
    private void addBootRenderer() {
        addViews();
        base.edge("class:p/A", "file:" + ROW, "renders");
        boot.put("p/A", set("warmUp()V"));
        changed(ROW);
    }

    @Test
    void pageThatDidNotRunAtBootStaysScopedAlthoughBootClassesReferToIt() {
        addBootRenderer();
        boot.put("gsp_order_show", set("run()V"));
        scoped("p.ATest", "p.WebTest");
    }

    @Test
    void partialThatABootPageRenderedEscalates() {
        addBootRenderer();
        boot.put("gsp_order_show", set("run()V"));
        boot.put("gsp_order_row", set("run()V"));
        full("BOOT_VIEW_CHANGED");
    }

    @Test
    void newIncludeInABootPageEscalatesThroughThatPage() {
        addBootRenderer();
        boot.put("gsp_order_show", set("run()V"));
        changed(SHOW);
        assertEquals("class:gsp_order_show", full("BOOT_VIEW_CHANGED").escalations().getFirst().subject());
    }

    @Test
    void addedAndDeletedPagesHaveNoEvidence() {
        addBootRenderer();
        GraphFixture with = base.copy();
        base.remove("gsp_order_row");
        head = with;
        full("BOOT_VIEW_CHANGED");
        base.edges.addAll(with.edges);
        base.classes.putAll(with.classes);
        head = base.copy().remove("gsp_order_row");
        full("BOOT_VIEW_CHANGED");
    }

    @Test
    void unanalyzablePageHasNoEvidence() {
        addBootRenderer();
        base.unanalyzable.put(ROW, "x");
        full("BOOT_VIEW_CHANGED", "UNANALYZABLE_FILE");
    }

    @Test
    void pageThatABootClassCanReadAsTextEscalates() {
        addBootRenderer();
        base.edge("class:p/A", "file:" + ROW, "reads");
        full("BOOT_VIEW_CHANGED");
    }

    @Test
    void otherFileThatABootPageMayIncludeEscalates() {
        addViews();
        base.files.add("templates/part.html");
        base.edge("file:" + ROW, "file:templates/part.html", "renders");
        base.edge("class:p/A", "file:" + ROW, "renders");
        boot.put("p/A", set("warmUp()V"));
        changed("templates/part.html");
        changed(ROW);
        full("BOOT_VIEW_CHANGED");
    }

    @Test
    void templateUsedByBootClassEscalatesUnlessOnlyItsConstructorRan() {
        base.files.add("templates/mail.html");
        base.edge("class:p/A", "file:templates/mail.html", "view");
        boot.put("p/A", set("<init>()V", "<clinit>()V", "setMailer(Lp/B;)V", "setMetaClass(Lgroovy/lang/MetaClass;)V",
                "getMetaClass()Lgroovy/lang/MetaClass;", "$getStaticMetaClass()Lgroovy/lang/MetaClass;"));
        changed("templates/mail.html");
        scoped("p.ATest");
        for (String method : List.of("warmUp()V", "setUp()V", "settle(I)V", "setBoth(II)V", "*")) {
            boot.put("p/A", set("<init>()V", method));
            full("BOOT_VIEW_CHANGED");
        }
    }

    @Test
    void staticTextOfAPageCountsAlthoughItsClassIsTheSame() {
        base.put("gsp_x", "views/x.gsp", false, "run()V=1");
        coverage.put("p.BTest", set("gsp_x"));
        changed("views/x.gsp");
        scoped("p.BTest");
    }

    @Test
    void reasonsAreCollectedAndNotCutOffAtTheFirst() {
        changed("build.gradle");
        weakened.put("src/test/java/p/ATest.java", "x");
        killSwitch = "Tripped.";
        forceFull = true;
        full("POLICY_PATH", "UNMAPPED_FILE", "TEST_WEAKENED", "KILLSWITCH_ACTIVE", "FORCED");
    }

    /**
     * Another line ending of a file that Git calls unchanged. Whatever reason the file is, the decision is the one
     * for a change that Git reports, and only the message says more.
     */
    @Test
    void fileThatGitCallsUnchangedChangesOnlyTheMessage() {
        String test = "src/test/java/p/ATest.java";
        base.files.add("views/x.html");
        base.unknownUsers.put("views/x.html", "nobody names it.");
        base.files.add("templates/mail.html");
        base.edge("class:p/A", "file:templates/mail.html", "view");
        boot.put("p/A", set("boot()V"));
        head().body("p/A", "boot()V", "2");
        List<String> files = List.of("build.gradle", "notes.txt", ".gitattributes", "views/x.html",
                "templates/mail.html", A, test);
        files.forEach(this::changed);
        weakened.put(test, "test() changed.");
        Selection reported = full("POLICY_PATH", "UNANALYZABLE_FILE", "UNMAPPED_FILE", "UNMAPPED_FILE", "UNMAPPED_FILE",
                "TEST_WEAKENED", "BOOT_METHOD_CHANGED", "BOOT_VIEW_CHANGED");
        assertTrue(reported.escalations().stream().noneMatch(reason -> reason.message().contains("Git reports")),
                reported.toString());

        hidden.addAll(files);
        Selection unseen = select();
        List<Reason> withoutHint = new ArrayList<>();
        for (Reason reason : unseen.escalations()) {
            String file = reason.path().getFirst().substring(NodeIds.FILE.length());
            String hint = " Git reports " + file + " as unchanged, but its bytes, usually its line endings, differ "
                    + "from the recording. Delete the file and restore it with git checkout. If it still differs, "
                    + "record a new baseline from a fresh checkout.";
            assertTrue(reason.message().endsWith("." + hint), reason.message());
            withoutHint.add(new Reason(reason.code(), reason.subject(), reason.message().replace(hint, ""),
                    reason.path()));
        }
        assertEquals(reported.escalations(), withoutHint);
        assertEquals(reported, new Selection(unseen.decision(), unseen.naturalDecision(), unseen.baseCommit(),
                unseen.headCommit(), unseen.dirty(), unseen.changedFiles(), withoutHint, unseen.selectedTests(),
                unseen.wouldSelect(), unseen.testReasons(), unseen.mayNotRun(), unseen.ignoredChanges()));
    }

    /** Such a file is in no commit, or it is gone or new: nothing about its bytes would help. */
    @Test
    void onlyATrackedFileWithOtherBytesHasOneMoreSentence() {
        hidden.add("notes.txt");
        for (Status status : List.of(Status.ADDED, Status.DELETED)) {
            changes.clear();
            changes.add(new ChangedFile("notes.txt", status));
            assertEquals("Nothing is known about what depends on notes.txt.",
                    full("UNMAPPED_FILE").escalations().getFirst().message());
        }
    }

    @Test
    void weakenedTestNamesItsFile() {
        weakened.put("src/test/java/p/ATest.java", "test() changed.");
        assertEquals("The existing test source src/test/java/p/ATest.java changed: test() changed.",
                full("TEST_WEAKENED").escalations().getFirst().message());
        // Many of these reasons are no sentence with a full stop.
        weakened.put("src/test/java/p/ATest.java", "test 'a' changed");
        changed("src/test/java/p/ATest.java");
        hidden.add("src/test/java/p/ATest.java");
        assertTrue(full("TEST_WEAKENED").escalations().getFirst().message()
                .contains(" changed: test 'a' changed. Git reports src/test/java/p/ATest.java as unchanged, "));
    }

    /**
     * A blob: each of 40 classes uses the next one and the last one uses the first, so the graph connects every test
     * with every class. In the recording, test {@code i} ran the classes {@code i} and {@code i + 1}.
     */
    private void addBlob() {
        for (int i = 0; i < 40; i++) {
            base.production("q/C" + i, "run()V=1").uses("q/C" + i, "q/C" + (i + 1) % 40);
            base.test(":test", "q/T" + i + "Test", "q/C" + i);
            ran(":test", "q.T" + i + "Test");
            coverage.put("q.T" + i + "Test", set("q/C" + i, "q/C" + (i + 1) % 40, "q/T" + i + "Test"));
        }
    }

    @Test
    void inAConnectedGraphOnlyTheRecordingNarrowsAChangeOfMethodBodies() {
        addBlob();
        head().body("q/C7", "run()V", "2");
        changed("src/main/java/q/C7.java");
        Selection selection = scoped("q.T6Test", "q.T7Test");
        assertEquals(new Reason("DEPENDENCY_CHANGED", "test:q.T6Test",
                "It ran q.C7 in the recording, and q.C7 changed.", List.of("class:q/C7", "test:q.T6Test")),
                selection.testReasons().get("q.T6Test"));

        bodyChanges = BodyChanges.GRAPH;
        assertEquals(40, selected(select()).size());
        assertEquals("It depends on class:q/C7, which changed.",
                select().testReasons().get("q.T20Test").message());
        bodyChanges = BodyChanges.RECORDED;
        // Another shape also reaches the tests that ran C6, which uses C7.
        head().shape("q/C7", "2");
        selection = scoped("q.T5Test", "q.T6Test", "q.T7Test");
        assertEquals("It ran q.C6 in the recording, which depends on q.C7, and q.C7 changed. More than method bodies "
                + "changed in it.", selection.testReasons().get("q.T5Test").message());
        assertEquals("It ran q.C7 in the recording, and q.C7 changed. More than method bodies changed in it.",
                selection.testReasons().get("q.T7Test").message());
        bodyChanges = BodyChanges.GRAPH;
        assertEquals(40, selected(select()).size());
    }

    /** BTest uses A through B, and the recording shows that it did not run A. */
    private void connectBTestWithA() {
        base.uses("p/B", "p/A");
    }

    @Test
    void everyChangeOfMoreThanABodyFollowsTheGraph() {
        connectBTestWithA();
        changed(A);
        head().body("p/A", "run()V", "2");
        scoped("p.ATest");
        head = base.copy().shape("p/A", "2");
        scoped("p.ATest", "p.BTest");
        head = base.copy().annotate("p/A", "java/lang/Deprecated");
        scoped("p.ATest", "p.BTest");
        head = base.copy().supertypes("p/A", "p/Parent");
        scoped("p.ATest", "p.BTest");
        // One class of the file that is not a change of bodies is enough, for example a new nested class.
        head = base.copy().body("p/A", "run()V", "2").put("p/A$Line", A, false, "text()V=1").uses("p/A", "p/A$Line");
        scoped("p.ATest", "p.BTest");
        // The initializer did not run in the recording. If it had, every test would run.
        base.body("p/A", "<clinit>()V", "1");
        head = base.copy().body("p/A", "<clinit>()V", "2");
        scoped("p.ATest", "p.BTest");
    }

    /** The compiler makes these classes for an expression in a body, and only that body can create them. */
    @Test
    void closuresAndAnonymousClassesBelongToTheBody() {
        connectBTestWithA();
        changed(A);
        for (String name : List.of("p/A$_run_closure1", "p/A$1$_run_closure2", "p/A$1")) {
            String supertype = name.endsWith("A$1") ? "java/lang/Object" : "groovy/lang/Closure";
            GraphFixture with = base.copy().body("p/A", "run()V", "2").put(name, A, false, "doCall()V=1")
                    .supertypes(name, supertype).uses("p/A", name);
            head = with;
            scoped("p.ATest");
            // Gone.
            GraphFixture without = base;
            base = with;
            head = without;
            scoped("p.ATest");
            // Another one has the name now. An anonymous class can have got a method that replaces an inherited one, and
            // a test that has the object from a static field ran only the inherited method.
            head = with.copy().shape(name, "2");
            if (name.endsWith("A$1")) {
                base.body("p/A", "<clinit>()V", "1");
                head.body("p/A", "<clinit>()V", "1");
                scoped("p.ATest", "p.BTest");
            } else {
                scoped("p.ATest");
            }
            // Something else knows the class.
            head = with.copy().shape(name, "2").uses("p/B", name);
            scoped("p.ATest", "p.BTest");
            base = without;
        }
        // Only the name looks like a closure.
        head = base.copy().body("p/A", "run()V", "2").put("p/A$_closure1", A, false, "x()V=1").uses("p/A", "p/A$_closure1");
        scoped("p.ATest", "p.BTest");
        // The code around it is more than a body: it is in the static initializer.
        base.body("p/A", "<clinit>()V", "1");
        head = base.copy().body("p/A", "<clinit>()V", "2").put("p/A$1", A, false, "x()V=1").uses("p/A", "p/A$1");
        scoped("p.ATest", "p.BTest");
    }

    @Test
    void deletedClosureWithNumbersOnlyIsNoInitializer() {
        base.put("p/A$_run_closure1", A, false, "doCall()V=1", "<clinit>()V=" + ClassInfo.GENERATED_BODY)
                .supertypes("p/A$_run_closure1", "groovy/lang/Closure").uses("p/A", "p/A$_run_closure1");
        initialized.add("p/A$_run_closure1");
        head().body("p/A", "run()V", "2").remove("p/A$_run_closure1");
        changed(A);
        scoped("p.ATest");
        base.body("p/A$_run_closure1", "<clinit>()V", "real");
        full("INITIALIZER_CHANGED");
    }

    /** What a test runs in another process is not in the recording. Being connected with such a class is not enough. */
    @Test
    void testThatCanStartAProcessFollowsTheGraph() {
        connectBTestWithA();
        base.production("p/Starter").edge("class:p/Starter", "route:processes", EdgeKinds.STARTS).uses("p/B", "p/Starter");
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest");
        coverage.put("p.BTest", set("p/B", "p/BTest", "p/Starter"));
        assertEquals("It depends on class:p/A, which changed. It uses p.Starter, which can start another process, and the "
                + "recording does not show what runs there, so every connection counts.",
                scoped("p.ATest", "p.BTest").testReasons().get("p.BTest").message());
        // A class of the test itself counts even if the recording does not have it.
        coverage.put("p.BTest", set("p/B", "p/BTest"));
        base.put("p/Base", "src/test/java/p/Base.java", true).supertypes("p/BTest", "p/Base")
                .edge("class:p/Base", "route:processes", EdgeKinds.STARTS);
        head = base.copy().body("p/A", "run()V", "2");
        scoped("p.ATest", "p.BTest");
    }

    /** The class that has a constant changes its shape, and each class that contains a copy changes a body. */
    @Test
    void inlinedConstantSelectsTheTestsThatRanACopyOfIt() {
        base.production("p/Limits").test(":test", "p/OtherTest");
        ran(":test", "p.OtherTest");
        coverage.put("p.OtherTest", set("p/OtherTest"));
        head().shape("p/Limits", "2").body("p/B", "run()V", "2");
        changed("src/main/java/p/Limits.java");
        assertEquals("It ran p.B in the recording, and p.B changed.",
                scoped("p.BTest").testReasons().get("p.BTest").message());
    }

    /** A recording without a trace of the class cannot prove that no test needs it: a process of a test is not recorded. */
    @Test
    void classThatNothingRanFollowsTheGraph() {
        base.production("p/Remote", "<init>()V=1", "run()V=1").uses("p/B", "p/Remote");
        head().body("p/Remote", "run()V", "2");
        changed("src/main/java/p/Remote.java");
        assertEquals("It ran p.B in the recording, which depends on p.Remote, and p.Remote changed. Nothing ran it in "
                + "the recording.", scoped("p.BTest").testReasons().get("p.BTest").message());
        // The start of a context is a trace too, and no test needs a method that neither the start nor a test ran.
        boot.put("p/Remote", set("<init>()V"));
        scoped();
    }

    @Test
    void testThatRefersToTheClassItselfIsSelectedAlthoughItDidNotRunIt() {
        coverage.put("p.ATest", set("p/ATest"));
        coverage.put("p.WebTest", set("p/A"));
        connectBTestWithA();
        head().body("p/A", "run()V", "2");
        changed(A);
        assertEquals("It refers to p.A itself, and p.A changed. It did not run it in the recording.",
                scoped("p.ATest", "p.WebTest").testReasons().get("p.ATest").message());
        // A nested class and a base class of a test are parts of it.
        base.put("p/BTest$Inner", "src/test/java/p/BTest.java", true).put("p/Base", "src/test/java/p/Base.java", true)
                .supertypes("p/BTest$Inner", "p/Base").uses("p/Base", "p/A");
        head = base.copy().body("p/A", "run()V", "2");
        scoped("p.ATest", "p.BTest", "p.WebTest");
    }

    /** Closures and helpers of a trait are classes of their own, and an earlier test may have been the only one to run them. */
    @Test
    void nestedClassesCountTogetherWithTheirTopLevelClass() {
        base.put("p/A$_closure1", A, false, "doCall()V=1").put("p/A$Trait$Helper", A, false, "help()V=1");
        base.uses("p/A", "p/A$_closure1", "p/A$Trait$Helper");
        coverage.put("p.WebTest", set("p/A"));
        coverage.put("p.ATest", set("p/A$_closure1"));
        for (String nested : List.of("p/A$_closure1", "p/A$Trait$Helper")) {
            head = base.copy().body(nested, base.classes.get(nested).methodDigests().firstKey(), "2");
            changes.clear();
            changed(A);
            Reason reason = scoped("p.ATest", "p.WebTest").testReasons().get("p.WebTest");
            assertEquals("It ran p.A in the recording, and " + nested.replace('/', '.') + " changed.", reason.message());
            assertEquals(List.of("class:" + nested, "class:p/A", "test:p.WebTest"), reason.path());
        }
    }

    /** What a skipped test would run is not in the recording, and its condition can have another answer now. */
    @Test
    void testClassWithASkippedTestFollowsTheGraph() {
        connectBTestWithA();
        inventory.get(":test").put("p.BTest", new TestCounts(3, 1, 0, new TreeMap<>(), new TreeMap<>()));
        head().body("p/A", "run()V", "2");
        changed(A);
        assertEquals("It depends on class:p/A, which changed. The recording does not show what all of its tests run, so "
                + "every connection counts.", scoped("p.ATest", "p.BTest").testReasons().get("p.BTest").message());
        // Complete in one task and not in another one.
        inventory.get(":test").put("p.BTest", new TestCounts(3, 0, 0, new TreeMap<>(), new TreeMap<>()));
        scoped("p.ATest");
        base.test(":it", "p/BTest", "p/B");
        head = base.copy().body("p/A", "run()V", "2");
        inventory.get(":it").put("p.BTest", new TestCounts(3, 1, 0, new TreeMap<>(), new TreeMap<>()));
        scoped("p.ATest", "p.BTest");
    }

    /** The recording is no evidence for what another change of the same change set does, so each one has its own rule. */
    @Test
    void severalChangesOfOneChangeSetAddUp() {
        connectBTestWithA();
        base.production("p/C", "run()V=1").uses("p/WebTest", "p/B");
        coverage.put("p.OtherTest", set("p/C"));
        base.test(":test", "p/OtherTest");
        ran(":test", "p.OtherTest");
        // The changed B can call A now. A test gets there only through B, which it ran before.
        head().body("p/A", "run()V", "2").body("p/B", "run()V", "2");
        changed(A);
        changed("src/main/java/p/B.java");
        scoped("p.ATest", "p.BTest", "p.WebTest");
        // A file that can send a test another way follows its own edges.
        base.files.add("rules.txt");
        base.edge("class:p/C", "file:rules.txt", "view");
        head = base.copy().body("p/A", "run()V", "2");
        changes.clear();
        changed(A);
        changed("rules.txt");
        scoped("p.ATest", "p.OtherTest");
    }

    /** Without the full run, only tests that use a context run for code of the start, so the graph has to add the others. */
    @Test
    void codeThatRanAtBootFollowsTheGraphIfItDoesNotRunEverything() {
        connectBTestWithA();
        boot.put("p/A", set("boot()V"));
        head().body("p/A", "boot()V", "2");
        changed(A);
        full("BOOT_METHOD_CHANGED");
        escalateOnBoot = false;
        assertTrue(scoped("p.ATest", "p.BTest", "p.WebTest").testReasons().get("p.BTest").message()
                .endsWith("It ran at the start of a shared context."));
    }

    /**
     * A known limit of 'recorded'. ATest ran the class that fills a static field of B, for example in the static
     * initializer of B, and BTest got the value without running that class. Only the graph connects the two.
     */
    @Test
    void stateThatAnotherTestLeftInTheJvmIsSeenByTheGraphOnly() {
        base.body("p/B", "<clinit>()V", "1");
        connectBTestWithA();
        initialized.add("p/B");
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/B"));
        head().body("p/A", "run()V", "2");
        changed(A);
        scoped("p.ATest");
        bodyChanges = BodyChanges.GRAPH;
        scoped("p.ATest", "p.BTest");
    }

    /** The shadow check compares the failures with {@code wouldSelect}, so a miss of this rule has to show there. */
    @Test
    void shadowRunAndKillSwitchShowWhatTheRuleWouldSelect() {
        connectBTestWithA();
        head().body("p/A", "run()V", "2");
        changed(A);
        for (boolean active : List.of(false, true)) {
            shadow = !active;
            killSwitch = active ? "Tripped." : null;
            bodyChanges = BodyChanges.RECORDED;
            Selection selection = full(active ? "KILLSWITCH_ACTIVE" : "SHADOW_MODE");
            assertEquals(Decision.SCOPED, selection.naturalDecision());
            assertEquals(set("p.ATest", "p.BTest"), selection.selectedTests().get(":test"));
            assertEquals(set("p.ATest"), selection.wouldSelect().get(":test"));
            bodyChanges = BodyChanges.GRAPH;
            assertEquals(set("p.ATest", "p.BTest"), select().wouldSelect().get(":test"));
        }
    }

    /** XTest ran X, which uses Y. ZTest ran only Z, which uses X. Nothing ran Y. */
    private void addChain() {
        base.production("p/Y", "run()V=1").production("p/X", "run()V=1").production("p/Z", "run()V=1")
                .uses("p/X", "p/Y").uses("p/Z", "p/X").test(":test", "p/XTest").test(":test", "p/ZTest");
        ran(":test", "p.XTest");
        ran(":test", "p.ZTest");
        coverage.put("p.XTest", set("p/X", "p/XTest"));
        coverage.put("p.ZTest", set("p/Z", "p/ZTest"));
        changed("src/main/java/p/Y.java");
    }

    private GraphFixture otherY() {
        head = base.copy().shape("p/Y", "2");
        return head;
    }

    @Test
    void walkEndsAtTheFirstClassThatRanInTheRecording() {
        addChain();
        otherY();
        assertEquals(new Reason("DEPENDENCY_CHANGED", "test:p.XTest", "It ran p.X in the recording, which depends on "
                + "p.Y, and p.Y changed. More than method bodies changed in it.",
                List.of("class:p/Y", "class:p/X", "test:p.XTest")), scoped("p.XTest").testReasons().get("p.XTest"));
        // A node that is no class cannot have a trace, so the walk goes through it.
        base.edges.removeIf(edge -> edge.target().equals("class:p/Y"));
        base.edge("route:beans/y", "class:p/Y", "bean").edge("class:p/X", "route:beans/y", "bean");
        otherY();
        scoped("p.XTest");
        // Without a trace of X, the next class with one is Z.
        coverage.put("p.XTest", set("p/XTest"));
        scoped("p.ZTest");
        coverage.put("p.XTest", set("p/X", "p/XTest"));
        bodyChanges = BodyChanges.GRAPH;
        scoped("p.XTest", "p.ZTest");
    }

    @Test
    void testWithAnIncompleteRecordingKeepsEveryConnection() {
        addChain();
        inventory.get(":test").put("p.ZTest", new TestCounts(2, 1, 0, new TreeMap<>(), new TreeMap<>()));
        otherY();
        assertEquals("It depends on class:p/Y, which changed. More than method bodies changed in it, so every "
                + "connection counts.", scoped("p.XTest", "p.ZTest").testReasons().get("p.ZTest").message());
    }

    /** Class X ran, and nothing shows that code of the nested class did. */
    @Test
    void traceOfTheClassAroundItDoesNotEndTheWalkAtANestedClass() {
        addChain();
        base.edges.removeIf(edge -> edge.target().equals("class:p/Y"));
        base.production("p/X$Names").uses("p/X$Names", "p/Y").uses("p/Z", "p/X$Names").uses("p/X", "p/X$Names");
        otherY();
        scoped("p.XTest", "p.ZTest");
        coverage.put("p.XTest", set("p/X", "p/X$Names", "p/XTest"));
        scoped("p.XTest");
    }

    /** An abstract method, a constant, and an annotation of an interface leave no trace, whatever a default method does. */
    @Test
    void walkGoesThroughAnInterfaceThatRan() {
        addChain();
        scoped();
        base.interfaceType("p/X");
        otherY();
        scoped("p.XTest", "p.ZTest");
    }

    /** Code reads the constants and components by reflection, which runs nothing. It cannot see another body in this way. */
    @Test
    void walkFromAnotherShapeGoesThroughEnumsAndRecordsThatRan() {
        addChain();
        for (String type : List.of("java/lang/Enum", "java/lang/Record")) {
            base.supertypes("p/X", type);
            otherY();
            scoped("p.XTest", "p.ZTest");
            head = base.copy().body("p/Y", "run()V", "2");
            scoped("p.XTest");
        }
    }

    @Test
    void classOfASharedContextAddsTheConnectedContextTests() {
        addChain();
        for (String test : List.of("ContextTest", "OtherContextTest")) {
            base.test(":it", "p/" + test);
            ran(":it", "p." + test);
            coverage.put("p." + test, set("p/" + test));
            contextTests.add("p." + test);
        }
        base.uses("p/ContextTest", "p/Z");
        boot.put("p/X", set("<init>()V"));
        otherY();
        Reason reason = scoped("p.ContextTest", "p.XTest").testReasons().get("p.ContextTest");
        assertEquals("It uses a shared context. p.X ran at the start of one and depends on p.Y, and p.Y changed. "
                + "More than method bodies changed in it.", reason.message());
        assertEquals(List.of("class:p/Y", "class:p/X", "test:p.ContextTest"), reason.path());
        boot.clear();
        scoped("p.XTest");
    }

    /**
     * Whoever has an object of X ran its constructor, so ZTest called the method of the supertype on another object, as
     * far as bodies go. Another shape of a class can be seen without an object.
     */
    @Test
    void callOfASupertypeEndsAtAnImplementationThatRanOnlyIfBodiesChanged() {
        base.production("p/S").interfaceType("p/S").production("p/X", "<init>()V=1", "run()V=1").supertypes("p/X", "p/S")
                .edge("dispatch:p/S", "class:p/X", EdgeKinds.SUBTYPE)
                .edge("class:p/B", "dispatch:p/S", EdgeKinds.DISPATCH);
        base.put("p/X$Part", "src/main/java/p/X.java", false, "run()V=1").uses("p/X", "p/X$Part");
        changed("src/main/java/p/X.java");
        coverage.put("p.ATest", set("p/X", "p/ATest"));
        head = base.copy().shape("p/X", "2");
        scoped("p.ATest", "p.BTest");

        // The bodies of a unit that ran at boot, without the full run: the recording does not decide about it alone.
        escalateOnBoot = false;
        boot.put("p/X$Part", set("run()V"));
        head = base.copy().body("p/X", "run()V", "2").body("p/X$Part", "run()V", "2");
        // A shared context has the object. WebTest is the test with a context.
        scoped("p.ATest", "p.BTest", "p.WebTest");
        // Nothing of X at boot. X can read the changed file.
        boot.clear();
        base.files.add("docs/rules.txt");
        base.edge("class:p/X", "file:docs/rules.txt", EdgeKinds.READS);
        head = null;
        changes.clear();
        changed("docs/rules.txt");
        scoped("p.ATest");
        // A shared context created one.
        boot.put("p/X", set("<init>()V"));
        scoped("p.ATest", "p.BTest");
        boot.clear();
        // Without a trace of X nothing is known about its objects.
        coverage.put("p.ATest", set("p/A", "p/ATest"));
        scoped("p.BTest");
    }

    /** A new method of a superclass replaces nothing in the code of X, but X has it now. */
    @Test
    void classesThatInheritFromAChangedClassOrCarryItAsAnAnnotationCountAsChanged() {
        for (boolean annotation : List.of(false, true)) {
            GraphFixture plain = base.copy();
            addChain();
            base.production("p/Mid").uses("p/X", "p/Mid").uses("p/Mid", "p/Y");
            if (annotation) {
                base.annotate("p/Mid", "p/Y").annotate("p/X", "p/Mid");
            } else {
                base.supertypes("p/Mid", "p/Y").supertypes("p/X", "p/Mid");
            }
            otherY();
            scoped("p.XTest", "p.ZTest");
            // With the same members, X does what it did unless Y runs.
            head = base.copy().body("p/Y", "run()V", "2");
            scoped("p.XTest");
            base = plain;
            changes.clear();
        }
    }

    /** XTest ran the initializer of X, and ZTest reads the static field, which leaves no trace. */
    @Test
    void classWithAStaticInitializerAddsTheTestsThatRanItsUsers() {
        addChain();
        base.body("p/X", "<clinit>()V", "1");
        otherY();
        Reason reason = scoped("p.XTest", "p.ZTest").testReasons().get("p.ZTest");
        assertEquals("It ran p.Z in the recording. That refers to p.X, which has a static initializer and depends on "
                + "p.Y, and p.Y changed. More than method bodies changed in it.", reason.message());
        assertEquals(List.of("class:p/Y", "class:p/X", "test:p.ZTest"), reason.path());

        // A user without a trace: the walk goes on to the next one.
        base.production("p/Reader").uses("p/B", "p/Reader").uses("p/Reader", "p/X");
        otherY();
        scoped("p.BTest", "p.XTest", "p.ZTest");

        // The user ran when a shared context started.
        base.test(":it", "p/ContextTest", "p/Z");
        ran(":it", "p.ContextTest");
        coverage.put("p.ContextTest", set("p/ContextTest"));
        contextTests.add("p.ContextTest");
        otherY();
        scoped("p.BTest", "p.XTest", "p.ZTest");
        boot.put("p/Z", set("<init>()V"));
        assertEquals("It uses a shared context, and p.Z ran at its start. That refers to p.X, which has a static "
                + "initializer and depends on p.Y, and p.Y changed. More than method bodies changed in it.",
                scoped("p.BTest", "p.ContextTest", "p.XTest", "p.ZTest").testReasons().get("p.ContextTest").message());

        // Only number literals of Groovy.
        base.body("p/X", "<clinit>()V", ClassInfo.GENERATED_BODY);
        otherY();
        scoped("p.XTest");
    }

    /** A known limit. Each Grails artefact has an initializer for its logger, so it says nothing about other fields. */
    @Test
    void staticStateOfAGrailsArtefactIsSeenByTheGraphOnly() {
        addChain();
        base.body("p/X", "<clinit>()V", "1").annotate("p/X", "grails/artefact/Artefact");
        otherY();
        scoped("p.XTest");
        bodyChanges = BodyChanges.GRAPH;
        scoped("p.XTest", "p.ZTest");
    }

    /** A mock of X runs nothing of X. */
    @Test
    void testThatRefersToTheLastClassItselfIsSelected() {
        addChain();
        base.put("p/ZTest$Inner", "src/test/java/p/ZTest.java", true).uses("p/ZTest$Inner", "p/X");
        otherY();
        // The nested class ran, so the walk from X ends without it.
        coverage.put("p.ZTest", set("p/Z", "p/ZTest", "p/ZTest$Inner"));
        assertEquals("It refers to p.X itself, which depends on p.Y, and p.Y changed. More than method bodies changed "
                + "in it.", scoped("p.XTest", "p.ZTest").testReasons().get("p.ZTest").message());
    }

    /** X only holds the path of the file, Z takes it from there, and nothing of X runs then. */
    @Test
    void walkGoesThroughTheClassesThatHoldThePathOfAFile() {
        addChain();
        base.files.add("docs/rules.txt");
        base.edge("class:p/X", "file:docs/rules.txt", EdgeKinds.READS);
        changes.clear();
        changed("docs/rules.txt");
        scoped("p.XTest", "p.ZTest");
        // Z gets the field through a subclass.
        base.edges.removeIf(edge -> edge.source().equals("class:p/Z"));
        base.production("p/Sub", "<init>()V=1").supertypes("p/Sub", "p/X").uses("p/Sub", "p/X").uses("p/Z", "p/Sub");
        coverage.put("p.BTest", set("p/Sub", "p/BTest"));
        head = null;
        scoped("p.BTest", "p.XTest", "p.ZTest");
        // A file with another kind of edge.
        base.edges.removeIf(edge -> edge.kind().equals(EdgeKinds.READS));
        base.edge("class:p/X", "file:docs/rules.txt", "view");
        head = null;
        scoped("p.XTest");
    }

    @Test
    void deletedClassReachesWhatRanAndAnUnreadableFileReachesEverything() {
        addChain();
        base.files.add("templates/x.html");
        base.edge("class:p/X", "file:templates/x.html", "view");
        otherY().remove("p/Y");
        changes.clear();
        changes.add(new ChangedFile("src/main/java/p/Y.java", Status.DELETED));
        assertEquals(set("p.XTest"), selectedByImpact(select()));

        head = base.copy();
        head.files.remove("templates/x.html");
        for (Status status : List.of(Status.DELETED, Status.EXCLUDED)) {
            changes.clear();
            changes.add(new ChangedFile("templates/x.html", status));
            assertEquals(set("p.XTest"), selectedByImpact(select()), status::toString);
        }
        // An unreadable file can depend on what changed.
        head = null;
        base.unanalyzable.put("templates/x.html", "unreadable");
        head().body("p/A", "run()V", "2");
        changes.clear();
        changed(A);
        assertEquals(set("p.ATest", "p.XTest", "p.ZTest"), selectedByImpact(select()));
    }

    /** What includes the page did not render, so no test that ran only the controller got to the changed page. */
    @Test
    void walkGoesThroughAPageOfWhichNothingButTheInitializerRan() {
        addViews();
        boot.clear();
        changed(ROW);
        boot.put("gsp_order_show", set("<clinit>()V"));
        scoped("p.WebTest");
        coverage.put("p.BTest", set("gsp_order_show"));
        assertEquals("It rendered " + SHOW + " in the recording, which depends on " + ROW + ", and " + ROW
                + " changed.", scoped("p.BTest").testReasons().get("p.BTest").message());
        // The class of the page uses a class that changed, and no test rendered it.
        coverage.put("p.BTest", set("p/BTest"));
        base.production("p/Y").uses("gsp_order_show", "p/Y");
        contextTests.clear();
        otherY();
        changes.clear();
        changed("src/main/java/p/Y.java");
        scoped("p.WebTest");
    }

    /** The new test reads the page. Only it can make an object of its anonymous class, so no shared context has one. */
    @Test
    void doubleOfANewTestIsNoWayToTheStartOfASharedContext() {
        base.files.add("docs/rules.txt");
        base.edge("class:p/Booted", "dispatch:p/Service", EdgeKinds.DISPATCH).production("p/Booted", "run()V=1");
        boot.put("p/Booted", set("run()V"));
        for (String nested : List.of("p/NewTest$1", "p/NewTest$Stub")) {
            head = base.copy().test(":test", "p/NewTest", nested)
                    .put(nested, "src/test/java/p/NewTest.java", true, "<init>()V=1").supertypes(nested, "p/Service")
                    .edge("class:" + nested, "file:docs/rules.txt", EdgeKinds.READS)
                    .edge("dispatch:p/Service", "class:" + nested, EdgeKinds.SUBTYPE);
            changes.clear();
            changed("docs/rules.txt");
            changes.add(new ChangedFile("src/test/java/p/NewTest.java", Status.ADDED));
            if (nested.endsWith("$1")) {
                // WebTest uses the context, and its connection ends at the class of the application.
                assertEquals(List.of(), select().escalations());
            } else {
                // A scanner can take a static nested class.
                full("BOOT_VIEW_CHANGED");
            }
        }
    }

    /** X only holds the path of the views, and Z checks whether an optional one exists. */
    @Test
    void newPageReachesTheUsersOfAClassThatHoldsItsPath() {
        addChain();
        head = base.copy().put("gsp_mail_footer", null, false, "run()V=1")
                .edge("class:gsp_mail_footer", "file:" + ROW, EdgeKinds.GSP_CLASS)
                .edge("file:" + ROW, "class:gsp_mail_footer", EdgeKinds.GSP_CLASS)
                .edge("class:p/X", "file:" + ROW, EdgeKinds.READS);
        head.files.add(ROW);
        changes.clear();
        changes.add(new ChangedFile(ROW, Status.ADDED));
        scoped("p.XTest", "p.ZTest");
    }

    /** ATest reads the changed page and has its own implementation of a service that code of the start calls. */
    @Test
    void testDoubleOutsideOfEverySharedContextIsNoWayToTheStartOfOne() {
        base.files.add("docs/rules.txt");
        base.put("p/ATest$1", "src/test/java/p/ATest.java", true, "<init>()V=1").supertypes("p/ATest$1", "p/Service")
                .edge("class:p/ATest$1", "file:docs/rules.txt", EdgeKinds.READS)
                .edge("dispatch:p/Service", "class:p/ATest$1", EdgeKinds.SUBTYPE)
                .edge("class:p/Booted", "dispatch:p/Service", EdgeKinds.DISPATCH).production("p/Booted", "run()V=1");
        boot.put("p/Booted", set("run()V"));
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/ATest$1"));
        changed("docs/rules.txt");
        scoped("p.ATest");
        bodyChanges = BodyChanges.GRAPH;
        full("BOOT_VIEW_CHANGED");
        bodyChanges = BodyChanges.RECORDED;
        // The recorder did not see it.
        coverage.put("p.ATest", set("p/A", "p/ATest"));
        full("BOOT_VIEW_CHANGED");
        // It ran in a shared context.
        coverage.put("p.ATest", set("p/A", "p/ATest", "p/ATest$1"));
        boot.put("p/ATest$1", set("<init>()V"));
        full("BOOT_VIEW_CHANGED");
        boot.remove("p/ATest$1");
        // A class of the application.
        base.put("p/ATest$1", "src/main/java/p/Impl.java", false, "<init>()V=1").supertypes("p/ATest$1", "p/Service");
        head = null;
        full("BOOT_VIEW_CHANGED");
    }
}
