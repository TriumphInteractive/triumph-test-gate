package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the agent does with the classes that were loaded before it started. */
class TestGateAgentTest {

    @TempDir
    Path directory;

    private final List<String> uncertain = new ArrayList<>();
    private final ContextLoadTransformer operations = new ContextLoadTransformer(uncertain::add);

    @Test
    void aClassThatWasLoadedEarlierGoesThroughTheTransformerAgain() throws IOException {
        List<Class<?>> changed = new ArrayList<>();

        TestGateAgent.observeLoaded(instrumentation(classes -> {
            for (Class<?> loaded : classes) {
                changed.add(loaded);
                transform(loaded);
            }
        }, Test.class, String.class, Test[].class), noProject(), operations, uncertain::add);

        // Not a class of the JDK, and not an array.
        assertEquals(List.of(Test.class), changed);
        assertEquals(List.of(), uncertain);
    }

    @Test
    void aClassThatDoesNotReachTheTransformerIsUncertain() throws IOException {
        TestGateAgent.observeLoaded(instrumentation(classes -> { }, Test.class), noProject(), operations,
                uncertain::add);

        assertEquals(List.of("Class org.junit.jupiter.api.Test was loaded before the recording agent, which could not "
                + "observe it afterwards"), uncertain);
    }

    /** The JVM changes all classes of a call or none of them. */
    @Test
    void aClassThatTheJvmRefusesIsUncertainAndTheOthersAreChanged() throws IOException {
        List<Class<?>> changed = new ArrayList<>();

        TestGateAgent.observeLoaded(instrumentation(classes -> {
            for (Class<?> loaded : classes) {
                transform(loaded);
                if (loaded == TempDir.class) {
                    throw new UnsupportedOperationException("refused");
                }
            }
            changed.addAll(classes);
        }, Test.class, TempDir.class), noProject(), operations, uncertain::add);

        assertEquals(List.of(Test.class), changed);
        assertEquals(List.of("Class org.junit.jupiter.api.io.TempDir was loaded before the recording agent, which could "
                + "not observe it afterwards: java.lang.UnsupportedOperationException: refused"), uncertain);
    }

    @Test
    void aClassOfTheProjectThatWasLoadedEarlierIsUncertain() throws Exception {
        ProjectClasses project = new ProjectClasses(
                List.of(Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI())));
        List<Class<?>> changed = new ArrayList<>();

        TestGateAgent.observeLoaded(instrumentation(classes -> changed.addAll(classes), TestGateAgentTest.class),
                project, operations, uncertain::add);

        assertEquals(List.of(), changed);
        assertEquals(1, uncertain.size(), uncertain::toString);
        assertTrue(uncertain.get(0).endsWith("TestGateAgentTest was loaded before the recording agent"),
                uncertain::toString);
    }

    private ProjectClasses noProject() throws IOException {
        return new ProjectClasses(List.of(directory));
    }

    private void transform(Class<?> loaded) {
        String name = loaded.getName().replace('.', '/');
        try (InputStream in = loaded.getClassLoader().getResourceAsStream(name + ".class")) {
            operations.transform(loaded.getClassLoader(), name, loaded, null, in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An instrumentation that has loaded these classes and passes each call to change classes on. */
    private static Instrumentation instrumentation(Consumer<List<Class<?>>> retransform, Class<?>... loaded) {
        return (Instrumentation) Proxy.newProxyInstance(TestGateAgentTest.class.getClassLoader(),
                new Class<?>[] {Instrumentation.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getAllLoadedClasses" -> loaded;
                    case "isModifiableClass" -> !((Class<?>) arguments[0]).isArray();
                    case "retransformClasses" -> {
                        retransform.accept(List.of((Class<?>[]) arguments[0]));
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
