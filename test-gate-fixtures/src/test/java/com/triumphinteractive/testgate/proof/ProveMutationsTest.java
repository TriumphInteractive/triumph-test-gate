package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProveMutationsTest {

    private static final Map<String, Object> PLAN = Map.of("planId", "plan-1");

    @TempDir
    Path directory;

    /** Selected for the task in which it passes, the class must not hide that it fails in the other task. */
    @Test
    void sameClassInTwoTasksIsTwoTests() throws IOException {
        report("test", "p.SharedTest", 0);
        report("strict", "p.SharedTest$Nested", 1);
        ProveMutations.Reports reports = ProveMutations.reports(workspace());
        assertEquals(Set.of(":test p.SharedTest", ":strict p.SharedTest"), reports.all());
        assertEquals(Set.of(":strict p.SharedTest"), reports.red());
        assertEquals(Set.of(":test p.SharedTest"), ProveMutations.tests(
                Map.of("wouldSelect", Map.of(":test", List.of("p.SharedTest"), ":strict", List.of())), "wouldSelect"));
    }

    /** Left out, it would be neither red nor missing for a mutant that needs no complete run. */
    @Test
    void reportThatCannotBeReadIsAnError() throws IOException {
        Path file = directory.resolve("build/test-results/test/TEST-p.OneTest.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<testsuite name=\"p.OneTest\" errors=\"0\" failures=\"1\">");
        assertThrows(IllegalStateException.class, () -> ProveMutations.reports(workspace()));
    }

    @Test
    void killCountsOnlyIfTheGateReportedIt() throws IOException {
        SortedSet<String> red = new TreeSet<>(Set.of(":test p.OneTest"));
        // A build that failed for another reason than its tests, such as a broken task, has red reports as well.
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, red));

        receipt("plan-1", "FAILED", 1);
        assertNull(ProveMutations.unreported(workspace(), PLAN, red));

        receipt("plan-0", "FAILED", 1);
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, red), "receipt of another plan");
        receipt("plan-1", "PASSED", 1);
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, red), "the gate passed");
        receipt("plan-1", "FAILED", 0);
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, red), "failed for something else");
    }

    private Workspace workspace() {
        return new Workspace(directory, directory);
    }

    private void receipt(String planId, String outcome, int failed) throws IOException {
        CanonicalJson.writeFile(directory.resolve("build/test-gate/receipt.json"), Map.of("planId", planId, "outcome",
                outcome, "executedInventory", Map.of(":test", Map.of("p.OneTest", Map.of("failed", failed),
                        "p.TwoTest", Map.of("failed", 0)))));
    }

    private void report(String task, String name, int failures) throws IOException {
        Path file = directory.resolve("build/test-results").resolve(task).resolve("TEST-" + name + ".xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<testsuite name=\"" + name + "\" tests=\"1\" skipped=\"0\" failures=\"" + failures
                + "\" errors=\"0\">");
    }
}
