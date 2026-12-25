package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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
    private static final String RUN = "([Ljava/lang/String;)Lorg/springframework/context/ConfigurableApplicationContext;";
    private static final String OBJECT =
            "(Lorg/springframework/beans/factory/FactoryBean;Ljava/lang/String;Z)Ljava/lang/Object;";

    private static final String TYPE = "(Lorg/springframework/beans/factory/FactoryBean;)Ljava/lang/Class;";
    private static final String EARLY_TYPE = "(Ljava/lang/String;Lorg/springframework/beans/factory/support/RootBeanDefinition;Z)"
            + "Lorg/springframework/core/ResolvableType;";

    private final List<String> uncertain = new ArrayList<>();
    private final ContextLoadTransformer transformer = new ContextLoadTransformer(uncertain::add);

    @Test
    void bracketsTheObservedMethodsWhateverTheClassIs() {
        assertNotNull(transform(declaring("a/Delegate", "loadContext", LOAD)));
        assertNotNull(transform(declaring("a/Singletons", "getSingleton", SINGLETON)));
        assertNotNull(transform(declaring("a/Objects", "getObjectFromFactoryBean", OBJECT)));
        assertNotNull(transform(declaring("a/Objects", "getObjectFromFactoryBean", OBJECT.replace(";Z)", ";Ljava/lang/Class;Z)"))));
        assertNotNull(transform(declaring("a/Types", "getTypeForFactoryBean", TYPE)));
        assertNotNull(transform(declaring("a/Types", "getTypeForFactoryBean", EARLY_TYPE)));
        for (String name : List.of("isSingleton", "isPrototype")) {
            assertNotNull(transform(declaring("a/Scopes", name, "(Ljava/lang/String;)Z")), name);
        }
        for (String name : List.of("restart", "pause", "refresh", "destroySingletons", "destroyBeans")) {
            assertNotNull(transform(declaring("a/Context", name, "()V")), name);
        }
        assertNotNull(transform(declaring("a/Application", "run", RUN)));
        assertNotNull(transform(declaring("org/springframework/test/context/TestContextManager", "<init>", "()V")));
        assertEquals(List.of(), uncertain);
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
        assertNull(transform(declaring("a/Other", "getObjectFromFactoryBean", "(Ljava/lang/String;)Ljava/lang/Object;")));
        assertNull(transform(declaring("a/Other", "refresh", "(Z)V")));
        assertNull(transform(declaring("a/Other", "run", "()V")));
        assertNull(transform(declaring("a/Other", "start", RUN)));
        assertNull(transform(declaring("a/Other", "pause", "()Z")));
        assertNull(transform(declaring("a/Other", "getTypeForFactoryBean", "(Ljava/lang/String;)Ljava/lang/Class;")));
        assertNull(transform(declaring("a/Other", "isSingleton", "()Z")));
        assertNull(transform(declaring("a/Other", "isPrototype", "(Ljava/lang/Object;)Z")));
        ClassWriter caller = classFile("a/Caller");
        caller.newMethod("a/Delegate", "loadContext", LOAD, false);
        caller.newMethod("a/Singletons", "getSingleton", SINGLETON, false);
        assertNull(transform(caller));
        assertNull(transformer.transform(null, "a/Delegate", null, null, declaring("a/Delegate", "loadContext", LOAD)
                .toByteArray()));
        assertEquals(List.of(), uncertain);
    }

    /**
     * Classes of the JDK have methods named like those of a context, for example {@code pause} in its HTTP client. A
     * context there would be found when it is used.
     */
    @Test
    void aClassThatCannotCallTheRecorderIsUncertainOnlyIfItsMethodNamesSpring() {
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        for (String name : List.of("restart", "pause", "refresh", "destroySingletons", "destroyBeans")) {
            assertNull(transformer.transform(platform, "a/Event", null, null, declaring("a/Event", name, "()V").toByteArray()));
        }
        assertNull(transformer.transform(platform, "a/Registry", null, null,
                declaring("a/Registry", "isSingleton", "(Ljava/lang/String;)Z").toByteArray()));
        assertEquals(List.of(), uncertain);

        assertNull(transformer.transform(platform, "a/Delegate", null, null,
                declaring("a/Delegate", "loadContext", LOAD).toByteArray()));
        assertNull(transformer.transform(platform, "a/Singletons", null, null,
                declaring("a/Singletons", "getSingleton", SINGLETON).toByteArray()));
        assertNull(transformer.transform(platform, "a/Types", null, null,
                declaring("a/Types", "getTypeForFactoryBean", TYPE).toByteArray()));
        assertNull(transformer.transform(platform, "a/Application", null, null,
                declaring("a/Application", "run", RUN).toByteArray()));
        assertEquals(4, uncertain.size(), uncertain.toString());
    }

    /** A version of a framework that has the class without the method must not go unnoticed. */
    @Test
    void aClassOfTheTableWithoutItsMethodIsUncertain() {
        assertNull(transform(declaring(Operation.CONVERTER.owner, "find", "()V")));
        assertEquals(1, uncertain.size(), uncertain.toString());
        assertTrue(uncertain.get(0).contains("has no method find("), uncertain.toString());
    }

    @Test
    void aClassOfTheTableWithItsMethodIsObserved() {
        ClassWriter holder = classFile(Operation.URL_MAPPING.owner);
        declare(holder, Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, "matchMapping",
                "(Lgrails/web/mapping/UrlMapping;Ljava/lang/String;I)Lgrails/web/mapping/UrlMappingInfo;");
        assertNotNull(transform(holder));
        assertEquals(List.of(), uncertain);
    }

    /** Such a window needs the object, and the method has none. */
    @Test
    void aStaticMethodIsNoOperationOfAnObject() {
        ClassWriter registry = classFile("a/Singletons");
        declare(registry, Opcodes.ACC_STATIC, "getSingleton", SINGLETON);
        assertNull(transform(registry));
    }

    /** Without the call of the scope there is nothing to observe, and a bean factory with such a method is uncertain. */
    @Test
    void aMethodThatKeepsOnlyAfterACallIsObservedOnlyWithThatCall() {
        String scoped = "(Ljava/lang/String;Ljava/lang/Class;[Ljava/lang/Object;Z)Ljava/lang/Object;";
        byte[] withoutScope = declaring("a/Factory", "doGetBean", scoped).toByteArray();
        assertEquals(Set.of(), ContextLoadTransformer.operations(withoutScope));
        assertNull(transformer.transform(getClass().getClassLoader(), "a/Factory", null, null, withoutScope));
        assertNull(transformer.transform(ClassLoader.getPlatformClassLoader(), "a/Factory", null, null, withoutScope));
        byte[] withoutSupports = declaring("a/Composite", "getArgumentResolver",
                "(Lorg/springframework/core/MethodParameter;)Ljava/lang/Object;").toByteArray();
        assertEquals(Set.of(), ContextLoadTransformer.operations(withoutSupports));
        assertNull(transformer.transform(ClassLoader.getPlatformClassLoader(), "a/Composite", null, null, withoutSupports));
        assertEquals(List.of(), uncertain);

        ClassWriter factory = classFile("a/Factory");
        MethodVisitor method = factory.visitMethod(Opcodes.ACC_PROTECTED, "doGetBean", scoped, null, null);
        method.visitCode();
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, "org/springframework/beans/factory/config/Scope", "get",
                SINGLETON, true);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(3, 5);
        method.visitEnd();
        assertEquals(Set.of(Operation.SCOPED_BEAN), ContextLoadTransformer.operations(factory.toByteArray()));
        assertNotNull(transform(factory));
    }

    @Test
    void bracketsTheInitializationOfServletsAndFilters() {
        assertNotNull(transform(declaring("a/Servlet", "init", "(Ljakarta/servlet/ServletConfig;)V")));
        assertNotNull(transform(declaring("a/Filter", "init", "(Ljakarta/servlet/FilterConfig;)V")));
        assertNull(transform(declaring("a/Other", "init", "()V")));
        assertNull(transform(declaring("a/Other", "init", "(Ljava/lang/Object;)V")));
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
        declare(writer, Opcodes.ACC_PUBLIC, name, descriptor);
    }

    private static void declare(ClassWriter writer, int access, String name, String descriptor) {
        MethodVisitor method = writer.visitMethod(access, name, descriptor, null, null);
        method.visitCode();
        if (descriptor.endsWith("V")) {
            method.visitInsn(Opcodes.RETURN);
        } else if (descriptor.endsWith("Z")) {
            method.visitInsn(Opcodes.ICONST_0);
            method.visitInsn(Opcodes.IRETURN);
        } else {
            method.visitInsn(Opcodes.ACONST_NULL);
            method.visitInsn(Opcodes.ARETURN);
        }
        method.visitMaxs(1, 4);
        method.visitEnd();
    }
}
