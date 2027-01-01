package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.receipt.RunInput;
import com.triumphinteractive.testgate.core.receipt.RunVerifier;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.RunnableTests;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MarkdownSummaryTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path temp;

    private static SortedMap<String, SortedSet<String>> tests(Map<String, List<String>> map) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        map.forEach((task, classes) -> result.put(task, new TreeSet<>(classes)));
        return result;
    }

    private static SelectionDocument plan(String project, String mode, Selection selection, boolean enforceAppendOnly,
            SortedMap<String, String> editedTests) {
        return new SelectionDocument(selection,
                new RunnableTests(new TreeSet<>(selection.selectedTests().keySet()), new TreeMap<>()),
                "plan-1", mode, "origin/main", "head-sha",
                "cov-sha", "graph-sha", enforceAppendOnly, editedTests, BodyChanges.RECORDED, new TreeMap<>(),
                new TreeMap<>(), project, "src-sha", new TreeMap<>(), "unsealed");
    }

    @Test
    void scopedPlanRendersTableAndEditedTestWarning() {
        Selection selection = new Selection(Decision.SCOPED, Decision.SCOPED, "abcdef1234567", "9876543210fed", false,
                List.of(), List.of(), tests(Map.of(":it", List.of("p.FlowTest"), ":test", List.of("p.AdderTest"))),
                tests(Map.of(":it", List.of("p.FlowTest"), ":test", List.of("p.AdderTest"))),
                new TreeMap<>(), new TreeMap<>(), List.of());
        SortedMap<String, String> edited = new TreeMap<>(Map.of(
                "src/test/java/p/AdderTest.java", "changed an existing test method"));
        SelectionDocument doc = plan("app", "authoritative", selection, false, edited);
        SortedMap<String, SortedSet<String>> known = tests(Map.of(
                ":it", List.of("p.FlowTest", "p.OtherFlowTest"),
                ":test", List.of("p.AdderTest", "p.UpperTest", "p.LowerTest")));

        String md = MarkdownSummary.forPlan(doc, known);
        assertEquals("""
                ### Triumph Test Gate (`app`): SCOPED (plan, authoritative)

                Selected 2 of 5 test classes (40.0%).

                | Task | Selected | Total | Share |
                | --- | ---: | ---: | ---: |
                | `:it` | 1 | 2 | 50.0% |
                | `:test` | 1 | 3 | 33.3% |

                **Edited test warning:** 1 existing test file changed (review required):
                - `src/test/java/p/AdderTest.java`: changed an existing test method

                Baseline `abcdef1` -> HEAD `9876543`
                """, md);
    }

    @Test
    void shadowVerdictShowsWouldSelectMissedFailureAndKillSwitch() {
        SortedMap<String, SortedSet<String>> all = tests(Map.of(
                ":it", List.of("p.FlowTest"),
                ":test", List.of("p.AdderTest", "p.UpperTest", "p.OtherTest")));
        SortedMap<String, SortedSet<String>> would = tests(Map.of(
                ":it", List.of(),
                ":test", List.of("p.AdderTest")));
        Selection selection = new Selection(Decision.FULL, Decision.SCOPED, "1111111aaaaaa", "2222222bbbbbb", true,
                List.of(), List.of(new Reason("SHADOW_MODE", "", "Shadow mode runs every test.", List.of())),
                all, would, new TreeMap<>(), new TreeMap<>(), List.of());
        SelectionDocument doc = plan(".", "shadow", selection, true, new TreeMap<>());
        SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
        TestCounts pass = new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>());
        TestCounts fail = new TestCounts(1, 0, 1, new TreeMap<>(), new TreeMap<>());
        reports.put(":it", new TreeMap<>(Map.of("p.FlowTest", pass)));
        reports.put(":test", new TreeMap<>(Map.of("p.AdderTest", pass, "p.UpperTest", fail, "p.OtherTest", pass)));
        RunInput input = new RunInput(doc, ".", null, "src-sha", new TreeMap<>(), "unsealed", null, "head-sha",
                null, null, "cov-sha", new TreeMap<>(), new TreeMap<>(), reports, new TreeSet<>(), false);
        SortedMap<String, SortedSet<String>> missed = tests(Map.of(":test", List.of("p.UpperTest")));
        List<Reason> problems = List.of(
                new Reason("TEST_FAILED", ":test p.UpperTest", "p.UpperTest failed in :test.", List.of()),
                new Reason("MISSED_FAILURE", ":test p.UpperTest",
                        "p.UpperTest failed in :test, but the selector would not have chosen it.", List.of()));
        RunVerifier.Result result = new RunVerifier.Result(problems, missed, List.of());

        String md = MarkdownSummary.forVerdict(input, result, missed, "", true);
        assertTrue(md.contains("### Triumph Test Gate: FAILED (FULL, shadow)\n"), md);
        assertTrue(md.contains("Ran all 4 test classes (selector alone would have chosen 1 of 4 test classes (25.0%))."), md);
        assertTrue(md.contains("| `:test` | 3 | 1 | 3 | 33.3% | 1 |"), md);
        assertTrue(md.contains("**Shadow check:** the selector alone would have run 1 of 4 test classes (25.0%). "
                + "It would have MISSED the 1 test class that failed."), md);
        assertTrue(md.contains("- Missed: `:test` `p.UpperTest`"), md);
        assertTrue(md.contains("Kill-switch tripped:"), md);
        assertTrue(md.contains("- `SHADOW_MODE`: Shadow mode runs every test."), md);
        assertTrue(md.contains("- `MISSED_FAILURE`: p.UpperTest failed in :test"), md);
        assertTrue(md.contains("Baseline `1111111` -> HEAD `2222222` (dirty)"), md);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TASK_NOT_EXECUTED", "STALE_EXECUTION", "TEST_NOT_EXECUTED", "FEWER_TESTS", "NEW_SKIP"})
    void incompleteRunReportsThePlanInsteadOfClaimingEveryTestRan(String code) {
        var all = tests(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")));
        Selection selection = new Selection(Decision.FULL, Decision.SCOPED, "aaaaaaa", "bbbbbbb", false,
                List.of(), List.of(), all, tests(Map.of(":test", List.of("p.AdderTest"))),
                new TreeMap<>(), new TreeMap<>(), List.of());
        SelectionDocument doc = plan(".", "shadow", selection, false, new TreeMap<>());
        RunInput input = new RunInput(doc, ".", null, "src-sha", new TreeMap<>(), "unsealed", null, "head-sha",
                null, null, "cov-sha", new TreeMap<>(), new TreeMap<>(), new TreeMap<>(), new TreeSet<>(), false);
        RunVerifier.Result result = new RunVerifier.Result(
                List.of(new Reason(code, ":test", "Incomplete results.", List.of())), new TreeMap<>(), List.of());

        String md = MarkdownSummary.forVerdict(input, result, new TreeMap<>(), "", false);
        assertTrue(md.contains("FAILED (FULL, shadow)"), md);
        assertTrue(md.contains("Planned all 2 test classes"), md);
        assertTrue(md.contains("| Task | Planned | Would select | Total | Share |"), md);
        assertFalse(md.contains("Ran all"), md);
        assertFalse(md.contains("Shadow check:"), md);
    }

    @Test
    void escalationsAreDeduplicatedAndEscapedWithoutBreakingMarkdown() {
        Selection selection = new Selection(Decision.FULL, Decision.FULL, "aaaaaaa", "bbbbbbb", false, List.of(),
                List.of(new Reason("POLICY_PATH", "a|b.yml", "Rule matched a|b.yml\nnext line", List.of())),
                tests(Map.of(":test", List.of("p.AdderTest"))), tests(Map.of(":test", List.of())),
                new TreeMap<>(), new TreeMap<>(), List.of());
        SelectionDocument doc = plan(".", "authoritative", selection, false,
                new TreeMap<>(Map.of("src/test/`weird`|Test.java", "changed List<String> & body | name")));

        String md = MarkdownSummary.forPlan(doc, tests(Map.of(":test", List.of("p.AdderTest"))));
        assertTrue(md.contains("Selected all 1 test class."), md);
        assertFalse(md.contains("Ran all"), md);
        assertTrue(md.contains("- `POLICY_PATH`: Rule matched a\\|b.yml\\nnext line"), md);
        assertTrue(md.contains("- ``src/test/`weird`|Test.java``: changed List&lt;String> &amp; body \\| name"), md);
        assertFalse(md.contains("\r"), md);

        Selection shadowSelection = new Selection(Decision.FULL, Decision.SCOPED, "aaaaaaa", "bbbbbbb", false,
                List.of(), List.of(new Reason("SHADOW_MODE", "", "Shadow mode.", List.of())),
                tests(Map.of(":test", List.of("p.AdderTest", "p.UpperTest"))),
                tests(Map.of(":test", List.of("p.AdderTest"))), new TreeMap<>(), new TreeMap<>(), List.of());
        String shadowPlanMd = MarkdownSummary.forPlan(plan(".", "shadow", shadowSelection, false, new TreeMap<>()),
                tests(Map.of(":test", List.of("p.AdderTest", "p.UpperTest"))));
        assertTrue(shadowPlanMd.contains(
                "Selected all 2 test classes (selector alone would have chosen 1 of 2 test classes (50.0%))."),
                shadowPlanMd);
        assertTrue(shadowPlanMd.contains("| Task | Selected | Would select | Total | Share |"), shadowPlanMd);
    }

    @Test
    void writeAppendsToStepSummaryAndWarnsIfUnwritable() throws Exception {
        Path summaryFile = temp.resolve("out/summary.md");
        Path stepSummary = temp.resolve("github/step-summary.md");
        List<String> out = new ArrayList<>();

        MarkdownSummary.write(summaryFile, stepSummary, "### First\n", out::add);
        MarkdownSummary.write(summaryFile, stepSummary, "### Second\n", out::add);

        assertEquals("### Second\n", Files.readString(summaryFile, StandardCharsets.UTF_8));
        assertEquals("### First\n\n### Second\n\n", Files.readString(stepSummary, StandardCharsets.UTF_8));
        assertTrue(out.isEmpty(), out::toString);

        // Pointing GITHUB_STEP_SUMMARY at a directory cannot append, but emits a warning instead of throwing.
        Path directory = Files.createDirectory(temp.resolve("as-dir"));
        MarkdownSummary.write(summaryFile, directory, "### Third\n", out::add);
        assertEquals("### Third\n", Files.readString(summaryFile, StandardCharsets.UTF_8));
        assertEquals(1, out.size(), out::toString);
        assertTrue(out.getFirst().startsWith("Warning: could not append to GITHUB_STEP_SUMMARY"), out.getFirst());
    }

    @Test
    void mainPlanAndVerifyWriteSummaryAndRespectAppendStepSummary() throws Exception {
        EngineProject project = new EngineProject(temp.resolve("repo"));
        project.createWithBaseline();
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.graph();

        Path summaryFile = project.root.resolve("build/summary.md");
        Path stepSummary = temp.resolve("step-summary.md");
        Map<String, String> env = Map.of("GITHUB_STEP_SUMMARY", stepSummary.toString());

        // Plan with appendStepSummary=false writes summary.md only, not GITHUB_STEP_SUMMARY.
        Map<String, Object> planRequest = project.planRequest();
        planRequest.put("summary", summaryFile.toString().replace('\\', '/'));
        planRequest.put("appendStepSummary", false);
        assertEquals(0, run("plan", planRequest, env));
        assertTrue(Files.readString(summaryFile).contains("### Triumph Test Gate: SCOPED (plan, authoritative)"));
        assertFalse(Files.exists(stepSummary));

        // Plan preview with appendStepSummary=true appends to GITHUB_STEP_SUMMARY.
        planRequest.put("appendStepSummary", true);
        assertEquals(0, run("plan", planRequest, env));
        assertTrue(Files.readString(stepSummary).contains("### Triumph Test Gate: SCOPED (plan, authoritative)"));

        // Verify writes final verdict to summary.md and appends to GITHUB_STEP_SUMMARY.
        project.clearResults();
        project.report("AdderTest", "one()");
        project.repo.write("build/marker", (String) project.json("build/selection.json").get("planId"));
        Map<String, Object> verifyRequest = project.verifyRequest();
        verifyRequest.put("summary", summaryFile.toString().replace('\\', '/'));
        verifyRequest.put("appendStepSummary", true);
        assertEquals(0, run("verify", verifyRequest, env));
        assertTrue(Files.readString(summaryFile).contains("### Triumph Test Gate: PASSED (SCOPED, authoritative)"));
        assertTrue(Files.readString(stepSummary).contains("### Triumph Test Gate: PASSED (SCOPED, authoritative)"));
    }

    private int run(String command, Map<String, Object> request, Map<String, String> env) throws Exception {
        request.put("schemaVersion", 1);
        Path file = temp.resolve(command + "-" + System.nanoTime() + ".json");
        CanonicalJson.writeFile(file, request);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        return Main.run(new String[] {command, "--request", file.toString()}, env,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), CLOCK);
    }
}
