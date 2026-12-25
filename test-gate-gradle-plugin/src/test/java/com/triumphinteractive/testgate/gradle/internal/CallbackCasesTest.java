package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

/**
 * The plugin checks the entries of testGate.policy.perCallCallbacks before a recording, the engine checks them in
 * every command that gets them, and the recorder reads them. docs/callback-cases.json is the one table that all
 * three are tested against, so that none accepts what another one rejects.
 */
class CallbackCasesTest {

    @Test
    void followsTheSharedTableOfCases() throws IOException {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of(System.getProperty("testgate.callbackCases")));
        List<String> accepted = CanonicalJson.strings(cases.get("accepted"), "accepted");
        List<String> rejected = CanonicalJson.strings(cases.get("rejected"), "rejected");
        assertFalse(accepted.isEmpty() || rejected.isEmpty());

        for (String entry : accepted) {
            assertDoesNotThrow(() -> RecordingOptions.requireCallbacks(Set.of(entry)), "'" + entry + "'");
        }
        for (String entry : rejected) {
            GradleException failure = assertThrows(GradleException.class,
                    () -> RecordingOptions.requireCallbacks(Set.of("a.b.Type.method", entry)), "'" + entry + "'");
            assertTrue(failure.getMessage().startsWith("testGate.policy.perCallCallbacks has the entry '" + entry
                    + "', which "), failure.getMessage());
        }
    }
}
