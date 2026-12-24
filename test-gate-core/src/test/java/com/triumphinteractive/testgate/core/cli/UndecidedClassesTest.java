package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Classes that look harmless to the scanner must not turn a failing test into a receipt. */
public class UndecidedClassesTest {

    /** On the class path of the compiled project, but not one of its classes. */
    public interface LibraryContract {

        @Test
        default void inherited() {
            fail("library contract");
        }
    }

    @TempDir
    Path directory;
    private EngineProject project;

    @BeforeEach
    void createProject() throws Exception {
        project = new EngineProject(directory.toRealPath());
    }

    @Test
    void testInheritedFromALibraryInterfaceIsSelected() throws Exception {
        project.createWithBaseline();
        project.repo.write("src/test/java/p/NewTest.java", "package p; public class NewTest implements "
                + LibraryContract.class.getCanonicalName() + " {}");
        project.graph();
        assertSelectedAndExpected("p.NewTest");
    }

    @Test
    void classThatOnlyHasTheNameOfAPageIsNotNormalized() throws Exception {
        String path = "src/main/java/p/gsp_Data.java";
        String source = "package p; class gsp_Data { static final long LAST_MODIFIED = 10L;"
                + " long value() { return LAST_MODIFIED; } }";
        project.repo.write(".gitignore", "build/\n");
        project.repo.write(path, source);
        project.repo.write("src/test/java/p/gsp_DataTest.java", EngineProject.test("gsp_Data", "one",
                "if (new gsp_Data().value() != 10) throw new AssertionError();"));
        project.repo.commit();
        project.graph();
        project.shard("gsp_Data");
        project.report("gsp_DataTest", "one()");
        project.expect(0, "merge", project.mergeRequest());

        project.repo.write(path, source.replace("10L", "11L"));
        project.graph();
        assertSelectedAndExpected("p.gsp_DataTest");
    }

    private void assertSelectedAndExpected(String test) throws Exception {
        assertEquals(Map.of(":test", List.of(test)), project.plan().get("selectedTests"));
        project.clearResults();
        Files.delete(project.root.resolve("build/marker"));
        project.expect(2, "verify", project.verifyRequest());
    }
}
