package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.GraphFixture;

/** The merge of shards from a real recording is tested in the runtime module, which writes them. */
class CoverageMergerTest {

    @TempDir
    Path directory;

    private Path shards;
    private Path reports;
    private Path owners;
    /** Else every result is one of the class that its report names. */
    private boolean written;
    private DependencyGraph graph = RuntimePagesTest.graph(List.of());
    private final SortedSet<String> excluded = new TreeSet<>();
    private Set<String> finished = Set.of(":test");
    /** The tasks that looked at a class file when the recording started; every task if {@code null}. */
    private Set<String> withClasses;

    @BeforeEach
    void createProject() throws IOException {
        shards = Files.createDirectories(directory.resolve("shards"));
        reports = Files.createDirectories(directory.resolve("reports"));
        Files.createDirectories(directory.resolve("main/p"));
        Files.createDirectories(directory.resolve("test/p"));
        Files.writeString(directory.resolve("main/p/A.class"), "A");
        Files.writeString(directory.resolve("test/p/ATest.class"), "ATest");
        report("p.ATest", "");
        owners = directory.resolve("owners.json");
    }

    /** @param ledger the test owners, without what the reports have of other classes */
    private void owners(Ledger ledger) throws IOException {
        ledger.addReports(JunitXmlReports.read(reports)).write(owners, ":test", "recording");
        written = true;
    }

    /** Each task has JVMs of its own. A task without a context has an empty set, which differs from none. */
    @Test
    void whatRanAtBootIsKeptForEachTask() throws IOException {
        Map<String, Object> unit = shard();
        unit.put("boot", Map.of());
        unit.put("contextTests", List.of());
        unit.put("compilingTests", List.of());
        write(1, unit);
        Map<String, Object> integration = shard();
        integration.put("task", ":it");
        write(2, integration);
        finished = Set.of(":test", ":it");

        CoverageBaseline baseline = merge(":test", ":it");
        SortedMap<String, SortedSet<String>> boot = new TreeMap<>(Map.of("p/A", new TreeSet<>(Set.of("<init>()V"))));
        assertEquals(Map.of(":it", boot, ":test", new TreeMap<>()), baseline.taskBoot());
        assertEquals(boot, baseline.bootMethods());
        assertEquals(baseline, CoverageJson.parse(CoverageJson.write(baseline), "coverage"));
    }

    @Test
    void shardsAreCombined() throws IOException {
        Map<String, Object> second = shard();
        second.put("boot", Map.of("p/A", List.of("run()V")));
        second.put("initialized", List.of("p/ATest"));
        write(1, shard());
        write(2, second);
        Files.writeString(shards.resolve("worker-3-1.json.tmp"), "left behind");

        CoverageBaseline baseline = merge();
        assertEquals(Map.of("p/A", new TreeSet<>(List.of("<init>()V", "run()V"))), baseline.bootMethods());
        assertEquals(Map.of(":test", baseline.bootMethods()), baseline.taskBoot());
        assertEquals(new TreeSet<>(List.of("p/A", "p/ATest")), baseline.initialized());
        assertEquals(Map.of("p.ATest", new TreeSet<>(List.of("p/A", "p/ATest"))), baseline.testCoverage());
        assertEquals(1, baseline.inventory().get(":test").get("p.ATest").tests());

        Path file = directory.resolve("coverage.json");
        CoverageJson.writeFile(file, baseline);
        assertEquals(baseline, CoverageJson.readFile(file));
        String text = Files.readString(file);
        for (String other : List.of(text + " ", text.replace("\"schemaVersion\": 4", "\"schemaVersion\": 3"),
                text.replace("\"tests\": 1", "\"tests\": -1"), text.replace("\"commitSha\"", "\"commit\""),
                text.replace("\"initialized\": [\n    \"p/A\"", "\"initialized\": [\n    \"p/Z\""))) {
            Files.writeString(file, other);
            assertThrows(JsonException.class, () -> CoverageJson.readFile(file), other);
        }
    }

