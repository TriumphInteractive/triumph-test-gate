package com.triumphinteractive.testgate.runtime;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Entry point for {@code -javaagent}. Does nothing unless {@code testgate.record=true}. */
public final class TestGateAgent {

    /** The classes of the recorder are loaded already, and have no operation. */
    private static final String OWN = TestGateAgent.class.getPackageName() + ".";

    private TestGateAgent() {
    }

    public static void premain(String arguments, Instrumentation instrumentation) {
        RecorderState state = TestGateRecorder.current().state();
        if (state == null) {
            return;
        }
        try {
            String list = System.getProperty("testgate.classes");
            if (list == null) {
                throw new IllegalStateException("The system property testgate.classes is missing");
            }
            ProjectClasses project = ProjectClasses.read(Path.of(list));
            instrumentation.addTransformer(transformer(project, state), true);
            // After the one above, which compares the bytes with the class file.
            ContextLoadTransformer operations = new ContextLoadTransformer(state::uncertain);
            instrumentation.addTransformer(operations, true);
            observeLoaded(instrumentation, project, operations, state::uncertain);
            state.agentAttached();
        } catch (Throwable e) {
            state.uncertain("The recording agent could not start: " + Failures.text(e));
        }
    }

    static ProjectClassTransformer transformer(ProjectClasses project, RecorderState state) {
        return new ProjectClassTransformer(project, state.store(), state::uncertain);
    }

    /**
     * An agent that started earlier may have loaded classes. A class of the project has run without the recorder, so
     * its hits are lost. Every other class goes through the transformers again, as if it were loaded now: one of them
     * may have an operation of the table. A class that does not get there makes the recording uncertain. The JVM shows
     * arrays and hidden classes to no transformer at any time.
     */
    static void observeLoaded(Instrumentation instrumentation, ProjectClasses project, ContextLoadTransformer operations,
            Consumer<String> uncertain) {
        List<Class<?>> early = new ArrayList<>();
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            String name = loaded.getName().replace('.', '/');
            if (loaded.getClassLoader() == null) {
                continue;
            }
            if (!project.files(name).isEmpty()) {
                uncertain.accept("Class " + name + " was loaded before the recording agent");
            } else if (!loaded.getName().startsWith(OWN) && instrumentation.isModifiableClass(loaded)) {
                early.add(loaded);
            }
        }
        if (early.isEmpty()) {
            return;
        }
        Set<Class<?>> seen = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        Map<Class<?>, Throwable> failed = new IdentityHashMap<>();
        operations.collectRetransformed(seen);
        try {
            instrumentation.retransformClasses(early.toArray(Class<?>[]::new));
        } catch (Throwable all) {
            // One class that the JVM refuses fails the call for all of them.
            seen.clear();
            for (Class<?> loaded : early) {
                try {
                    instrumentation.retransformClasses(loaded);
                } catch (Throwable e) {
                    failed.put(loaded, e);
                }
            }
        } finally {
            operations.collectRetransformed(null);
        }
        for (Class<?> loaded : early) {
            if (failed.containsKey(loaded) || !seen.contains(loaded)) {
                uncertain.accept("Class " + loaded.getName() + " was loaded before the recording agent, which could not "
                        + "observe it afterwards"
                        + (failed.containsKey(loaded) ? ": " + Failures.text(failed.get(loaded)) : ""));
            }
        }
    }
}
