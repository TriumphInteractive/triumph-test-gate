package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.policy.Glob;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

/**
 * The plugin and the engine both check globs. docs/glob-cases.json is the one table that both are tested against, so
 * that neither accepts what the other one rejects.
 */
class GlobCasesTest {

    private static final String OPTION = "testGate.policy.ignored";

    @Test
    void followsTheSharedTableOfCases() throws IOException {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of(System.getProperty("testgate.globCases")));
        List<String> accepted = CanonicalJson.strings(cases.get("accepted"), "accepted");
        List<String> rejected = CanonicalJson.strings(cases.get("rejected"), "rejected");
        assertFalse(accepted.isEmpty() || rejected.isEmpty());

        for (String glob : accepted) {
            assertDoesNotThrow(() -> TestGatePlan.requireGlobs(OPTION, List.of(glob)), "'" + glob + "'");
        }
        for (String glob : rejected) {
            GradleException failure = assertThrows(GradleException.class,
                    () -> TestGatePlan.requireGlobs(OPTION, List.of(glob)), "'" + glob + "'");
            assertTrue(failure.getMessage().startsWith(OPTION + " has the glob '" + glob + "', which "),
                    failure.getMessage());
        }
    }

    /** The engine itself, as the tests of the plugin have it on their class path, against the same table. */
    @Test
    void theEngineDecidesEachCaseAsThePluginDoes() throws IOException {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of(System.getProperty("testgate.globCases")));
        for (String glob : CanonicalJson.strings(cases.get("accepted"), "accepted")) {
            assertDoesNotThrow(() -> Glob.of(glob), "'" + glob + "'");
        }
        for (String glob : CanonicalJson.strings(cases.get("rejected"), "rejected")) {
            assertThrows(IllegalArgumentException.class, () -> Glob.of(glob), "'" + glob + "'");
        }
    }
}
