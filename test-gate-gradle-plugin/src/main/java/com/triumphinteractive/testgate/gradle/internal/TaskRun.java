package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.function.Predicate;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/**
 * What a test task of a gate run or of a recording does directly before and directly after its tests. Both kinds of
 * run compare the task with what the engine was told about it, at both moments, and take the reports of the task
 * aside before anything else can write there.
 */
public final class TaskRun {

    private final File state;
    private final File marker;
    private final File reports;
    private final File owners;
    private final File projectDir;
    private final TestClassPaths classPaths;
    private final Set<String> producers;
    private final List<String> unknownProducers;
    private final Set<String> compared;
    private final Provider<CurrentBuild> build;

    /**
     * @param state      the setups of the test tasks when the run started
     * @param marker     says that the task finished, and with which plan or recording
     * @param reports    directory of the gate for the JUnit XML of this task
     * @param owners     file of the gate with every result of the task and the test class that ran it
     * @param projectDir of the project of the task, which a task may not ask for while it runs
     * @param unknownProducers class directories of the task that no known task writes
     */
    public TaskRun(File state, File marker, File reports, File owners, File projectDir, TestClassPaths classPaths,
            Set<String> producers, List<String> unknownProducers, Set<String> compared, Provider<CurrentBuild> build) {
        this.state = state;
        this.marker = marker;
        this.reports = reports;
        this.owners = owners;
        this.projectDir = projectDir;
        this.classPaths = classPaths;
        this.producers = producers;
        this.unknownProducers = unknownProducers;
        this.compared = compared;
        this.build = build;
    }

    /**
     * When Gradle asks the conditions of the task, which it also does for a task without planned tests, and after
     * everything that the task depends on: the task must be the one that the plan was made for, with its filters, its
     * options, the classes that it looks at, and its class path. Only then may the plan give it nothing to do, and
     * {@code testGateVerify} asks whether this happened.
     */
    void beforeDecision(Test test) {
        requireSameSetup(test, classFile -> true);
        requireNoLateClasses(test);
        build.get().setupCompared(test.getPath());
    }

    /** The id of the recording or of the part, or nothing that means something in a gate run in one build. */
    String id() {
        return RunState.read(state, build.get()).id();
    }

    /**
     * Fails unless the state is of a run that this build started.
     *
     * @param start the task that starts it
     */
    void requireStarted(String taskPath, String start) {
        build.get().requireRun(id(), taskPath, start);
    }

    /** What this part has of a task. */
    ChosenTests assigned(String taskPath) {
        return RunState.read(state, build.get()).assigned(taskPath);
    }

    void beforeTests(Test test) {
        // First: if anything from here on fails, nothing says that this task ran, and nothing old is left.
        RunFiles.deleteEvidence(marker, owners);
        // Nothing is left out yet: the selection is applied after this.
        requireSameSetup(test, classFile -> true);
        requireNoLateClasses(test);
        build.get().reportsBefore(test.getPath(), OwnReports.state(publicReports(test)));
        // Now and not when the build is configured: the listener holds what one execution ran, and so it is no part
        // of the task that the configuration cache stores.
        TestOwners listener = new TestOwners();
        build.get().owners(test.getPath(), listener);
        test.addTestListener(listener);
    }

    /**
     * @param planned tells which of the class files the test gate left in the task
     * @param id      the plan or the recording that the task followed
     */
    void afterTests(Test test, Predicate<String> planned, String id) {
        // First, so that the reports are those of these tests whatever happens next.
        OwnReports.keep(publicReports(test), build.get().reportsBefore(test.getPath()), reports);
        TestOwners listener = build.get().owners(test.getPath());
        test.removeTestListener(listener);
        if (!listener.lostJvms().isEmpty()) {
            throw new GradleException(String.join(", ", listener.lostJvms()) + " of " + test.getPath() + " ended in "
                    + "the middle of the tests, so tests are missing in the results. Something in a test ended the "
                    + "JVM, for example System.exit(0).");
        }
        requireSameSetup(test, planned);
        // The marker comes last and has the id that the file has: it says that both are complete.
        try {
            listener.write(owners, test.getPath(), id);
            RunState.writeMarker(marker, id);
        } catch (RuntimeException e) {
            RunFiles.deleteEvidence(marker, owners);
            throw e;
        }
    }

    private void requireSameSetup(Test test, Predicate<String> planned) {
        long start = System.nanoTime();
        CurrentBuild current = build.get();
        if (current.anySkipped(producers)) {
            current.requireNoLeftovers(test.getPath(), producers, Map.of(test.getPath(),
                    new LinkedHashSet<>(classPaths.files(test.getClasspath().getFiles(), current.digests()))));
        }
        RunState.read(state, current)
                .requireSameSetup(test, projectDir, classPaths, current.digests(), compared, planned);
        current.requireGraphBytes(test.getPath());
        test.getLogger().info("Compared {} with what the engine was told in {} ms. Class paths of this build so far: "
                + "{}.", test.getPath(), (System.nanoTime() - start) / 1_000_000, current.digests().counts());
    }

    /**
     * Tests may write class files, so a new one does not count otherwise. But if nobody knows who writes to a class
     * directory, it can be a test that was compiled after the plan, and the plan would never miss it.
     */
    private void requireNoLateClasses(Test test) {
        if (unknownProducers.isEmpty()) {
            return;
        }
        SortedSet<String> late = TestSetup.classFiles(unknownProducers.stream().map(File::new).toList());
        late.removeAll(RunState.read(state, build.get()).classFilesOf(test.getPath()));
        if (!late.isEmpty()) {
            throw new GradleException("The test gate does not know " + String.join(", ", late) + ", which "
                    + test.getPath() + " looks at: something wrote there after testGateGraph had read the classes, and "
                    + "no known task does. Let the class directories of the task say which task builds them, with "
                    + "testClassesDirs = files(<directory>).builtBy(<task>), and let that task declare its outputs.");
        }
    }

    private static File publicReports(Test test) {
        return test.getReports().getJunitXml().getOutputLocation().get().getAsFile();
    }
}
