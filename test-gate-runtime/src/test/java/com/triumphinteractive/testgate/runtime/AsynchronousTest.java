package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.SubmissionPublisher;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The types are known by name. None of their libraries is needed for that, so the classes here are made up, with the
 * names of the real ones.
 */
class AsynchronousTest {

    @Test
    void everyNamedTypeOfALibraryIsFoundInWhatImplementsIt() throws Exception {
        for (String type : Asynchronous.TYPES) {
            if (type.startsWith("java.")) {
                continue;
            }
            String internal = type.replace('.', '/');
            Map<String, byte[]> classes = new HashMap<>();
            classes.put(type, type(internal, Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, "java/lang/Object"));
            classes.put("lib.Between", type("lib/Between", Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                    "java/lang/Object", internal));
            classes.put("lib.Base", type("lib/Base", 0, "java/lang/Object", "lib/Between"));
            classes.put("app.Result", type("app/Result", 0, "lib/Base"));
            classes.put("app.Plain", type("app/Plain", 0, "java/lang/Object"));
            ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] bytes = classes.get(name);
                    if (bytes == null) {
                        throw new ClassNotFoundException(name);
                    }
                    return defineClass(name, bytes, 0, bytes.length);
                }
            };

            assertEquals(type, Asynchronous.typeOf(loader.loadClass("app.Result").getConstructor().newInstance()));
            assertNull(Asynchronous.typeOf(loader.loadClass("app.Plain").getConstructor().newInstance()), type);
        }
    }

    @Test
    void theTypesOfTheJdkAreFound() {
        assertEquals("java.util.concurrent.Future", Asynchronous.typeOf(new FutureTask<>(() -> "value")));
        assertEquals("java.util.concurrent.Future", Asynchronous.typeOf(new CompletableFuture<String>() { }));
        assertEquals("java.util.concurrent.Flow$Publisher", Asynchronous.typeOf(new SubmissionPublisher<String>()));
        assertTrue(List.of("java.util.concurrent.Future", "java.util.concurrent.CompletionStage")
                .contains(Asynchronous.typeOf(CompletableFuture.completedStage("value"))));
        assertNull(Asynchronous.typeOf("value"));
        assertNull(Asynchronous.typeOf(List.of()));
    }

    /** Only a future of the JDK is asked whether it is done, and a stage that hides its future does not answer. */
    @Test
    void onlyAFutureOfTheJdkSaysThatItIsComplete() {
        FutureTask<String> done = new FutureTask<>(() -> "value");
        done.run();

        assertTrue(Asynchronous.isComplete(done));
        assertTrue(Asynchronous.isComplete(CompletableFuture.completedFuture("value")));
        assertFalse(Asynchronous.isComplete(new FutureTask<>(() -> "value")));
        assertFalse(Asynchronous.isComplete(CompletableFuture.completedStage("value")));
        assertFalse(Asynchronous.isComplete(new CompletableFuture<String>() {
            @Override
            public boolean isDone() {
                throw new AssertionError("A future of the application was asked");
            }
        }));
        assertFalse(Asynchronous.isComplete("value"));
    }

    /** The name of a lambda has a part that differs from run to run, and a reason must not. */
    @Test
    void theNameOfAHiddenClassIsCutAtItsNumber() {
        Runnable lambda = () -> { };

        assertEquals(getClass().getName() + "$$Lambda", Asynchronous.className(lambda.getClass()));
        assertEquals("java.lang.String", Asynchronous.className(String.class));
    }

    private static byte[] type(String name, int access, String superName, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | access, name, null, superName, interfaces);
        if ((access & Opcodes.ACC_INTERFACE) == 0) {
            MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            constructor.visitCode();
            constructor.visitVarInsn(Opcodes.ALOAD, 0);
            constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false);
            constructor.visitInsn(Opcodes.RETURN);
            constructor.visitMaxs(1, 1);
            constructor.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }
}
