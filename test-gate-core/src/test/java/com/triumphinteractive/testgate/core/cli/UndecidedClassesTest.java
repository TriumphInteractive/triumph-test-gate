package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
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

    /** A composed test annotation on the class path. */
    @Retention(RetentionPolicy.RUNTIME)
    @Test
    public @interface LibraryTest {
    }

    /** An annotation of a package. */
    public @interface LibraryMark {

        int value() default 0;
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
    void testComposedThroughALibraryAnnotationIsSelected() throws Exception {
        project.createWithBaseline();
        project.repo.write("src/test/java/p/LocalTest.java", "package p; @java.lang.annotation.Retention("
                + "java.lang.annotation.RetentionPolicy.RUNTIME) @" + LibraryTest.class.getCanonicalName()
                + " @interface LocalTest {}");
        project.repo.write("src/test/java/p/NewTest.java",
                "package p; class NewTest { @LocalTest void added() { throw new AssertionError(); } }");
        project.graph();
        Map<String, Object> unread = project.plan();
        assertEquals("FULL", unread.get("decision"), unread.toString());
        assertTrue(unread.get("escalations").toString().contains("LibraryTest, which cannot be read from the class "
                + "path of the tests that the gate was given"), unread.toString());

        // With the class path, the gate reads that the annotation is composed of a test annotation and no stereotype.
        project.testClasspath = Stream.of(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString()).toList();
        assertSelectedAndExpected("p.NewTest");
    }

    @Test
    void changedModuleDescriptorRunsEverything() throws Exception {
        String path = "src/main/java/module-info.java";
        project.repo.write(path, "module sample { exports p; }");
        project.createWithBaseline();
        project.repo.write(path, "/* the same */ module sample { exports p; }");
        project.graph();
        assertEquals("SCOPED", project.plan().get("decision"));
        project.repo.write(path, "module sample { }");
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("FULL", plan.get("decision"));
        assertTrue(plan.get("escalations").toString().contains("MODULE_CHANGED"), plan.toString());
    }

    @Test
    void differentPackageAnnotationsInMainAndTestAreAnOrdinaryLayout() throws Exception {
        String path = "src/test/java/p/package-info.java";
        project.repo.write("src/main/java/p/package-info.java", "@Deprecated package p;");
        project.repo.write(path, "@" + LibraryMark.class.getCanonicalName() + " package p;");
        project.createWithBaseline();
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));
        project.repo.write(path, "/** Same. */ @" + LibraryMark.class.getCanonicalName() + " package p;");
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), plan.toString());
        assertEquals(Map.of(":test", List.of()), plan.get("selectedTests"));
        project.repo.write(path, "@" + LibraryMark.class.getCanonicalName() + "(1) package p;");
        project.policy.put("enforceAppendOnlyTestEdits", false);
        project.graph();
        assertEquals(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")), project.plan().get("selectedTests"));
    }

    @Test
    void newHelperWithALibraryTypeNeedsNoNewBaseline() throws Exception {
        project.createWithBaseline();
        addHelper();
        project.graph();
        for (boolean full : new boolean[] {false, true}) {
            Map<String, Object> request = project.planRequest();
            request.put("forceFull", full);
            project.expect(0, "plan", request);
            Map<String, Object> plan = project.json("build/selection.json");
            assertEquals(Map.of(":test", full ? List.of("p.AdderTest", "p.Helper", "p.UpperTest") : List.of("p.Helper")),
                    plan.get("selectedTests"));
            project.clearResults();
            if (full) {
                project.report("AdderTest", "one()");
                project.expect(2, "verify", project.verifyRequest());
                assertTrue(project.errors.contains("p.UpperTest") && !project.errors.contains("p.Helper"), project.errors);
                project.report("UpperTest", "one()");
            }
            project.expect(0, "verify", project.verifyRequest());
            assertTrue(project.output.contains("Note: p.Helper"), project.output);
            assertTrue(project.json("build/receipt.json").get("notices").toString().contains("p.Helper"));

            Files.delete(project.root.resolve("build/marker"));
            project.expect(2, "verify", project.verifyRequest());
            // Reports of a task that did not finish are refused as a whole. Without any, the class itself is missing.
            assertTrue(project.errors.contains(full ? "TEST_OWNERS: :test has test reports in "
                    : "TEST_NOT_EXECUTED: p.Helper"), project.errors);
        }
        project.clearResults();
        project.report("Helper", "!inherited()");
        project.expect(2, "verify", project.verifyRequest());
    }

    @Test
    void mergeAndExplainNameUndecidedClasses() throws Exception {
        project.createWithBaseline();
        addHelper();
        project.repo.commit();
        project.graph();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());
        assertTrue(project.output.contains("No tests ran in 1 class that depends on a library and may be a test. "
                + "The gate does not expect it until it changes: p.Helper"), project.output);
        assertFalse(project.output.contains("tags"), project.output);
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));

        Map<String, Object> request = project.with("headGraph", project.path("build/graph.json"));
        request.put("baseline", project.planRequest().get("baseline"));
        request.put("file", "src/test/java/p/Helper.java");
        request.put("test", null);
        project.expect(0, "explain", request);
        assertTrue(project.output.contains("p.Helper depends on a library"), project.output);
        request.put("file", "src/main/java/p/Adder.java");
        project.expect(0, "explain", request);
        assertFalse(project.output.contains("library"), project.output);
    }

    /** A library type without tests, which the scanner cannot know. */
    private void addHelper() throws Exception {
        project.repo.write("src/test/java/p/Helper.java",
                "package p; class Helper extends org.objectweb.asm.ClassVisitor { Helper() { super(0); } }");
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
