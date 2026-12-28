package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlannedTestsTest {

    @TempDir
    Path directory;

    private PlannedTests read(String json) throws IOException {
        Path file = directory.resolve("selection.json");
        Files.writeString(file, json);
        return PlannedTests.of(file.toFile(), Json.read(file.toFile()), ":test");
    }

    @Test
    void includesSelectedClassesWithTheirNestedClasses() throws IOException {
        PlannedTests planned = read("""
                {"planId": "1", "decision": "SCOPED", "selectedTests": {":test": ["a.B", "a.With$Dollar"]}}""");
        assertTrue(planned.includes("a/B.class"));
        assertTrue(planned.includes("a/B$Inner$Deep.class"));
        assertTrue(planned.includes("a/With$Dollar.class"));
        assertTrue(planned.includes("a/With$Dollar$Inner.class"));
        assertFalse(planned.includes("a/With.class"));
        assertFalse(planned.includes("a/Bc.class"));
        assertFalse(planned.includes("B.class"));
        assertFalse(planned.nothingToRun());
    }

    @Test
    void fullRunsEverythingAndScopedWithoutTestsNothing() throws IOException {
        PlannedTests full = read("{\"planId\": \"1\", \"decision\": \"FULL\", \"selectedTests\": {}}");
        assertTrue(full.includes("a/Unknown.class"));
        assertFalse(full.nothingToRun());
        assertTrue(read("{\"planId\": \"1\", \"decision\": \"SCOPED\", \"selectedTests\": {\":x\": [\"a.B\"]}}")
                .nothingToRun());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "[]",
            "{",
            "{\"decision\": \"FULL\", \"selectedTests\": {}}",
            "{\"planId\": \"1\", \"selectedTests\": {}}",
            "{\"planId\": \"1\", \"decision\": \"scoped\", \"selectedTests\": {}}",
            "{\"planId\": \"1\", \"decision\": \"SCOPED\"}",
            "{\"planId\": \"1\", \"decision\": \"SCOPED\", \"selectedTests\": {\":test\": \"a.B\"}}",
            "{\"planId\": \"1\", \"decision\": \"SCOPED\", \"selectedTests\": {\":test\": [1]}}"})
    void rejectsAnythingElse(String json) {
        assertThrows(GradleException.class, () -> read(json));
    }

    @Test
    void rejectsAMissingPlan() {
        assertThrows(GradleException.class,
                () -> PlannedTests.reasons(directory.resolve("none.json").toFile(), "CODE"));
    }
}
