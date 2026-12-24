package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.testing.Test;

/** Adds the recorder to one {@code Test} task. */
public final class RecordedTest {

    private static final String RUNTIME_MODULE = "test-gate-runtime";

    private RecordedTest() {
    }

    /** What recording needs to know about the project. */
    public static final class Recorder {

        private final FileCollection runtime;
        private final FileCollection classesDirs;
        private final Map<File, FileCollection> ownJars;
        private final Set<File> otherArchives;
        private final File shards;
        private final File classesList;

        /**
         * @param runtime      jars of the recorder
         * @param classesDirs  every class directory of the project
         * @param ownJars      jar of a source set to what it was built from
         * @param otherArchives other archives that this project builds
         */
        public Recorder(FileCollection runtime, FileCollection classesDirs,
                Map<File, FileCollection> ownJars, Set<File> otherArchives, File shards, File classesList) {
            this.runtime = runtime;
            this.classesDirs = classesDirs;
            this.ownJars = ownJars;
            this.otherArchives = otherArchives;
            this.shards = shards;
            this.classesList = classesList;
        }
    }

    public static void configure(Test test, Recorder recorder) {
        test.getInputs().property("testGate", "record");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is recording", task -> true);
        test.getReports().getJunitXml().getRequired().set(true);
        // Here and not in the action: the configuration cache stores the class path that the test JVM gets.
        test.setClasspath(classpath(test.getClasspath(), recorder));
        test.doFirst("attachTestGateRecorder", new Attach(test.getPath(), recorder));
    }

    // Suites that depend on the project itself get its jar. The recorder knows project classes by their class
    // directory, so classes from the jar would silently stay unrecorded.
    private static FileCollection classpath(FileCollection original, Recorder recorder) {
        Set<File> jars = Set.copyOf(recorder.ownJars.keySet());
        FileCollection result = original.filter(file -> !isArchive(file));
        for (Map.Entry<File, FileCollection> jar : recorder.ownJars.entrySet()) {
            result = result.plus(jar.getValue().filter(new IfPresent(original, jar.getKey())));
        }
        return result.plus(original.filter(file -> isArchive(file) && !jars.contains(file))).plus(recorder.runtime);
    }

    // By name: the archives may not exist yet.
    private static boolean isArchive(File file) {
        return file.getName().endsWith(".jar");
    }

    private static final class IfPresent implements Spec<File> {

        private final FileCollection classpath;
        private final File jar;

        IfPresent(FileCollection classpath, File jar) {
            this.classpath = classpath;
            this.jar = jar;
        }

        @Override
        public boolean isSatisfiedBy(File file) {
            return classpath.contains(jar);
        }
    }

    private static final class Attach implements Action<Task> {

        private final String path;
        private final Recorder recorder;

        Attach(String path, Recorder recorder) {
            this.path = path;
            this.recorder = recorder;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            TestChecks.check(test);
            // Only a green run may become a baseline.
            test.setIgnoreFailures(false);

            List<File> agents = recorder.runtime.getFiles().stream()
                    .filter(file -> file.getName().startsWith(RUNTIME_MODULE)).toList();
            if (agents.size() != 1) {
                throw new GradleException("Expected one " + RUNTIME_MODULE + " jar in testGateRuntime, but found "
                        + agents + ".");
            }
            rejectOtherArchives(test);
            writeClassesList();
            test.jvmArgs(
                    "-javaagent:" + agents.get(0).getAbsolutePath(),
                    "-Dtestgate.record=true",
                    "-Dtestgate.task=" + path,
                    "-Dtestgate.shards=" + recorder.shards.getAbsolutePath(),
                    "-Dtestgate.classes=" + recorder.classesList.getAbsolutePath());
        }

        private void rejectOtherArchives(Test test) {
            for (File file : test.getClasspath().getFiles()) {
                if (recorder.otherArchives.contains(file)) {
                    throw new GradleException("The test gate cannot record " + path + ": its class path contains "
                            + file + ", which this project builds itself.");
                }
            }
        }

        private void writeClassesList() {
            StringBuilder lines = new StringBuilder();
            for (File directory : recorder.classesDirs.getFiles()) {
                lines.append(directory.getAbsolutePath()).append('\n');
            }
            Path file = recorder.classesList.toPath();
            try {
                Files.createDirectories(file.getParent());
                Files.createDirectories(recorder.shards.toPath());
                Files.writeString(file, lines);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write " + file, e);
            }
        }
    }
}
