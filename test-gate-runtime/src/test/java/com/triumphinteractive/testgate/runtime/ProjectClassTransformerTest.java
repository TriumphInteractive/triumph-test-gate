package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ProjectClassTransformerTest {

    @TempDir
    Path classes;
    @TempDir
    Path jars;

    private final List<String> uncertain = new ArrayList<>();
    private final List<String> ifKept = new ArrayList<>();
    private final HitStore store = new HitStore();
    private byte[] small;
    private ProjectClassTransformer transformer;

    @BeforeEach
    void createProject() throws Exception {
        small = classFile("p/Small", 1);
        Files.createDirectories(classes.resolve("p"));
        Files.write(classes.resolve("p/Small.class"), small);
        Files.write(classes.resolve("p/Large.class"), classFile("p/Large", 65_535));
        transformer = new ProjectClassTransformer(
                new ProjectClasses(List.of(classes, classes.resolve("missing"))), store, uncertain::add, ifKept::add);
    }

    @Test
    void instrumentsProjectClassesTheSameWayEachTime() {
        byte[] first = transform("p/Small", small);
        assertNotNull(first);
        assertArrayEquals(first, transform("p/Small", small));
        assertEquals(List.of(), uncertain);
    }

    @Test
    void leavesOtherClassesAlone() {
        assertNull(transform("q/Library", classFile("q/Library", 1)));
        assertEquals(List.of(), uncertain);
    }

    @Test
    void instrumentsPagesCompiledAtRunTime() throws Exception {
        ProtectionDomain script = domain("file:/groovy/script");
        String page = "C__work_shop_grails_app_views_order__row_gsp";
        for (String name : List.of(page, page + "$_run_closure1", "gsp_script_1")) {
            // The time of compilation is a part of the class.
            assertNotNull(transform(name, script, classFile(name, 1)));
            assertNotNull(transform(name, script, classFile(name, 2)));
        }
        assertNull(transform(page, domain("file:/groovy/shell"), classFile(page, 1)));
        assertNull(transform(page, null, classFile(page, 1)));
        assertNull(transform("Script1", script, classFile("Script1", 1)));
        assertEquals(List.of(), uncertain);
    }

    /** The build precompiles the pages of a plugin with the prefix, and Grails loads them all with the plugin. */
    @Test
    void aPrecompiledPageOfALibraryIsNoPageOfTheProject() throws Exception {
        Path library = jar("library.jar", "p/Other.class", "gsp_library_login_auth_gsp.class");
        for (String name : List.of("gsp_library_login_auth_gsp", "gsp_library_login_auth_gsp$_run_closure1")) {
            assertNull(transform(name, domain(library.toUri().toString()), classFile(name, 1)));
        }
        assertEquals(Map.of(), store.digests());
        assertEquals(List.of(), uncertain);
    }

    /** An application replaces a class of a plugin by its own one with the same name. */
    @Test
    void aLibraryStaysOneIfTheProjectReplacesAClassOfIt() throws Exception {
        String page = "gsp_library_login_auth_gsp";
        Path library = jar("replaced.jar", "p/Other.class", page + ".class", "p/Small.class");
        assertNull(transform(page, domain(library.toUri().toString()), classFile(page, 1)));

        Path sameSize = jar("size.jar", Map.of("p/Small.class", new byte[small.length]), "p/Other.class");
        assertNull(transform(page, domain(sameSize.toUri().toString()), classFile(page, 1)));

        // The code of the project itself, together with that of a library.
        Path own = jar("both.jar", Map.of("p/Small.class", small), "p/Other.class");
        assertNotNull(transform(page, domain(own.toUri().toString()), classFile(page, 1)));
        assertEquals(List.of(), uncertain);
    }

    /** Then the list of the class directories lacks one of the project: the merge must hear of the page. */
    @Test
    void aPrecompiledPageThatMayBelongToTheProjectIsRecorded() throws Exception {
        Path own = jar("own.jar", "p/Small.class", "gsp_shop_a_gsp.class");
        Path broken = Files.writeString(jars.resolve("broken.jar"), "no archive");
        // Nothing of a plugin, or an application that was packaged as a whole.
        Path empty = jar("pages.jar", "gsp_shop_a_gsp.class", "Other.class", "META-INF/versions/21/q/Other.class");
        Path boot = jar("boot.jar", "org/library/Launcher.class", "BOOT-INF/classes/gsp_shop_a_gsp.class");
        Path web = jar("app.war", "org/library/Launcher.class", "WEB-INF/classes/gsp_shop_a_gsp.class");
        List<ProtectionDomain> domains = new ArrayList<>();
        for (String location : List.of(own.toUri().toString(), empty.toUri().toString(), boot.toUri().toString(),
                web.toUri().toString(), broken.toUri().toString(), jars.toUri().toString(),
                jars.resolve("missing.jar").toUri().toString(), "http://example.com/library.jar")) {
            domains.add(domain(location));
        }
        domains.add(null);
        for (int i = 0; i < domains.size(); i++) {
            String name = "gsp_shop_" + i + "_gsp";
            assertNotNull(transform(name, domains.get(i), classFile(name, 1)), String.valueOf(domains.get(i)));
            assertTrue(store.digests().containsKey(name));
        }
        assertEquals(List.of(), uncertain);
    }

    /** On Linux, the first directory of the path of a page can have a name with the prefix of a precompiled one. */
    @Test
    void aPageCompiledAtRunTimeMayHaveThePrefixOfAPrecompiledOne() throws Exception {
        String page = "gsp_work_grails_app_views_a_gsp";
        assertNotNull(transform(page, domain("file:/groovy/script"), classFile(page, 1)));
    }

    @Test
    void takesAMissingNameFromTheClassFile() {
        assertNotNull(transform(null, small));
        assertNull(transform(null, classFile("q/Library", 1)));
        assertEquals(List.of(), uncertain);
    }

    /** The probes of JaCoCo itself are the subject of ClassComparisonTest. */
    @Test
    void aClassWithOtherCodeIsUncertainAndStillInstrumented() throws Exception {
        Files.write(classes.resolve("p/Type.class"), classFile("p/Type", false, "run"));
        transformer = new ProjectClassTransformer(new ProjectClasses(List.of(classes)), store, uncertain::add, ifKept::add);

        for (byte[] loaded : List.of(classFile("p/Type", false, "run", "<clinit>"),
                classFile("p/Type", false, "run", "woven"), classFile("p/Type", false, "woven", "$jacocoInit"),
                classFile("p/Type", false), classFile("p/Type", true, "run"))) {
            uncertain.clear();
            byte[] result = transform("p/Type", domain(classes.toUri().toString()), loaded);
            assertEquals(EntryInstrumenter.methods(loaded).isEmpty(), result == null);
            assertEquals(List.of("Class p/Type was loaded with other code than its class file has"), uncertain);
        }
        assertNotNull(transform("p/Small", classFile("p/Small", 2)));
        assertTrue(uncertain.contains("Class p/Small was loaded with other code than its class file has"));
    }

    /** Only a class that Groovy compiled from a text, and it still matters if the start of a context keeps it. */
    @Test
    void aVersionOfAClassThatATestCompilesIsUncertainOnlyIfItIsKept() throws Exception {
        Class<?> groovy = Class.forName("groovy.lang.GroovyClassLoader");
        try (URLClassLoader compiler = (URLClassLoader) groovy.getConstructor().newInstance()) {
            Class<?> compiled = (Class<?>) groovy.getMethod("parseClass", String.class).invoke(compiler, "class Any { }");
            byte[] other = classFile("p/Small", 2);

            assertNotNull(transformer.transform(compiled.getClassLoader(), "p/Small", null, null, other));
            assertEquals(List.of(), uncertain);
            assertEquals(List.of("Class p/Small was loaded with other code than its class file has"), ifKept);

            transformer.transform(compiler, "p/Small", null, null, other);
            assertEquals(ifKept, uncertain);
        }
    }

    @Test
    void aMethodThatWouldBecomeTooLargeIsUncertain() throws Exception {
        assertNull(transform("p/Large", Files.readAllBytes(classes.resolve("p/Large.class"))));
        assertEquals(1, uncertain.size());
        assertTrue(uncertain.getFirst().startsWith("Class p/Large could not be instrumented"), uncertain.toString());
    }

    @Test
    void aLoaderThatCannotSeeTheRecorderIsUncertain() throws Exception {
        try (URLClassLoader isolated = new URLClassLoader(new URL[0], ClassLoader.getPlatformClassLoader())) {
            assertNull(transformer.transform(isolated, "p/Small", null, null, small));
        }
        assertEquals(List.of("Class p/Small was loaded by a class loader that cannot see the recorder"), uncertain);
    }

    private byte[] transform(String name, byte[] bytes) {
        return transform(name, null, bytes);
    }

    private byte[] transform(String name, ProtectionDomain domain, byte[] bytes) {
        return transformer.transform(getClass().getClassLoader(), name, null, domain, bytes);
    }

    private Path jar(String name, String... entries) throws Exception {
        return jar(name, Map.of(), entries);
    }

    private Path jar(String name, Map<String, byte[]> files, String... entries) throws Exception {
        Path file = jars.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.closeEntry();
            }
        }
        return file;
    }

    private static ProtectionDomain domain(String location) throws Exception {
        return new ProtectionDomain(new CodeSource(URI.create(location).toURL(), (Certificate[]) null), null);
    }

    private static byte[] classFile(String name, boolean isInterface, String... methods) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT
                | (isInterface ? Opcodes.ACC_INTERFACE : Opcodes.ACC_SUPER), name, null, "java/lang/Object", null);
        for (String method : methods) {
            MethodVisitor visitor = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, method, "()V", null, null);
            visitor.visitCode();
            visitor.visitInsn(Opcodes.RETURN);
            visitor.visitMaxs(0, 0);
            visitor.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] classFile(String name, int codeSize) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "run", "()V", null, null);
        method.visitCode();
        for (int i = 1; i < codeSize; i++) {
            method.visitInsn(Opcodes.NOP);
        }
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
