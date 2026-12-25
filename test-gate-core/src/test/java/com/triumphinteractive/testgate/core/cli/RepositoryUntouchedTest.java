package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine reads a repository. Git runs the filters of the repository while it compares files, and a filter such as
 * that of Git LFS installs its hooks wherever Git says that they are.
 */
class RepositoryUntouchedTest {

    private static final String DATA = "src/test/resources/expected.dat";

    @TempDir
    Path temp;

    private EngineProject project;
    private boolean lfs;

    @BeforeEach
    void create() throws Exception {
        project = new EngineProject(temp.toRealPath().resolve("repo"));
        Files.createDirectories(project.root);
        Process version = new ProcessBuilder("git", "lfs", "version").redirectErrorStream(true).start();
        version.getInputStream().readAllBytes();
        lfs = version.waitFor() == 0;
        if (lfs) {
            // What "git lfs install" sets for a user, here for the repository alone.
            project.repo.git("config", "filter.lfs.clean", "git-lfs clean -- %f");
            project.repo.git("config", "filter.lfs.smudge", "git-lfs smudge -- %f");
            project.repo.git("config", "filter.lfs.process", "git-lfs filter-process");
            project.repo.git("config", "filter.lfs.required", "true");
            project.repo.write(".gitattributes", "*.dat filter=lfs diff=lfs merge=lfs -text\n");
        }
        project.repo.write(DATA, "OK\n");
        project.createWithBaseline();
        project.repo.commit();
    }

    /** Every file and directory outside of {@code build}, which the requests of the test name for the outputs. */
    private SortedSet<String> files() throws IOException {
        try (Stream<Path> files = Files.walk(project.root)) {
            SortedSet<String> names = new TreeSet<>();
            for (Path file : files.toList()) {
                String name = project.root.relativize(file).toString().replace('\\', '/');
                // Git LFS keeps the content of its files below .git/lfs, which is its own store.
                if (!name.equals("build") && !name.startsWith("build/") && !name.startsWith(".git/lfs")) {
                    names.add(name);
                }
            }
            return names;
        }
    }

    private void assertSame(SortedSet<String> before, String command) throws IOException {
        SortedSet<String> now = files();
        SortedSet<String> created = new TreeSet<>(now);
        created.removeAll(before);
        SortedSet<String> removed = new TreeSet<>(before);
        removed.removeAll(now);
        assertEquals(List.of(), List.copyOf(created), command + " created files");
        assertEquals(List.of(), List.copyOf(removed), command + " removed files");
    }

    @Test
    void noCommandLeavesAFileInTheRepository() throws Exception {
        SortedSet<String> before = files();
        project.graph();
        assertSame(before, "graph");
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());
        assertSame(before, "merge");
        project.repo.commit();

        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.repo.write(DATA, "BAD\n");
        before = files();
        project.graph();
        assertSame(before, "graph");
        Map<String, Object> selection = project.plan();
        assertTrue(project.output.contains(DATA), project.output);
        assertEquals("FULL", selection.get("decision"), project.output);
        assertSame(before, "plan");

        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        assertSame(before, "verify");
        Map<String, Object> request = project.checkReceiptRequest();
        request.put("allowDirty", true);
        project.expect(0, "check-receipt", request);
        assertSame(before, "check-receipt");
    }

    /**
     * A clone can leave the content of the files of Git LFS on the server. Git calls the pointer that is in the
     * working tree then the same file as the content.
     */
    @Test
    void pointerOfGitLfsInsteadOfTheContentIsAChange() throws Exception {
        assumeTrue(lfs, "Git LFS is not installed");
        Map<String, Object> selection = project.plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);

        project.repo.git("config", "filter.lfs.smudge", "git-lfs smudge --skip -- %f");
        project.repo.git("config", "filter.lfs.process", "git-lfs filter-process --skip");
        project.repo.delete(DATA);
        project.repo.git("checkout", "--", DATA);
        assertTrue(Files.readString(project.root.resolve(DATA)).startsWith("version https://git-lfs"),
                "Git wrote the pointer");
        assertEquals("", project.repo.git("status", "--porcelain", "--", "src"), "Git calls the file unchanged");

        project.graph();
        selection = project.plan();
        assertEquals("FULL", selection.get("decision"), project.output);
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.contains(DATA), project.output);
    }
}
