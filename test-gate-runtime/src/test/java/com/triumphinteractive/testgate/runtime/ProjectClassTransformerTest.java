package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ProjectClassTransformerTest {

    @TempDir
    Path classes;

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
    void instrumentsRuntimePagesOfAnyContent() {
        assertNotNull(transform("app/gsp_orders_show", classFile("app/gsp_orders_show", 1)));
        assertNotNull(transform("app/gsp_orders_show", classFile("app/gsp_orders_show", 2)));
        assertEquals(List.of(), uncertain);
    }

    @Test
    void aClassWithOtherContentIsUncertain() {
        assertNull(transform("p/Small", classFile("p/Small", 2)));
        assertEquals(List.of("Class p/Small was not loaded from the class files of the project"), uncertain);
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
        return transformer.transform(getClass().getClassLoader(), name, null, null, bytes);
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
