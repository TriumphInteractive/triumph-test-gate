package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The optional member {@code unrelatedDirs} of a plan request, with a real repository. */
class UnrelatedFilesTest {

    @TempDir
    Path temp;

    private EngineProject project;

    @BeforeEach
    void record() throws Exception {
        project = new EngineProject(temp.toRealPath().resolve("repo"));
        project.repo.write("tool/src/main/java/t/Tool.java", "package t; class Tool { }\n");
        project.repo.write("tools/data.txt", "1\n");
        project.createWithBaseline();
    }

    private Map<String, Object> plan(String... unrelated) throws Exception {
        project.graph();
        Map<String, Object> request = project.planRequest();
        request.put("unrelatedDirs", List.of(unrelated).stream().map(project::path).toList());
        project.expect(0, "plan", request);
        return project.json("build/selection.json");
    }

    @Test
    void onlyFilesBelowTheNamedDirectoriesAreLeftOut() throws Exception {
        String tool = "tool/src/main/java/t/Tool.java";
        project.repo.write(tool, "package t; class Tool { int changed; }\n");
        project.repo.write("tool/new.txt", "new\n");
        Map<String, Object> selection = plan("tool");
        assertEquals(List.of(), EngineProject.codes(selection));
        assertEquals("SCOPED", selection.get("decision"));
        assertEquals(List.of("tool/new.txt", tool), selection.get("ignoredChanges"));
        assertEquals(List.of("SCOPED: 0 of 2 test classes (0.0%)",
                "  2 changed files belong to no project that a gated test task uses: tool/new.txt, " + tool),
                project.output.lines().toList());

        // The same start of a name is not the same directory.
        project.repo.write("tools/data.txt", "2\n");
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(plan("tool")));
    }

    @Test
    void withoutTheMemberEveryOtherProjectIsUnknown() throws Exception {
        project.repo.delete("tool/src/main/java/t/Tool.java");
        project.graph();
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(project.plan()));
        assertEquals(List.of(), EngineProject.codes(plan("tool")));
        // The repository itself is no project that a test has nothing to do with.
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(plan("")));
    }
}
