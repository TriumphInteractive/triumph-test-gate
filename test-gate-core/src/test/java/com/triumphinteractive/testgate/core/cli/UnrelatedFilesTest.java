package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The optional members of a plan request about other projects of the build, with a real repository. */
class UnrelatedFilesTest {

    private static final String UNRELATED = "unrelatedSourceDirs";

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

    private Map<String, Object> plan(String member, String directory) throws Exception {
        project.graph();
        Map<String, Object> request = project.planRequest();
        request.put(member, List.of(project.path(directory)));
        project.expect(0, "plan", request);
        return project.json("build/selection.json");
    }

    @Test
    void onlySourceFilesBelowTheNamedDirectoriesAreLeftOut() throws Exception {
        String tool = "tool/src/main/java/t/Tool.java";
        String script = "tool/src/main/java/t/New.groovy";
        project.repo.write(tool, "package t; class Tool { int changed; }\n");
        project.repo.write(script, "package t\nclass New { }\n");
        Map<String, Object> selection = plan(UNRELATED, "tool/src/main/java");
        assertEquals(List.of(), EngineProject.codes(selection));
        assertEquals("SCOPED", selection.get("decision"));
        assertEquals(List.of(script, tool), selection.get("ignoredChanges"));
        assertEquals(List.of("SCOPED: 0 of 2 test classes (0.0%)",
                "  2 changed files belong to no project that a gated test task uses: " + script + ", " + tool),
                project.output.lines().toList());

        // The same start of a name is not the same directory, and a data file is no source file.
        for (String other : List.of("tools/Other.java", "tool/src/main/java/t/data.txt", "tool/Other.java")) {
            project.repo.write(other, "2\n");
            assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(plan(UNRELATED, "tool/src/main/java")), other);
            project.repo.delete(other);
        }
        assertEquals(List.of(), EngineProject.codes(plan(UNRELATED, "tool/src/main/java")));
    }

    @Test
    void withoutTheMemberEveryOtherProjectIsUnknown() throws Exception {
        project.repo.write("tool/src/main/java/t/Tool.java", "package t; class Tool { int changed; }\n");
        project.graph();
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(project.plan()));
    }

    /** Whoever read it can have named a pattern, and there is no trace of that any more. */
    @Test
    void aDeletedSourceFileOfAnUnrelatedProjectRunsEverything() throws Exception {
        project.repo.delete("tool/src/main/java/t/Tool.java");
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(plan(UNRELATED, "tool/src/main/java")));
    }

    /** The graph knows who used the class, and not who read the file. */
    @Test
    void aDeletedSourceFileOfADependencyRunsEverything() throws Exception {
        String member = "dependencySourceDirs";
        project.repo.write("tool/src/main/java/t/New.java", "package t; class New { }\n");
        assertEquals(EngineProject.codes(plan(UNRELATED, "elsewhere")), EngineProject.codes(plan(member, "tool/src")));
        project.repo.delete("tool/src/main/java/t/New.java");
        project.repo.delete("tool/src/main/java/t/Tool.java");
        Map<String, Object> selection = plan(member, "tool/src/main/java");
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection));
        assertTrue(selection.get("escalations").toString().contains("which leaves no trace of the file"),
                selection.toString());
    }

    /**
     * The build does not name the directory any more, so nobody knows what read the file there. The class is the same.
     */
    @Test
    void aSourceFileThatLeavesAVanishedSourceDirectoryRunsEverything(@TempDir Path other) throws Exception {
        project = new EngineProject(other.toRealPath().resolve("repo"));
        String word = "package p;\npublic class Word { }\n";
        project.repo.write("optional/feature/p/Word.java", word);
        project.mainSourceDirs.add("optional/feature");
        project.createWithBaseline();
        project.repo.delete("optional/feature/p/Word.java");
        project.repo.write("src/main/java/p/Word.java", word);
        project.graph();
        assertEquals(List.of(), EngineProject.codes(project.plan()));
        project.mainSourceDirs.remove("optional/feature");
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection));
        assertTrue(selection.get("escalations").toString().contains("is in no source directory of this build"),
                selection.toString());
    }

    @Test
    void anEditBelowADirectoryThatCannotBeFollowedRunsEverything() throws Exception {
        assertEquals(List.of(), EngineProject.codes(plan("notFollowedDirs", "tool/src/main/java")));
        project.repo.write("tool/src/main/java/t/Tool.java", "package t; class Tool { int changed; }\n");
        Map<String, Object> selection = plan("notFollowedDirs", "tool/src/main/java");
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection));
        assertTrue(selection.get("escalations").toString().contains("does more with the sources of that project"),
                selection.toString());
    }
}
