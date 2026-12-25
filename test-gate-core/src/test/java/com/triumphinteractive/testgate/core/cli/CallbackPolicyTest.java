package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallbackPolicyTest {

    private static final String KEY = "perCallCallbacks";
    private static final String METHOD = "a.b.Type$Handler.écrire";
    private static final String ALL = "org.example.Contract.*";
    private EngineProject project;

    @BeforeEach
    void record(@TempDir Path temp) throws Exception {
        project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
    }

    @Test
    void malformedEntryIsNamedAndLeavesNoPlan() throws Exception {
        project.plan();
        for (Object bad : List.of("", "method", ".read", "T.", "*.read", "x.*.read", "a..b.read", "a.T.get*",
                "x.T.**", "a.T.2read", "2.T.read", "x.T#read", "x.Class.class", "a.T.m()", "a.T. read",
                " a.T.read", "a.T.read ", "a.T.read,b.C.*", 42)) {
            project.policy.put(KEY, List.of(METHOD, bad));
            project.expect(4, "plan", project.planRequest());
            assertTrue(project.errors.startsWith("Configuration error (policy.perCallCallbacks): "), project.errors);
            assertTrue(project.errors.contains("'" + bad + "'"), project.errors);
            assertFalse(Files.exists(project.root.resolve("build/selection.json")));
        }
        project.policy.put(KEY, List.of("bad.*.name"));
        project.expect(4, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("bad.*.name"), project.errors);
    }

    @Test
    void callbackSetIsBoundToTheBaselineAndThePlan() throws Exception {
        project.policy.put(KEY, List.of());
        assertEquals("SCOPED", project.plan().get("decision"));
        project.policy.put(KEY, List.of(METHOD, ALL));
        assertEquals(List.of("TOOLCHAIN_MISMATCH"), EngineProject.codes(project.plan()), project.output);
        project.expect(0, "merge", project.mergeRequest());
        project.policy.put(KEY, List.of(ALL, METHOD, METHOD));
        var same = project.plan();
        assertEquals("SCOPED", same.get("decision"), project.output);
        String digest = Digests.sha256(CanonicalJson.write(List.of(METHOD, ALL)));
        assertEquals(digest, CanonicalJson.object(same.get("toolchain"), "toolchain").get("policy.perCallCallbacks"));
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        project.policy.put(KEY, List.of(METHOD));
        project.expectRefusedReceipt("TOOLCHAIN_CHANGED");
        for (var callbacks : List.of(List.of(METHOD), List.of(ALL, "a.b.Type.*"), List.of())) {
            project.policy.put(KEY, callbacks);
            assertEquals("FULL", project.plan().get("decision"), project.output);
        }
        project.policy.remove(KEY);
        assertEquals("FULL", project.plan().get("decision"));
    }
}
