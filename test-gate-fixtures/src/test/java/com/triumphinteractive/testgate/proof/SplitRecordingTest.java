package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SplitRecordingTest {

    @Test
    void eachClassGoesToOnePartAndATaskWithoutClassesToTheFirst() {
        assertEquals(List.of(Map.of(":none", "*", ":it", List.of("p.X"), ":test", List.of("p.B")),
                Map.of(":test", List.of("p.A", "p.C"))),
                SplitRecording.divide(Map.of(":it", List.of("p.X"), ":none", List.of(), ":test",
                        List.of("p.A", "p.B", "p.C")), 2));
        assertThrows(IllegalArgumentException.class, () -> SplitRecording.divide(Map.of(":test", List.of("p.A")), 2));
    }
}
