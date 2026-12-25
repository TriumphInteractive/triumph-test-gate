package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine, the Gradle plugin, and the recorder each check the entries of policy.perCallCallbacks.
 * docs/callback-cases.json is the one table that all three are tested against, so that none accepts what another
 * one rejects.
 */
class CallbackCasesTest {

    private static final String KEY = "policy.perCallCallbacks";

    private static SortedMap<String, String> bind(String entry) {
        SortedMap<String, String> toolchain = new TreeMap<>();
        RecordingPolicy.bind(new StrictObject(Map.of("perCallCallbacks", List.of(entry)), "policy"), toolchain);
        return toolchain;
    }

    @Test
    void followsTheSharedTableOfCases() throws IOException {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of("../docs/callback-cases.json"));
        List<String> accepted = CanonicalJson.strings(cases.get("accepted"), "accepted");
        List<String> rejected = CanonicalJson.strings(cases.get("rejected"), "rejected");
        assertFalse(accepted.isEmpty() || rejected.isEmpty());

        for (String entry : accepted) {
            assertEquals(Set.of(KEY), bind(entry).keySet(), "'" + entry + "'");
        }
        for (String entry : rejected) {
            ConfigurationException failure = assertThrows(ConfigurationException.class, () -> bind(entry),
                    "'" + entry + "'");
            assertEquals(KEY, failure.option(), "'" + entry + "'");
            assertTrue(failure.getMessage().contains("'" + entry + "'"), failure.getMessage());
        }
    }

    /** The engine makes the toolchain key of the list itself. A build that sends it would decide what is bound. */
    @Test
    void theToolchainKeyOfTheListBelongsToTheEngine(@TempDir Path temp) throws Exception {
        EngineProject project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
        project.plan();
        project.toolchain.put(KEY, "0".repeat(64));
        for (boolean listed : List.of(false, true)) {
            if (listed) {
                project.policy.put("perCallCallbacks", List.of("a.b.Type.method"));
            }
            project.expect(4, "plan", project.planRequest());
            assertEquals("Configuration error (policy.perCallCallbacks): The engine reserves the toolchain key "
                    + "policy.perCallCallbacks.", project.errors.strip());
            assertFalse(Files.exists(project.root.resolve("build/selection.json")));
            project.expect(4, "merge", project.mergeRequest());
            project.expect(4, "verify", project.verifyRequest());
            assertTrue(project.errors.contains("reserves the toolchain key"), project.errors);
        }
    }
}
