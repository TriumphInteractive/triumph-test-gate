package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Which classes get brackets. What the brackets report is tested with Spring itself, in the adapter for Spring Boot. */
class ContextLoadTransformerTest {

    private static final String CONTEXT = "org/springframework/context/ApplicationContext";
    private static final String LOAD =
            "(Lorg/springframework/test/context/MergedContextConfiguration;)L" + CONTEXT + ";";
    private static final String SINGLETON =
            "(Ljava/lang/String;Lorg/springframework/beans/factory/ObjectFactory;)Ljava/lang/Object;";
    private static final String OBJECT =
            "(Lorg/springframework/beans/factory/FactoryBean;Ljava/lang/String;Z)Ljava/lang/Object;";

    private final List<String> uncertain = new ArrayList<>();
    private final ContextLoadTransformer transformer = new ContextLoadTransformer(uncertain::add);

    @Test
    void bracketsTheObservedMethodsWhateverTheClassIs() {
        assertNotNull(transform(declaring("a/Delegate", "loadContext", LOAD)));
        assertNotNull(transform(declaring("a/Singletons", "getSingleton", SINGLETON)));
        assertNotNull(transform(declaring("a/Objects", "getObjectFromFactoryBean", OBJECT)));
        assertNotNull(transform(declaring("org/springframework/test/context/TestContextManager", "<init>", "()V")));
        assertEquals(List.of(), uncertain);
    }

    @Test
    void bracketsRestartAndPauseOnlyNextToSpringContexts() {
        for (String name : List.of("restart", "pause")) {
            assertNull(transform(declaring("a/Player", name, "()V")));
            ClassWriter context = classFile("a/Context");
            context.newClass(CONTEXT);
            declare(context, name, "()V");
            assertNotNull(transform(context));
        }
    }

    @Test
    void findsNamesBehindEveryKindOfConstant() {
        ClassWriter writer = classFile("a/Delegate");
        writer.newConst(1L);
        writer.newConst(2.0);
        writer.newConst(3);
        writer.newConst(4.0f);
        writer.newConst("text");
        writer.newClass("a/Other");
        writer.newField("a/Other", "field", "I");
        writer.newMethod("a/Other", "method", "()V", true);
        writer.newMethodType("()V");
        writer.newHandle(Opcodes.H_INVOKESTATIC, "a/Other", "method", "()V", false);
        writer.newInvokeDynamic("call", "()V", new org.objectweb.asm.Handle(Opcodes.H_INVOKESTATIC, "a/Other", "bootstrap",
                "()V", false));
        writer.newModule("module");
        writer.newPackage("a");
        declare(writer, "loadContext", LOAD);
        assertNotNull(transform(writer));
    }

    @Test
    void leavesOtherClassesAlone() {
        assertNull(transform(declaring("a/Other", "loadContext", "()V")));
        assertNull(transform(declaring("a/Other", "getSingleton", "(Ljava/lang/String;)Ljava/lang/Object;")));
        assertNull(transform(declaring("a/Other", "run", LOAD)));
        ClassWriter caller = classFile("a/Caller");
        caller.newMethod("a/Delegate", "loadContext", LOAD, false);
        caller.newMethod("a/Singletons", "getSingleton", SINGLETON, false);
        assertNull(transform(caller));
        assertNull(transformer.transform(null, "a/Delegate", null, null, declaring("a/Delegate", "loadContext", LOAD)
                .toByteArray()));
        assertEquals(List.of(), uncertain);
    }

    @Test
    void aClassThatCannotBeReadMakesTheRecordingUncertain() {
        byte[] broken = declaring("a/Delegate", "loadContext", LOAD).toByteArray();
        assertNull(transformer.transform(getClass().getClassLoader(), "a/Delegate", null, null,
                java.util.Arrays.copyOf(broken, broken.length - 20)));
        assertEquals(1, uncertain.size(), uncertain.toString());
    }

    private byte[] transform(ClassWriter writer) {
        return transformer.transform(getClass().getClassLoader(), null, null, null, writer.toByteArray());
    }

    private static ClassWriter declaring(String className, String method, String descriptor) {
        ClassWriter writer = classFile(className);
        declare(writer, method, descriptor);
        return writer;
    }

    private static ClassWriter classFile(String className) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null);
        return writer;
    }

    private static void declare(ClassWriter writer, String name, String descriptor) {
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, name, descriptor, null, null);
        method.visitCode();
        if (descriptor.endsWith("V")) {
            method.visitInsn(Opcodes.RETURN);
        } else {
            method.visitInsn(Opcodes.ACONST_NULL);
            method.visitInsn(Opcodes.ARETURN);
        }
        method.visitMaxs(1, 4);
        method.visitEnd();
    }
}