    @Test
    void aTestThatCompiledAClassIsKeptAndMustBeRecorded() throws IOException {
        Map<String, Object> none = shard();
        none.put("compilingTests", List.of());
        write(1, none);
        assertEquals(Set.of(), merge().compilingTests());
        write(2, shard());
        CoverageBaseline baseline = merge();
        assertEquals(Set.of("p.ATest"), baseline.compilingTests());
        assertEquals(baseline, CoverageJson.parse(CoverageJson.write(baseline), "coverage"));
        assertEquals(baseline.compilingTests(), baseline.withSourceFiles(new TreeMap<>()).compilingTests());

        none.put("compilingTests", List.of("p.Other"));
        write(1, none);
        assertEquals(List.of("Test p.Other, which compiled a class, is not a recorded test class"), problems());
        // The recorder of another version of the gate does not say it.
        none.remove("compilingTests");
        write(1, none);
        assertEquals(1, problems().size(), problems().toString());
        none = shard();
        none.put("schemaVersion", 1);
        write(1, none);
        assertEquals(1, problems().size(), problems().toString());
    }

    @Test
    void anUnreliableShardIsAProblem() throws IOException {
        Map<String, Object> shard = shard();
        shard.put("complete", false);
        shard.put("uncertain", List.of("Test classes overlapped: a, b"));
        shard.put("task", ":other");
        write(1, shard);
        Files.writeString(shards.resolve("worker-2-1.json"), "");
        List<String> problems = problems();
        assertEquals(6, problems.size(), problems.toString());
        assertTrue(problems.contains(":other: Test classes overlapped: a, b"));
        assertTrue(problems.contains("Test class p.ATest of :test ran but is in no shard"));
    }

    @Test
    void classesMustMatchTheirFiles() throws IOException {
        write(1, shard());
        Files.writeString(directory.resolve("main/p/A.class"), "changed");
        assertEquals(List.of("Class p/A differs from its class file"), problems());
        Files.delete(directory.resolve("main/p/A.class"));
        assertEquals(List.of("Class p/A has no class file"), problems());
    }

    @Test
    void compiledTestsMustMatchTheRecordingOfTheirOwnTask() throws Exception {
        graph = new GraphFixture().test(":test", "p/ATest").test(":other", "p/ATest").data("base");
        Path alternate = Files.createDirectories(directory.resolve("alternate/p")).resolve("ATest.class");
        Files.writeString(alternate, "alternate");
        Path otherOwners = directory.resolve("other.json");
        var results = JunitXmlReports.read(reports);
        new Ledger().addReports(results).write(owners, ":test", "recording");
        new Ledger().addReports(results).write(otherOwners, ":other", "recording");
        ProjectLayout layout = new ProjectLayout(directory, directory, List.of(directory.resolve("main")),
                new TreeMap<>(Map.of(":test", List.of(directory.resolve("test")),
                        ":other", List.of(directory.resolve("alternate")))), List.of(), List.of(), List.of(),
                List.of(), new TreeSet<>());
        TestTaskSetup setup = new TestTaskSetup(new TreeMap<>(), excluded, List.of());
        java.util.concurrent.Callable<CoverageMerger.Merged> merge = () -> CoverageMerger.merge(layout, graph, shards,
                Map.of(":test", reports, ":other", reports), Map.of(":test", owners, ":other", otherOwners),
                "recording", new TreeMap<>(Map.of(":test", setup, ":other", setup)), Set.of(":test", ":other"),
                Set.of(":test", ":other"), "0".repeat(40), new TreeMap<>(), null);
        write(1, shard());
        Map<String, Object> other = shard();
        other.put("task", ":other");
        write(2, other);
        assertTrue(assertThrows(CoverageException.class, merge::call).problems().toString().contains("p/ATest"));
        other.put("classes", Map.of("p/A", Digests.sha256("A"), "p/ATest", Digests.sha256("alternate")));
        write(2, other);
        assertEquals(Set.of(":test", ":other"), merge.call().coverage().inventory().keySet());
        Files.writeString(alternate, "stale");
        assertTrue(assertThrows(CoverageException.class, merge::call).problems().toString().contains("p/ATest"));
        Files.delete(alternate);
        other.put("classes", shard().get("classes"));
        write(2, other);
        assertTrue(assertThrows(CoverageException.class, merge::call).problems().toString().contains("p/ATest"));
    }

    @Test
    void aClassWithOtherLettersInItsNameIsAnotherClass() throws IOException {
        Files.move(directory.resolve("main/p/A.class"), directory.resolve("main/p/moved"));
        Files.move(directory.resolve("main/p/moved"), directory.resolve("main/p/a.class"));
        write(1, shard());
        assertEquals(List.of("Class p/A has no class file"), problems());
    }

