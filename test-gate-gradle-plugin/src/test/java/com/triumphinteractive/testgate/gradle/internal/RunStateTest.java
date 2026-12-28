package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Map;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RunStateTest {

    private static final File FILE = new File("run.json");

    @Test
    void onlyAStateWithoutAPartIsACompleteRun() {
        assertNull(RunState.parse(FILE, "{\"id\": \"1\"}").part());
        assertEquals(Map.of(), RunState.parse(FILE, "{\"id\": \"1\", \"part\": {}}").part());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "false", "\"\"", "[]", "0"})
    void aPartThatIsNoObjectIsNotTakenForAbsent(String part) {
        String message = assertThrows(GradleException.class,
                () -> RunState.parse(FILE, "{\"id\": \"1\", \"part\": " + part + "}")).getMessage();
        assertTrue(message.contains("is not a JSON object"), message);
    }

    @Test
    void theIdOfAPartSaysThatItIsOne() {
        RunState complete = new RunState("1", Map.of(), Map.of(), Map.of(), null);
        assertEquals("part-1", complete.withPart(Map.of()).id());
    }
}
