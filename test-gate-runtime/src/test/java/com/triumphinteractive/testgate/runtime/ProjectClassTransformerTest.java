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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
                new ProjectClasses(List.of(classes, classes.resolve("missing"))), store, uncertain::add);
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
        transformer = new ProjectClassTransformer(new ProjectClasses(List.of(classes)), store, uncertain::add);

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

    /** Only a class that Groovy compiled from a text. The test classes that define or use it are listed. */
    @Test
    void aVersionOfAClassThatATestCompilesIsNoted() throws Exception {
        withCompiler((compiler, compiled) -> {
            byte[] other = classFile("p/Small", 2);
            assertNull(transformer.transform(compiled, "q/Other", null, null, classFile("q/Other", 1)));
            assertNull(transformer.transform(compiled, "q/Other$1", null, null, classFile("q/Other$1", 1)));
            assertNotNull(transformer.transform(compiled, "p/Small", null, null, small));
            assertEquals(Set.of(), versions());

            assertNotNull(transformer.transform(compiled, "p/Small", null, null, other));
            assertEquals(List.of(), uncertain);
            assertEquals(Set.of("p/Small"), versions());

            String reason = "Class p/Small was loaded with other code than its class file has";
            for (ClassLoader loader : List.of(compiler, getClass().getClassLoader())) {
                uncertain.clear();
                assertNotNull(transformer.transform(loader, "p/Small", null, null, other));
                assertEquals(List.of(reason), uncertain);
            }
        });
    }

    /** The project has no such nested class, and what it keeps or computes is still that of another version. */
    @Test
    void aNestedClassThatOnlyTheVersionHasCountsForTheClassAroundIt() throws Exception {
        withCompiler((compiler, compiled) -> {
            assertNotNull(transformer.transform(compiled, "p/Small$1$2", null, null, classFile("p/Small$1$2", 1)));
            assertEquals(Set.of("p/Small"), versions());
            assertEquals(Set.of("p/Small"), store.digests().keySet());
            assertEquals(List.of(), uncertain);
            assertNull(transform("p/Small$1", classFile("p/Small$1", 1)));
            // The version of the superclass is known, although the project has no class file of it.
            transformer.transform(compiled, "p/Small$4", null, null, writer("p/Small$4", "p/Small$1$2"));
            assertEquals(List.of(), uncertain);

            transformer.transform(compiled, "p/Small$3", null, null, writer("p/Small$3", "java/lang/Object",
                    LIBRARY));
            assertEquals(List.of(callback("p/Small$3")), uncertain);
        });
    }

    /** The class file has no callback, so only the loaded bytes say that a library can keep a result of the version. */
    @Test
    void aVersionWithACallbackIsUncertain() throws Exception {
        withCompiler((compiler, compiled) -> {
            transformer.transform(compiled, "p/Small", null, null, writer("p/Small", "java/lang/Object", LIBRARY));
            assertEquals(List.of(callback("p/Small")), uncertain);
        });
    }

    /**
     * Neither the class file of the superclass nor its version says that a library can call the method of the
     * superclass: only both together do.
     */
    @Test
    void aVersionInheritsWhatOtherVersionsHave() throws Exception {
        Files.write(classes.resolve("p/Child.class"), writer("p/Child", "p/Small"));
        Files.write(classes.resolve("p/Same.class"), writer("p/Same", "p/Small"));
        byte[] child = writer("p/Child", "p/Small", "java/io/Serializable");
        withCompiler((compiler, compiled) -> {
            transformer = new ProjectClassTransformer(new ProjectClasses(List.of(classes)), store, uncertain::add);
            // A hierarchy without a library is fine.
            transformer.transform(compiled, "p/Small", null, null, writer("p/Small", "java/lang/Object"));
            transformer.transform(compiled, "p/Child", null, null, child);
            assertEquals(List.of(), uncertain);
            transformer.transform(compiled, "p/Child", null, null, classFile("p/Child", "p/Small", LIBRARY));
            assertEquals(List.of(callback("p/Child")), uncertain);

            uncertain.clear();
            transformer = new ProjectClassTransformer(new ProjectClasses(List.of(classes)), store, uncertain::add);
            transformer.transform(compiled, "p/Small", null, null, classFile("p/Small", "java/lang/Object", LIBRARY));
            assertEquals(List.of(), uncertain);
            transformer.transform(compiled, "p/Child", null, null, child);
            assertEquals(List.of(callback("p/Child")), uncertain);
            // Its code is that of the class file, and its superclass is not.
            uncertain.clear();
            transformer.transform(compiled, "p/Same", null, null, writer("p/Same", "p/Small"));
            assertEquals(List.of(callback("p/Same")), uncertain);
            uncertain.clear();
            transform("p/Same", writer("p/Same", "p/Small"));
            assertEquals(List.of(), uncertain);
        });
    }

    /** The superclass is the one of the project, whose class file knows no library. */
    @Test
    void aVersionCanGiveAMethodOfTheProjectToALibrary() throws Exception {
        Files.write(classes.resolve("p/Base.class"), writer("p/Base", "java/lang/Object"));
        withCompiler((compiler, compiled) -> {
            transformer = new ProjectClassTransformer(new ProjectClasses(List.of(classes)), store, uncertain::add);
            transformer.transform(compiled, "p/Small", null, null, classFile("p/Small", "p/Base"));
            assertEquals(List.of(), uncertain);
            transformer.transform(compiled, "p/Small", null, null, classFile("p/Small", "p/Base", LIBRARY));
            assertEquals(List.of(callback("p/Small")), uncertain);
        });
    }

    /** Class loading must not wait for the lock of the state: whoever has it may wait for the class. */
    @Test
    void aVersionIsNotedWithoutTheLockOfTheState() throws Exception {
        RecorderState state = new RecorderState(":test", null);
        ProjectClassTransformer recording = TestGateAgent.transformer(new ProjectClasses(List.of(classes)), state);
        state.testStarted("a.One");
        withCompiler((compiler, compiled) -> {
            byte[] version = writer("p/Small", "java/lang/Object", LIBRARY);
            synchronized (state) {
                CompletableFuture.supplyAsync(() -> recording.transform(compiled, "p/Small", null, null, version))
                        .get(10, TimeUnit.SECONDS);
            }
        });
        state.testFinished("a.One");
        assertEquals(Set.of("a.One"), state.toShard(true).get("compilingTests"));
        assertEquals(Set.of(callback("p/Small")), state.toShard(true).get("uncertain"));
    }

    private static final String LIBRARY = "groovy/lang/Writable";

    private static String callback(String className) {
        return "Another version of class " + className + " was compiled at run time, and a library can call "
                + "writeTo(Ljava/io/Writer;)Ljava/io/Writer; of it";
    }

    private Set<String> versions() {
        return store.versions(store.current());
    }

    private interface WithCompiler {
        void run(ClassLoader compiler, ClassLoader compiled) throws Exception;
    }

    /** With a class loader of Groovy, and the one that it makes for what it compiles. */
    private static void withCompiler(WithCompiler work) throws Exception {
        Class<?> groovy = Class.forName("groovy.lang.GroovyClassLoader");
        try (URLClassLoader compiler = (URLClassLoader) groovy.getConstructor().newInstance()) {
            Class<?> compiled = (Class<?>) groovy.getMethod("parseClass", String.class)
                    .invoke(compiler, "class Any { }");
            work.run(compiler, compiled.getClassLoader());
        }
    }

    private static byte[] classFile(String name, String superclass, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superclass, interfaces);
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** A class with a method that {@code Writable} of Groovy also has. */
    private static byte[] writer(String name, String superclass, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superclass, interfaces);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, "writeTo", "(Ljava/io/Writer;)Ljava/io/Writer;",
                null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 2);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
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
