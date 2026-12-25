package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.graph.GraphJson;
import com.triumphinteractive.testgate.core.graph.Links;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinkedOutputTest {

    @Test
    void generatedClassBehindLinkedOutputChangesWithoutAnySourceEdit(@TempDir Path temp) throws Exception {
        EngineProject project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
        String source = "package generated; public class Value { public static int value() { return 1; } }";
        Path output = project.library("generated", "generated/Value.java", source);
        Path link = project.root.resolve("build/generated-classes");
        assertTrue(Links.createAny(link, output));
        project.libraries.clear();
        project.libraries.add(link);
        project.mainClassDirs.add("build/generated-classes");
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                if (generated.Value.value() != 1) throw new AssertionError("changed output");
                """));
        project.library("generated", "generated/Value.java", source.replace("return 1", "return 2"));
        project.libraries.remove(output);
        var plan = project.planAfterUpperTestBroke("changed output");
        assertEquals(Map.of(":test", List.of("p.UpperTest")), plan.get("selectedTests"), project.output);
        var graph = GraphJson.readFile(project.root.resolve("build/graph.json"));
        assertNull(graph.classes().get("generated/Value").sourceFile());
        project.clearResults();
        project.report("UpperTest", "!one()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");
        Files.delete(link);
    }

    @Test
    void linkedTestOutputRequiresARecordingMarker(@TempDir Path temp) throws Exception {
        EngineProject project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
        project.secondTask = ":integrationTest";
        Path output = project.library("extra", "generated/ExtraTest.java",
                "package generated; class ExtraTest { @org.junit.jupiter.api.Test void one() {} }");
        Path link = project.root.resolve("build/classes/it");
        assertTrue(Links.createAny(link, output));
        project.expect(0, "graph", project.graphRequest());
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains(":integrationTest did not run"), project.errors);
        Files.delete(link);
    }
}
