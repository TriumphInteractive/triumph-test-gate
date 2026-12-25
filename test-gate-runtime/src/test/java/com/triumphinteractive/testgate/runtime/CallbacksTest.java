package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The classes of these tests are the project; JUnit and ASM are its libraries. */
class CallbacksTest {

    private static final String SUPPORTS = "supportsParameter(Lorg/junit/jupiter/api/extension/ParameterContext;"
            + "Lorg/junit/jupiter/api/extension/ExtensionContext;)Z";
    private static final String RESOLVE = "resolveParameter(Lorg/junit/jupiter/api/extension/ParameterContext;"
            + "Lorg/junit/jupiter/api/extension/ExtensionContext;)Ljava/lang/Object;";

    static class Resolver implements ParameterResolver {

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return own();
        }

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return helper();
        }

        boolean own() {
            return true;
        }

        private Object helper() {
            return this;
        }

        static Object shared() {
            return null;
        }
    }

    /** The compiler adds the method that overrides the one of the library: it returns an object and calls this one. */
    static class Text implements ThrowingSupplier<String> {

        @Override
        public String get() {
            return "text";
        }
    }

    static class OfTheJdk implements Supplier<String>, Comparator<String> {

        @Override
        public String get() {
            return "text";
        }

        @Override
        public int compare(String left, String right) {
            return 0;
        }

        @Override
        public String toString() {
            return "text";
        }
    }

    interface OfTheProject {

        String name();
    }

    static class Named implements OfTheProject {

        @Override
        public String name() {
            return "name";
        }
    }

    /** A class of the project between the callback and the library. */
    abstract static class Base implements ParameterResolver {

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return false;
        }
    }

    static class Derived extends Base {

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return null;
        }

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return true;
        }
    }

    /** A class of a library: only what returns a value can be kept. */
    static class Visitor extends ClassVisitor {

        Visitor() {
            super(Opcodes.ASM9);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            return null;
        }

        @Override
        public void visitEnd() {
        }
    }

    @Test
    void aMethodThatOverridesOneOfALibraryAndReturnsAValueIsACallback() throws Exception {
        assertEquals(Set.of(SUPPORTS, RESOLVE), callbacks(Resolver.class));
        assertEquals(Set.of("get()Ljava/lang/Object;"), callbacks(Text.class));
        assertEquals(Set.of("visitMethod(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;)"
                + "Lorg/objectweb/asm/MethodVisitor;"), callbacks(Visitor.class));
    }

    @Test
    void aTypeOfTheJdkOrOfTheProjectDeclaresNoCallback() throws Exception {
        assertEquals(Set.of(), callbacks(OfTheJdk.class));
        assertEquals(Set.of(), callbacks(Named.class));
        assertEquals(Set.of(), callbacks(CallbacksTest.class));
    }

    @Test
    void aClassOfTheProjectInBetweenChangesNothing() throws Exception {
        assertEquals(Set.of(SUPPORTS), callbacks(Base.class));
        assertEquals(Set.of(SUPPORTS, RESOLVE), callbacks(Derived.class));
    }

    /** It may declare anything, so every method that could be a callback is one. */
    @Test
    void aSupertypeThatCannotBeReadMakesEveryMethodACallback() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "a/Missing", null);
        declare(writer, Opcodes.ACC_PUBLIC, "value", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "nothing", "()V");
        declare(writer, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "shared", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PRIVATE, "own", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "<init>", "()V");

        assertEquals(Set.of("value()Ljava/lang/Object;"), new Callbacks(project()).of(writer.toByteArray(),
                getClass().getClassLoader()));
    }

    @Test
    void contractsThatALibraryAsksEachTimeAreNoCallbacks() {
        assertTrue(Callbacks.isEachTime("org/springframework/core/convert/converter/Converter", "convert"));
        assertFalse(Callbacks.isEachTime("org/springframework/core/convert/converter/ConditionalConverter", "matches"));
        assertTrue(Callbacks.isEachTime("groovy/lang/GroovyObject", "getMetaClass"));
        assertTrue(Callbacks.isEachTime("a/Any", "$getStaticMetaClass"));
        assertFalse(Callbacks.isEachTime("org/springframework/beans/factory/FactoryBean", "getObjectType"));
    }

    /** Groovy writes the accessors of the fields of a trait into each class that has the trait. */
    @Test
    void anAccessorOfAFieldOfATraitIsNoCallback() throws Exception {
        String accessor = "lib_Named__name$get";
        Map<String, byte[]> library = Map.of(
                "lib/Named$Trait$FieldHelper.class", type("lib/Named$Trait$FieldHelper", accessor),
                "lib/Named.class", type("lib/Named", "name"));
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] bytes = library.get(name);
                return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes);
            }
        };
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object",
                new String[] {"lib/Named", "lib/Named$Trait$FieldHelper"});
        declare(writer, Opcodes.ACC_PUBLIC, accessor, "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "name", "()Ljava/lang/Object;");

        assertEquals(Set.of("name()Ljava/lang/Object;"), new Callbacks(project()).of(writer.toByteArray(), loader));
    }

    private static byte[] type(String name, String method) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE, name, null,
                "java/lang/Object", null);
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, method, "()Ljava/lang/Object;", null, null)
                .visitEnd();
        return writer.toByteArray();
    }

    private Set<String> callbacks(Class<?> type) throws IOException, URISyntaxException {
        try (InputStream in = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
            return new Callbacks(project()).of(in.readAllBytes(), type.getClassLoader());
        }
    }

    private ProjectClasses project() throws IOException, URISyntaxException {
        return new ProjectClasses(List.of(Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI())));
    }

    private static void declare(ClassWriter writer, int access, String name, String descriptor) {
        MethodVisitor method = writer.visitMethod(access, name, descriptor, null, null);
        method.visitCode();
        method.visitInsn(descriptor.endsWith("V") ? Opcodes.RETURN : Opcodes.ACONST_NULL);
        if (!descriptor.endsWith("V")) {
            method.visitInsn(Opcodes.ARETURN);
        }
        method.visitMaxs(1, 1);
        method.visitEnd();
    }
}