    @Test
    void pagesCompiledAtRunTimeGetTheNameOfTheirPrecompiledClass() throws IOException {
        graph = RuntimePagesTest.graph(List.of(), "a.gsp", "gsp_a_gsp");
        String page = RuntimePages.className(directory.resolve("shop/grails-app/views/a.gsp"));
        for (int i = 1; i < 3; i++) {
            Map<String, Object> shard = shard();
            shard.put("classes", Map.of("p/A", Digests.sha256("A"), "p/ATest", Digests.sha256("ATest"),
                    page, Digests.sha256("compiled at " + i), page + "$_run_closure1", "", "test_123", ""));
            shard.put("boot", Map.of(page, List.of("run()Ljava/lang/Object;")));
            shard.put("initialized", List.of(page));
            shard.put("tests", Map.of("p.ATest", List.of(page, page + "$_run_closure1", "p/A", "test_123")));
            write(i, shard);
        }
        CoverageBaseline baseline = merge();
        assertEquals(new TreeSet<>(List.of("gsp_a_gsp", "gsp_a_gsp$_run_closure1", "p/A")),
                baseline.testCoverage().get("p.ATest"));
        assertEquals(new TreeSet<>(List.of("gsp_a_gsp")), baseline.bootMethods().keySet());
        assertEquals(new TreeSet<>(List.of("gsp_a_gsp")), baseline.initialized());

        graph = RuntimePagesTest.graph(List.of());
        assertEquals(List.of("Page class " + page + " belongs to no known .gsp file"), problems());
    }

    @Test
    void aClassWithoutADigestIsRejected() throws IOException {
        Map<String, Object> shard = shard();
        shard.put("boot", Map.of("p/B", List.of("run()V")));
        write(1, shard);
        assertTrue(problems().contains("worker-1-1.json is not a valid shard: no digest for p/B"));
    }

    @Test
    void theRunMustBeGreenAndReported() throws IOException {
        write(1, shard());
        report("p.ATest", "<failure/>");
        assertEquals(List.of("Test class p.ATest of :test failed"), problems());
        report("p.ATest", "<skipped/>");
        assertEquals(1, merge().inventory().get(":test").get("p.ATest").skipped());
        Files.delete(reports.resolve("TEST-p.ATest.xml"));
        assertEquals(List.of("Test class p.ATest of :test is in a shard but has no result: it started, and nothing "
                + "says what it ran. Give it a test, or leave it out of the task."), problems());
        Files.delete(reports);
        assertEquals(List.of("The test reports of :test are missing"), problems());
    }

    /** A report names an inherited nested class as it is declared. The test owners say that p.ATest ran it. */
    @Test
    void resultsCountForTheTestClassThatTheTestOwnersName() throws IOException {
        write(1, shard());
        report("p.Base$Cases", "");
        owners(new Ledger().tests(List.of("p.ATest", "p.Base$Cases"), "a", 1, 0, 0));
        TestCounts counts = merge().inventory().get(":test").get("p.ATest");
        assertEquals(2, counts.tests());
        assertEquals(Map.of("p.ATest", Map.of("a", 1), "p.Base$Cases", Map.of("a", 1)), counts.methods());
    }

    /** The recorder names the class that ran, which is the suite and not the class that it lists. */
    @Test
    void recorderAndTestOwnersMustNameTheSameClass() throws IOException {
        write(1, shard());
        owners(new Ledger().tests(List.of("p.AllSuite", "p.ATest"), "a", 1, 0, 0));
        assertEquals(List.of("Test class p.ATest of :test is in a shard but has no result: it started, and nothing "
                + "says what it ran. Give it a test, or leave it out of the task.",
                "Test class p.AllSuite of :test ran but is in no shard. It ran tests of p.ATest."), problems());
    }

    /** Nothing says which class ran what, so the other checks of the reports say nothing either. */
    @Test
    void recordingWithoutUsableTestOwnersIsRefused() throws IOException {
        write(1, shard());
        written = true;
        assertEquals(List.of(":test has no test owners (" + owners + "). The task writes them each time it runs for "
                + "the gate or for a recording. Run the build again."), problems());
        new Ledger().write(owners, ":test", "earlier");
        assertEquals(List.of(":test has test owners that are not usable (" + owners + "): they belong to another run "
                + "than the execution marker of the task. Run the build again."), problems());
    }

    @Test
    void everyTaskWithClassesMustHaveFinished() throws IOException {
        write(1, shard());
        report("p.ATest", "");
        finished = Set.of();
        List<String> notRun = List.of(":test did not run in this recording. Take a task that can be skipped out of "
                + "testGate.testTasks");
        assertEquals(notRun, problems());
        Files.delete(shards.resolve("worker-1-1.json"));
        // Something deleted the class after the start, so the task would look like one that never had a class.
        Files.delete(directory.resolve("test/p/ATest.class"));
        assertEquals(notRun, problems());
        withClasses = Set.of();
        assertEquals(new TreeMap<>(Map.of(":test", new TreeMap<>())), merge().inventory());
    }

