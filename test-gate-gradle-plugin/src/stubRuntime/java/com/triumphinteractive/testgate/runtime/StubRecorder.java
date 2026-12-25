package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.stream.Collectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/** Stand-in for the recorder: notes which project classes were loaded, and which test classes ran. */
public final class StubRecorder implements TestExecutionListener {

    private static final Set<String> CLASSES = new ConcurrentSkipListSet<>();
    private static boolean agent;

    private final Set<String> tests = new TreeSet<>();

    public static void premain(String arguments, Instrumentation instrumentation) throws IOException {
        agent = true;
        List<Path> directories = Files.readAllLines(Path.of(System.getProperty("testgate.classes"))).stream()
                .map(Path::of).toList();
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain,
                    byte[] bytes) {
                // As the recorder: a class of the project is one whose bytes are in a class directory under its
                // name, wherever it was loaded from. A suite can get the project as a jar.
                for (Path directory : directories) {
                    try {
                        if (name != null && Arrays.equals(bytes, Files.readAllBytes(directory.resolve(name + ".class")))) {
                            CLASSES.add(name);
                        }
                    } catch (IOException | RuntimeException e) {
                        // Not a class of this directory.
                    }
                }
                return null;
            }
        });
    }

    @Override
    public void executionStarted(TestIdentifier identifier) {
        if (identifier.getSource().orElse(null) instanceof ClassSource source) {
            tests.add(source.getClassName().replaceAll("\\$.*", ""));
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan plan) {
        if (!agent || !Boolean.getBoolean("testgate.record")) {
            throw new IllegalStateException("The recorder is on the class path, but not as an agent");
        }
        Path shard = Path.of(System.getProperty("testgate.shards"),
                "worker-" + ProcessHandle.current().pid() + "-1.json");
        try {
            Files.writeString(shard, "{\"task\": \"" + System.getProperty("testgate.task") + "\", \"classes\": "
                    + array(CLASSES) + ", \"tests\": " + array(tests) + "}\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String array(Collection<String> values) {
        return values.stream().map(value -> '"' + value + '"').collect(Collectors.joining(", ", "[", "]"));
    }
}
