package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.ChangedFile;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.LibraryAnnotations;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * From compiled classes to the selection: which tests count as readers of class files, by which ways a test reaches
 * the library, and which changes they are selected for.
 */
class ClassReaderReachTest {

    private static final String HELPER = "src/main/java/p/MainHelper.java";
    private static final Set<String> READERS = Set.of("p.ByAnnotation", "p.ByField", "p.ByParent", "p.ByHelper");
    private static final Set<String> NONE = Set.of();

    @TempDir
    Path temp;

    private TestProject project;
    private DependencyGraph base;
    private boolean readerRanAtBoot;
    private final List<ChangedFile> changes = new ArrayList<>();

    @BeforeEach
    void compileProject() throws Exception {
        project = new TestProject(temp)
                .library("com/tngtech/archunit/junit/ArchTest.java",
                        "package com.tngtech.archunit.junit; public @interface ArchTest { }")
                .library("com/tngtech/archunit/junit/AnalyzeClasses.java",
                        "package com.tngtech.archunit.junit; public @interface AnalyzeClasses { }")
                .library("org/springframework/boot/test/context/SpringBootTest.java",
                        "package org.springframework.boot.test.context; public @interface SpringBootTest { }")
                .write(HELPER, "package p;\nclass MainHelper { org.objectweb.asm.ClassReader reader; }\n")
                .write("src/main/java/p/Plain.java", "package p;\nclass Plain { }\n")
                .write("src/test/java/p/Suite.java", """
                        package p;
                        import com.tngtech.archunit.junit.AnalyzeClasses;
                        import com.tngtech.archunit.junit.ArchTest;
                        import org.junit.jupiter.api.Test;
                        @AnalyzeClasses @interface Rules { }
                        @Rules class ByAnnotation { @Test void test() { } }
                        class ByField { @ArchTest static Object rule; }
                        abstract class Parent { org.objectweb.asm.ClassReader reader; @Test void test() { } }
                        class ByParent extends Parent { }
                        class TestHelper { MainHelper main; }
                        class ByHelper { TestHelper helper; @Test void test() { } }
                        @org.springframework.boot.test.context.SpringBootTest
                        class NoReader { Plain plain; @Test void test() { } }
                        """).compile();
        base = project.graph();
    }

    private Selection select() throws Exception {
        SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
        SortedMap<String, TestCounts> ran = new TreeMap<>();
        for (String test : base.tests().get(":test")) {
            coverage.put(test, new TreeSet<>(Set.of(test.replace('.', '/'))));
            ran.put(test, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>()));
        }
        SortedMap<String, SortedSet<String>> boot = new TreeMap<>();
        if (readerRanAtBoot) {
            boot.put("p/MainHelper", new TreeSet<>(Set.of("<init>()V")));
        }
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), boot, new TreeSet<>(), coverage,
                new TreeSet<>(), new TreeMap<>(Map.of(":test", ran)), new TreeMap<>());
        return ImpactSelector.select(new SelectionInput(baseline, base, project.graph(), List.of(), new TreeMap<>(),
                "b", new WorkingTree("h", true, List.copyOf(changes), new TreeMap<>()), new TreeMap<>(), true,
                new SelectionPolicy(List.of(), List.of(), true, BodyChanges.RECORDED, new TreeSet<>(),
                        new TreeMap<>(), path -> false, path -> false, path -> false),
                null, false, false, LibraryAnnotations.none()));
    }

    private void selects(Set<String> tests) throws Exception {
        readerRanAtBoot = false;
        Selection selection = select();
        assertEquals(List.of(), selection.escalations());
        assertEquals(Decision.SCOPED, selection.decision());
        assertEquals(tests, selection.selectedTests().get(":test"));

        readerRanAtBoot = true;
        assertEquals(tests.isEmpty() ? List.of() : List.of("BOOT_READS_CLASSES"),
                select().escalations().stream().map(Reason::code).toList());
    }

    @Test
    void testsReachTheLibraryByAnnotationFieldParentAndHelper() throws Exception {
        assertEquals(Set.of("p.ByAnnotation", "p.ByField", "p.ByParent", "p.ByHelper", "p.NoReader"),
                base.tests().get(":test"));
        selects(NONE);
    }

    @Test
    void readersAreSelectedForAddedChangedAndDeletedClasses() throws Exception {
        project.write("src/test/java/q/Unused.java", "package q;\nclass Unused { }\n").compile();
        changes.add(new ChangedFile("src/test/java/q/Unused.java", Status.ADDED));
        selects(READERS);

        base = project.graph();
        project.write("src/test/java/q/Unused.java", "package q;\nclass Unused { int value; }\n").compile();
        changes.set(0, new ChangedFile("src/test/java/q/Unused.java", Status.MODIFIED));
        selects(READERS);

        base = project.graph();
        Files.delete(temp.resolve("src/test/java/q/Unused.java"));
        Files.delete(project.classes("java", "test").resolve("q/Unused.class"));
        changes.set(0, new ChangedFile("src/test/java/q/Unused.java", Status.DELETED));
        selects(READERS);

        base = project.graph();
        project.write("src/test/java/q/package-info.java", "@Deprecated package q;\n").compile();
        changes.set(0, new ChangedFile("src/test/java/q/package-info.java", Status.ADDED));
        selects(READERS);
    }

    /** No class differs for the gate, but the line numbers in the class file do, and a reader sees them. */
    @Test
    void readersAreSelectedForASourceFileWhoseClassesStayTheSame() throws Exception {
        project.write("src/main/java/p/Plain.java", "package p;\n\n\n// a comment\nclass Plain { }\n").compile();
        assertEquals(base.classes(), project.graph().classes());
        changes.add(new ChangedFile("src/main/java/p/Plain.java", Status.MODIFIED));
        selects(READERS);
    }

    /** The known limit, stated as it is: a resource is no class, whatever a reader of the class path may list. */
    @Test
    void readersAreNotSelectedForADeclaredResource() throws Exception {
        String resource = "src/main/resources/templates/detail.html";
        DependencyGraph graph = base;
        base = new DependencyGraph(graph.commitSha(), graph.sourcesDigest(), graph.classes(), graph.edges(),
                graph.tests(), graph.undecidedTests(), new TreeSet<>(Set.of(resource)), graph.unanalyzableFiles(),
                graph.unknownUsers(), graph.calledNames());
        changes.add(new ChangedFile(resource, Status.MODIFIED));
        selects(NONE);
    }
}