    /** A shard is there from the start of its test JVM, whatever ran in it. */
    @Test
    void everyTestJvmMustHaveLeftAShard() throws IOException {
        report("p.ATest", "<skipped/>");
        Map<String, Object> withoutTests = shard();
        withoutTests.put("tests", Map.of());
        withoutTests.put("contextTests", List.of());
        withoutTests.put("compilingTests", List.of());
        write(1, withoutTests);
        write(2, withoutTests);
        Ledger ledger = new Ledger().testJvms(2);
        owners(ledger);
        assertEquals(1, merge().inventory().get(":test").get("p.ATest").skipped());

        String lost = ":test started 2 test JVMs, and only %d of them left a usable shard. Nothing says what ran in "
                + "the others. Do not delete the files of the test gate while the build runs, and record again";
        Files.delete(shards.resolve("worker-1-1.json"));
        assertEquals(List.of(lost.formatted(1)), problems());
        Files.delete(shards.resolve("worker-2-1.json"));
        assertEquals(List.of(lost.formatted(0)), problems());
        Files.delete(shards);
        assertEquals(List.of(lost.formatted(0)), problems());

        // A filter of Gradle can leave out every class before a test JVM starts.
        Files.delete(reports.resolve("TEST-p.ATest.xml"));
        new Ledger().testJvms(0).write(owners, ":test", "recording");
        assertEquals(new TreeMap<>(Map.of(":test", new TreeMap<>())), merge().inventory());
    }

    private List<String> problems() {
        return assertThrows(CoverageException.class, this::merge).problems();
    }

    private CoverageBaseline merge() throws IOException {
        return merge(":test");
    }

    private CoverageBaseline merge(String... tasks) throws IOException {
        SortedMap<String, List<Path>> tests = new TreeMap<>();
        SortedMap<String, Path> results = new TreeMap<>();
        SortedMap<String, Path> ledgers = new TreeMap<>();
        SortedMap<String, TestTaskSetup> setups = new TreeMap<>();
        for (String task : tasks) {
            tests.put(task, List.of(directory.resolve("test")));
            results.put(task, reports);
            ledgers.put(task, task.equals(":test") ? owners : directory.resolve("owners-" + task.substring(1) + ".json"));
            setups.put(task, new TestTaskSetup(new TreeMap<>(), excluded, List.of()));
        }
        ProjectLayout layout = new ProjectLayout(directory, directory, List.of(directory.resolve("main")),
                tests, List.of(), List.of(), List.of(),
                List.of(), new TreeSet<>());
        if (!written && Files.isDirectory(reports)) {
            for (String task : tasks) {
                new Ledger().addReports(JunitXmlReports.read(reports)).write(ledgers.get(task), task, "recording");
            }
        }
        return CoverageMerger.merge(layout, graph, shards, results, ledgers,
                "recording", setups, withClasses == null ? Set.of(tasks) : withClasses,
                finished, "0".repeat(40), new TreeMap<>(Map.of("java", "21")), null).coverage();
    }

    private void write(int pid, Map<String, Object> shard) throws IOException {
        CanonicalJson.writeFile(shards.resolve("worker-" + pid + "-1.json"), shard);
    }

    private void report(String name, String result) throws IOException {
        Files.writeString(reports.resolve("TEST-" + name + ".xml"), "<testsuite name='" + name + "'><testcase name='a' "
                + "classname='" + name + "'>" + result + "</testcase></testsuite>");
    }

    private static Map<String, Object> shard() {
        Map<String, Object> shard = new TreeMap<>(Map.of(
                "schemaVersion", 2,
                "task", ":test",
                "complete", true,
                "uncertain", List.of(),
                "classes", Map.of("p/A", Digests.sha256("A"), "p/ATest", Digests.sha256("ATest")),
                "boot", Map.of("p/A", List.of("<init>()V")),
                "initialized", List.of("p/A"),
                "tests", Map.of("p.ATest", List.of("p/A", "p/ATest")),
                "contextTests", List.of("p.ATest"),
                "stats", Map.of("boots", 1)));
        shard.put("compilingTests", List.of("p.ATest"));
        return shard;
    }
}
