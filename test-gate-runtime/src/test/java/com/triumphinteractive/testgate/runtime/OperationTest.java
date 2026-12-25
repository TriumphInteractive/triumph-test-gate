package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The table against the class files of the libraries that it names, in the lowest and in the newest supported version:
 * every operation must be found where the frameworks have it. An operation that a new version moves or changes fails here,
 * and in a recording it makes the shard uncertain.
 */
class OperationTest {

    private static final String BEANS = "org/springframework/beans/factory/support/";
    private static final String CONTEXT = "org/springframework/context/support/AbstractApplicationContext";

    /** The class of a framework that has an operation whose row names no class. */
    private static final Map<Operation, String> DECLARED_BY = Map.ofEntries(
            Map.entry(Operation.LOAD, "org/springframework/test/context/cache/DefaultCacheAwareContextLoaderDelegate"),
            Map.entry(Operation.SWITCH, CONTEXT),
            Map.entry(Operation.SINGLETON, BEANS + "DefaultSingletonBeanRegistry"),
            Map.entry(Operation.OBJECT, BEANS + "FactoryBeanRegistrySupport"),
            Map.entry(Operation.OBJECT_TYPE, BEANS + "FactoryBeanRegistrySupport"),
            Map.entry(Operation.QUESTION, BEANS + "AbstractBeanFactory"),
            Map.entry(Operation.SCOPED_BEAN, BEANS + "AbstractBeanFactory"),
            Map.entry(Operation.CREATED, BEANS + "AbstractAutowireCapableBeanFactory"),
            Map.entry(Operation.REFRESH, CONTEXT),
            Map.entry(Operation.RUN, "org/springframework/boot/SpringApplication"),
            Map.entry(Operation.DESTROY, BEANS + "DefaultSingletonBeanRegistry"),
            Map.entry(Operation.OTHER_ARGUMENT_RESOLVER,
                    "org/springframework/messaging/handler/invocation/HandlerMethodArgumentResolverComposite"),
            Map.entry(Operation.SERVLET, "jakarta/servlet/GenericServlet"),
            Map.entry(Operation.FILTER, "org/springframework/web/filter/GenericFilterBean"));

    @Test
    void theLowestSupportedVersionsHaveEveryOperation() throws IOException {
        assertEveryOperation(System.getProperty("operation.libraries"));
    }

    @Test
    void theNewestSupportedVersionsHaveEveryOperation() throws IOException {
        assertEveryOperation(System.getProperty("operation.nextLibraries"));
    }

    @Test
    void aPatternMatchesAnyTextAtItsStars() {
        assertTrue(Operation.like("execute", "execute"));
        assertFalse(Operation.like("execute", "executed"));
        assertTrue(Operation.like("_createAndCache*", "_createAndCacheUntypedSerializer"));
        assertTrue(Operation.like("(La/B;*)Ljava/lang/Object;", "(La/B;Ljava/lang/String;Z)Ljava/lang/Object;"));
        assertTrue(Operation.like("(La/B;*)Ljava/lang/Object;", "(La/B;)Ljava/lang/Object;"));
        assertFalse(Operation.like("(La/B;*)Ljava/lang/Object;", "(La/C;)Ljava/lang/Object;"));
        assertTrue(Operation.like("*La/*", "(I)La/B;"));
        assertFalse(Operation.like("*La/*", "(I)Lb/B;"));
    }

    @Test
    void aRowWithAClassCountsOnlyInThatClass() {
        Operation row = Operation.CONVERTER;
        String descriptor = "(Lorg/springframework/core/convert/TypeDescriptor;Lorg/springframework/core/convert/"
                + "TypeDescriptor;)Lorg/springframework/core/convert/converter/GenericConverter;";
        assertTrue(row.matches(row.owner, "find", descriptor));
        assertFalse(row.matches("a/Other", "find", descriptor));
        assertTrue(Operation.SWITCH.matches("a/Other", "pause", "()V"));
        assertEquals(Set.of(), Set.copyOf(row.constants()));
    }

    private static void assertEveryOperation(String path) throws IOException {
        List<File> jars = new ArrayList<>();
        for (String jar : path.split(File.pathSeparator)) {
            jars.add(new File(jar));
        }
        for (Operation operation : Operation.values()) {
            String declaring = operation.owner != null ? operation.owner : DECLARED_BY.get(operation);
            assertNotNull(declaring, "This test names no class for " + operation);
            byte[] classFile = read(jars, declaring);
            assertNotNull(classFile, declaring + " is in none of " + jars);
            assertTrue(ContextLoadTransformer.operations(classFile).contains(operation),
                    operation + " is not in " + declaring + " of " + jars);
            // A row without a class may have each of its methods in another class.
            for (String name : operation.owner == null ? List.<String>of() : operation.names()) {
                assertTrue(hasMethod(classFile, operation, name),
                        operation + " finds no method " + name + " in " + declaring + " of " + jars);
            }
            if (operation.start != null && operation.start.asksInside()) {
                // Without the call inside, every load of the delegate of Spring would count as a boot.
                assertTrue(ContextLoadTransformer.hasInside(new ClassReader(classFile), operation.method,
                        operation.descriptor, operation), operation + " has not its calls inside in " + declaring);
            }
            List<String> uncertain = new ArrayList<>();
            assertNotNull(new ContextLoadTransformer(uncertain::add).transform(OperationTest.class.getClassLoader(),
                    declaring, null, null, classFile));
            assertEquals(List.of(), uncertain);
        }
    }

    /** Whether a class has a method with code that the row finds under this one of its names. */
    private static boolean hasMethod(byte[] classFile, Operation operation, String name) {
        boolean[] found = new boolean[1];
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature,
                    String[] exceptions) {
                found[0] |= (access & Opcodes.ACC_ABSTRACT) == 0 && Operation.like(name, method)
                        && Operation.like(operation.descriptor, descriptor);
                return null;
            }
        }, ClassReader.SKIP_CODE);
        return found[0];
    }

    private static byte[] read(List<File> jars, String className) throws IOException {
        for (File jar : jars) {
            try (JarFile file = new JarFile(jar)) {
                ZipEntry entry = file.getEntry(className + ".class");
                if (entry != null) {
                    try (InputStream in = file.getInputStream(entry)) {
                        return in.readAllBytes();
                    }
                }
            }
        }
        return null;
    }
}
