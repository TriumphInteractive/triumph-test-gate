package com.triumphinteractive.testgate.gradle.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.specs.Spec;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;
import org.gradle.tooling.events.task.TaskFailureResult;
import org.gradle.tooling.events.task.TaskFinishEvent;

/**
 * What this build itself has done for the gate of one project. A file in the build directory can be left from an
 * earlier build; what this service knows cannot. So each step of a run asks here for the step before it: the graph for
 * the tasks that write classes, the plan and the start of a recording for the graph, and the task at the end for the
 * plan or the start of the recording. A step that is disabled or skipped by a condition thus stops the run.
 *
 * <p>The last step cannot ask anyone. The tests of a gate run do not fail the build, {@code testGateVerify} does, so
 * a build in which that task is disabled or skipped would be green whatever the tests did. This service is closed
 * when the build ends, and it fails the build then if tests ran for a verdict that never came.
 */
public abstract class CurrentBuild
        implements BuildService<CurrentBuild.Parameters>, OperationCompletionListener, AutoCloseable {

    public interface Parameters extends BuildServiceParameters {

        /** Where {@code testGateVerify} writes. */
        RegularFileProperty getReceipt();
    }

    private final Set<String> reached = ConcurrentHashMap.newKeySet();
    private volatile Map<String, SortedSet<String>> graphClassFiles;
    private volatile String runId;
    private boolean receiptRemoved;
    private final Digests digests = new Digests();
    private final Map<String, Map<String, String>> reportsBefore = new ConcurrentHashMap<>();
    private final Set<String> gatedTests = ConcurrentHashMap.newKeySet();
    private volatile boolean verdict;
    private volatile boolean taskFailed;

    /**
     * Notes that no condition skips the task. Gradle asks the conditions of a task in order and stops at the first one
     * that skips it, and {@code enabled} is always the first. A condition that is added last is thus asked if and only
     * if the task runs, is up to date, comes from the build cache, or has no source.
     *
     * @param name what {@link #requireReached} knows the task by
     */
    public static void observe(Task task, String name, Provider<CurrentBuild> service) {
        task.usesService(service);
        task.onlyIf("the test gate observes this task", new Observer(name, service));
    }

    /** @param classFiles test task path to the class files in its class directories, as the graph finds them */
    public void graphWritten(Map<String, SortedSet<String>> classFiles) {
        graphClassFiles = classFiles;
    }

    /**
     * The graph must be of this build and describe the test classes that are there now: a plan or a recording with
     * other classes than the graph has would not notice a test that is missing.
     *
     * @param step       the task that asks, for the message
     * @param classFiles as in {@link #graphWritten}
     */
    public void requireGraph(String step, Map<String, SortedSet<String>> classFiles) {
        Map<String, SortedSet<String>> graph = graphClassFiles;
        if (graph == null) {
            throw new GradleException(step + " needs the graph of this build, but testGateGraph did not run. "
                    + "Is it disabled, or does a condition skip it? The graph of an earlier build may describe other "
                    + "classes.");
        }
        if (graph.equals(classFiles)) {
            return;
        }
        List<String> changes = new ArrayList<>();
        Set<String> tasks = new TreeSet<>(graph.keySet());
        tasks.addAll(classFiles.keySet());
        for (String task : tasks) {
            SortedSet<String> before = graph.getOrDefault(task, new TreeSet<>());
            SortedSet<String> now = classFiles.getOrDefault(task, new TreeSet<>());
            before.stream().filter(name -> !now.contains(name)).forEach(name -> changes.add(name + " is gone"));
            now.stream().filter(name -> !before.contains(name)).forEach(name -> changes.add(name + " is new"));
        }
        throw new GradleException("The test classes changed after testGateGraph had read them: "
                + String.join(", ", changes) + ". " + step + " cannot go on with a graph that describes other "
                + "classes. A task that writes or deletes class files must run before the classes task of its "
                + "source set ends.");
    }

    /** One for the build, so that a file on several class paths, or at several moments, is read once. */
    public Digests digests() {
        return digests;
    }

    /**
     * Tasks that write the classes and resources of the project, or that build what is on the class paths of its
     * test tasks, in this project and in the projects that it depends on, must have done their work. What a skipped
     * task left from an earlier build would be compared, tested, and found unchanged, in the place of the code that
     * is there now. Disabling a task is a condition, too.
     *
     * @param step  the task that asks
     * @param tasks paths of the tasks, each observed with {@link #observe}
     */
    public void requireReached(String step, Set<String> tasks) {
        List<String> skipped = tasks.stream().filter(path -> !reached.contains(path)).sorted().toList();
        if (!skipped.isEmpty()) {
            throw new GradleException("A condition skipped " + String.join(", ", skipped) + ". " + step
                    + " cannot go on: the test gate cannot compare or test class files, resources, or archives that "
                    + "may be older than their sources. A task that has nothing to do is fine if Gradle finds that "
                    + "out by its inputs and outputs (up to date), and not by a condition.");
        }
    }

    /** @param reports the reports in the report directory of a test task directly before its tests */
    void reportsBefore(String taskPath, Map<String, String> reports) {
        reportsBefore.put(taskPath, reports);
    }

    Map<String, String> reportsBefore(String taskPath) {
        Map<String, String> reports = reportsBefore.get(taskPath);
        if (reports == null) {
            throw new GradleException("The test gate did not look at the reports of " + taskPath + " before its "
                    + "tests. Did a plugin remove an action of the task?");
        }
        return reports;
    }

    /** The tests of this task ran without the power to fail the build. */
    void gatedTestsRan(String taskPath) {
        gatedTests.add(taskPath);
    }

    /** {@code testGateVerify} has its say now: it passes, or it fails the build itself. */
    public void verdictStarted() {
        verdict = true;
    }

    /** @param id the id of the plan or of the recording that this build has started */
    public void runStarted(String id) {
        runId = id;
    }

    /**
     * @param id      the id in the file that the step before left
     * @param step    the task that asks
     * @param earlier the task that must have written the file in this build
     */
    public void requireRun(String id, String step, String earlier) {
        String started = runId;
        if (started == null) {
            throw new GradleException(step + " needs the work of " + earlier + " in this build, but that task did "
                    + "not run. Is it disabled, or does a condition skip it? What an earlier build left behind says "
                    + "nothing about this one.");
        }
        if (!started.equals(id)) {
            throw new GradleException(step + " found the id " + id + ", but " + earlier + " started " + started
                    + " in this build. Did another build write into the same build directory at the same time?");
        }
    }

    /**
     * The end of the first task of the build, whatever it is and however it ends. A build from the configuration cache
     * has no earlier moment to remove the receipt of the last run: it skips the code that runs when the task graph is
     * ready. A run that fails early, in a compiler for example, never reaches a task of the gate, and the old receipt
     * would look like the result of this run.
     */
    @Override
    public void onFinish(FinishEvent event) {
        if (event instanceof TaskFinishEvent task && task.getResult() instanceof TaskFailureResult) {
            taskFailed = true;
        }
        removeEarlierReceipt();
    }

    /**
     * Not if a task failed: the build is red then, and the task that did not run is no news. If the news of a failed
     * task comes late, this adds a second failure to a failed build, which does no harm.
     */
    @Override
    public void close() {
        if (!gatedTests.isEmpty() && !verdict && !taskFailed) {
            SortedSet<String> tasks = new TreeSet<>(gatedTests);
            throw new GradleException("The test gate ran " + String.join(", ", tasks) + " for testGateVerify, but that "
                    + "task did not run: it is disabled, or a condition skipped it. In a gate run the tests do not fail "
                    + "the build themselves, so nothing has checked them, and there is no receipt. To run tests "
                    + "without the gate, leave testGateVerify out of the build.");
        }
    }

    /** Only the first call of a build deletes, so that the receipt that this build writes stays. */
    public synchronized void removeEarlierReceipt() {
        if (!receiptRemoved) {
            receiptRemoved = true;
            RunFiles.delete(getParameters().getReceipt().get().getAsFile());
        }
    }

    private static final class Observer implements Spec<Task> {

        private final String path;
        private final Provider<CurrentBuild> service;

        Observer(String path, Provider<CurrentBuild> service) {
            this.path = path;
            this.service = service;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            service.get().reached.add(path);
            return true;
        }
    }
}
