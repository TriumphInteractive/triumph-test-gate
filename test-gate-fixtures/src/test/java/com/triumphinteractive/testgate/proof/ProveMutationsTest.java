package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProveMutationsTest {

    @TempDir
    Path directory;

    /** Selected for the task in which it passes, the class must not hide that it fails in the other task. */
    @Test
    void sameClassInTwoTasksIsTwoTests() throws IOException {
        report("test", "p.SharedTest", 0);
        report("strict", "p.SharedTest$Nested", 1);
        ProveMutations.Reports reports = ProveMutations.reports(new Workspace(directory, directory));
        assertEquals(Set.of(":test p.SharedTest", ":strict p.SharedTest"), reports.all());
        assertEquals(Set.of(":strict p.SharedTest"), reports.red());
        assertEquals(Set.of(":test p.SharedTest"), ProveMutations.tests(
                Map.of("wouldSelect", Map.of(":test", List.of("p.SharedTest"), ":strict", List.of())), "wouldSelect"));
    }

    private void report(String task, String name, int failures) throws IOException {
        Path file = directory.resolve("build/test-results").resolve(task).resolve("TEST-" + name + ".xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<testsuite name=\"" + name + "\" tests=\"1\" skipped=\"0\" failures=\"" + failures
                + "\" errors=\"0\">");
    }
}
