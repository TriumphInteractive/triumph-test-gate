package com.triumphinteractive.testgate.runtime;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;

/** Entry point for {@code -javaagent}. Does nothing unless {@code testgate.record=true}. */
public final class TestGateAgent {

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
            instrumentation.addTransformer(new ProjectClassTransformer(project, state.store(), state::uncertain), true);
            // After the one above, which compares the bytes with the class file.
            instrumentation.addTransformer(new ContextLoadTransformer(state::uncertain), true);
            for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
                String name = loaded.getName().replace('.', '/');
                if (loaded.getClassLoader() != null && !project.files(name).isEmpty()) {
                    state.uncertain("Class " + name + " was loaded before the recording agent");
                }
            }
            state.agentAttached();
        } catch (Throwable e) {
            state.uncertain("The recording agent could not start: " + e);
        }
    }
}
