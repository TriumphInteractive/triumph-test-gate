package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An annotation of a library on a test class. What it is composed of is in the library, so the gate reads it from the
 * class path of the tests. The existing test scans the package with the real Spring and fails if it finds a bean.
 */
class LibraryAnnotationsTest {

    private static final String ANNOTATION = """
            package library;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;
            @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
            @Retention(RetentionPolicy.RUNTIME)
            META
            public @interface NAME {
            }
            """;

    /** Scans the package of the project with Spring, as a test with a context of the application does. */
    private static final String COMPONENT_SCAN = EngineProject.test("Upper", "one", """
            new Upper().of("x");
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext("p")) {
                var beans = java.util.Arrays.stream(context.getBeanDefinitionNames())
                        .filter(name -> !name.startsWith("org.springframework.")).sorted().toList();
                if (!beans.isEmpty()) {
                    throw new AssertionError("Spring found the beans " + beans);
                }
            }""");

    private static Path template;

    @TempDir
    Path temp;

    private EngineProject project;
    private Path library;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        new EngineProject(template).createWithBaseline();
    }

    @BeforeEach
    void recordWithALibrary() throws Exception {
        project = EngineProject.copyOf(template, temp.toRealPath().resolve("repo"));
        library = project.library("labels",
                "library/SharedComponent.java", annotation("SharedComponent", "@org.springframework.stereotype.Component"),
                "library/Indirect.java", annotation("Indirect", "@SharedComponent"),
                "library/Group.java", annotation("Group", ""),
                "library/Label.java", annotation("Label", "@Group"));
        project.testClasspath = new ArrayList<>(List.of(library.toString()));
        project.recordUpperTest(COMPONENT_SCAN);
    }

    private static String annotation(String name, String meta) {
        return ANNOTATION.replace("NAME", name).replace("META", meta);
    }

    private void addTest(String annotation) throws Exception {
        project.repo.write("src/test/java/p/ExtraTest.java", "package p;\n" + annotation
                + "\nclass ExtraTest {\n    @org.junit.jupiter.api.Test void one() { }\n}\n");
    }

    private void escalates(String visibleThrough) throws Exception {
        Map<String, Object> selection = project.planAfterUpperTestBroke("Spring found the beans [extraTest]");
        assertEquals("FULL", selection.get("decision"), project.output);
        assertEquals("FULL: FRAMEWORK_CLASS_CHANGED: p.ExtraTest was added, was deleted, or changed its shape, and "
                + "frameworks can see it through " + visibleThrough + ".", project.output.strip());
    }

    @Test
    void stereotypeBehindALibraryAnnotationMakesATestClassABean() throws Exception {
        addTest("@library.SharedComponent");
        escalates("org.springframework.stereotype.Component, which library.SharedComponent is composed of");
        addTest("@library.Indirect");
        escalates("org.springframework.stereotype.Component, which library.Indirect is composed of");
    }

    @Test
    void stereotypeIsFoundInAJar() throws Exception {
        Path jar = project.root.resolve("build/libraries/labels.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> files = Files.walk(library)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(library.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        project.testClasspath = List.of(project.path("build/libraries/missing.jar"), jar.toString());
        addTest("@library.SharedComponent");
        escalates("org.springframework.stereotype.Component, which library.SharedComponent is composed of");
    }

    @Test
    void libraryAnnotationWithoutAStereotypeLeavesTheTestClassAlone() throws Exception {
        addTest("@library.Label");
        project.graph();
        assertEquals(null, project.runTest("UpperTest"));
        Map<String, Object> selection = project.plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.ExtraTest")), selection.get("selectedTests"));
    }

    /** Each test task has a class path of its own, and a class can run in each of them. */
    @Test
    void annotationCountsIfTheClassPathOfAnyTaskHasAStereotypeBehindIt() throws Exception {
        Path plain = project.library("plain", "library/SharedComponent.java", annotation("SharedComponent", ""));
        project.libraries.remove(plain);
        project.secondTask = ":integrationTest";
        project.recordUpperTest(COMPONENT_SCAN);
        addTest("@library.SharedComponent");

        project.testClasspath = List.of(library.toString());
        project.secondTestClasspath = List.of(plain.toString());
        escalates("org.springframework.stereotype.Component, which library.SharedComponent is composed of");
        project.testClasspath = List.of(plain.toString());
        project.secondTestClasspath = List.of(library.toString());
        escalates("org.springframework.stereotype.Component, which library.SharedComponent is composed of");

        // A task that does not have the library says nothing against the one that has it.
        project.secondTestClasspath = List.of();
        project.testClasspath = List.of(library.toString());
        escalates("org.springframework.stereotype.Component, which library.SharedComponent is composed of");
    }

    /** The class that the tests load from such a jar depends on the Java version that runs them. */
    @Test
    void annotationWithAnotherVersionInAMultiReleaseJarEscalates() throws Exception {
        Path plain = project.library("plain", "library/SharedComponent.java", annotation("SharedComponent", ""));
        Path jar = project.root.resolve("build/libraries/versions.jar");
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Multi-Release", "true");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new JarEntry("library/SharedComponent.class"));
            out.write(Files.readAllBytes(plain.resolve("library/SharedComponent.class")));
            out.closeEntry();
            out.putNextEntry(new JarEntry("META-INF/versions/17/library/SharedComponent.class"));
            out.write(Files.readAllBytes(library.resolve("library/SharedComponent.class")));
            out.closeEntry();
        }
        project.libraries.clear();
        project.libraries.add(jar);
        project.testClasspath = List.of(jar.toString());
        addTest("@library.SharedComponent");
        escalates("library.SharedComponent, which cannot be read from the class path of the tests that the gate was "
                + "given");
    }

    /** Fail closed: without the class path, or without the library on it, nothing says what the annotation does. */
    @Test
    void libraryAnnotationThatCannotBeReadEscalates() throws Exception {
        addTest("@library.SharedComponent");
        for (List<String> classpath : new ArrayList<>(java.util.Arrays.asList(null, List.<String>of()))) {
            project.testClasspath = classpath;
            escalates("library.SharedComponent, which cannot be read from the class path of the tests that the gate "
                    + "was given");
        }

        // The harmless one is unknown as well. It costs a full run, never a missed test.
        addTest("@library.Label");
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("FRAMEWORK_CLASS_CHANGED"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.contains("through library.Label, which cannot be read from the"), project.output);
    }
}
