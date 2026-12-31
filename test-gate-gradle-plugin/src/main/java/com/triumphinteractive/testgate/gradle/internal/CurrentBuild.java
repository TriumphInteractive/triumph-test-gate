package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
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

        /** What an earlier run left that must not pass for the result of this one, in the order to delete it. */
        ListProperty<RegularFile> getEarlierResult();

        /**
         * The tasks that build what is on the class paths of the test tasks, each with the files and directories
         * that it declares as its outputs. {@link #UNKNOWN} alone if they cannot be told.
         */
        MapProperty<String, List<String>> getProducerOutputs();

        /** Those tasks and the tasks between them, each with the tasks that it depends on directly. */
        MapProperty<String, List<String>> getProducerDependencies();
    }

    /** The files that the start of a run writes and that the later steps go by. */
    enum Prepared { STATE, PLAN }

    /** In the place of the outputs of a task. */
    public static final String UNKNOWN = "";

    private volatile Map<String, List<String>> producerOutputs;
    private volatile Map<String, List<String>> producerDependencies;
    /** Skipped task to what uses a file that it left. */
    private final Map<String, String> leftoverUses = new ConcurrentHashMap<>();
    /** The task whose verdict this build needs, or {@code null} if it needs none. */
    private volatile String expectedVerdict;
    private final Set<String> reached = ConcurrentHashMap.newKeySet();
    private volatile Map<String, SortedSet<String>> graphClassFiles;
    private volatile ClassBytes graphBytes;
    private volatile String runId;
    private final Map<Prepared, String> prepared = new ConcurrentHashMap<>();
    private boolean earlierResultRemoved;
    private final Digests digests = new Digests();
    private final Map<String, Map<String, String>> reportsBefore = new ConcurrentHashMap<>();
    private final Map<String, TestOwners> owners = new ConcurrentHashMap<>();
    private final Set<String> comparedSetups = ConcurrentHashMap.newKeySet();
    private final Map<String, RuntimeException> stopped = new ConcurrentHashMap<>();
    private final Set<String> gatedTests = ConcurrentHashMap.newKeySet();
    private final Map<String, TaskInputs.Reads> reads = new ConcurrentHashMap<>();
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

    /** What a task reads that can run before a test. */
    void read(String task, TaskInputs.Reads directories) {
        reads.put(task, directories);
    }

    public Map<String, TaskInputs.Reads> reads() {
        return reads;
    }

    /**
     * @param classFiles test task path to the class files in its class directories, as the graph finds them
     * @param bytes      the content of the class directories, read before the engine read it
     */
    public void graphWritten(Map<String, SortedSet<String>> classFiles, ClassBytes bytes) {
        graphClassFiles = classFiles;
        graphBytes = bytes;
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
            graphBytes.requireSame(step, digests, true);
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

    /**
     * The files that were in the class directories when the graph was made must be there with the same content, at
     * every moment at which a test task compares itself with the plan.
     */
    void requireGraphBytes(String taskPath) {
        ClassBytes bytes = graphBytes;
        if (bytes == null) {
            throw new GradleException(taskPath + " needs the graph of this build, but testGateGraph did not run.");
        }
        bytes.requireSame(taskPath, digests, false);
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

    /** After all dependencies have finished, only a skipped one needs another look at the resolved class path. */
    boolean anySkipped(Set<String> tasks) {
        return !reached.containsAll(tasks);
    }

    /**
     * A condition may skip a task that builds something for the class paths of the test tasks, in this project or in
     * one that it depends on, as long as nothing uses what the task left from an earlier build: such a file may be
     * older than its sources, and it would be compared, tested, and found unchanged in the place of the code that is
     * there now. A file is used if it is on a class path of the test tasks, or if a task that builds something for
     * them has it among its inputs. A skipped task that left nothing, or only a report that nobody reads, does no
     * harm.
     *
     * @param step       the task that asks
     * @param tasks      names of the tasks, each observed with {@link #observe}
     * @param classPaths test task path to its class path
     */
    public void requireNoLeftovers(String step, Set<String> tasks, Map<String, Set<File>> classPaths) {
        List<String> problems = new ArrayList<>();
        for (String task : new TreeSet<>(tasks)) {
            if (reached.contains(task)) {
                continue;
            }
            String use = leftoverUses.get(task);
            List<String> roots = producerOutputs().getOrDefault(task, List.of(UNKNOWN));
            if (use == null && roots.contains(UNKNOWN)) {
                use = "the test gate cannot tell what it left from an earlier build: its outputs are not known. "
                        + NOT_RELATED;
            }
            for (Map.Entry<String, Set<File>> classPath : new TreeMap<>(classPaths).entrySet()) {
                String file = use == null ? leftover(roots, classPath.getValue()) : null;
                if (file != null) {
                    use = "what it left from an earlier build is on the class path of " + classPath.getKey() + ": "
                            + file + ".";
                }
            }
            if (use != null) {
                problems.add("A condition skipped " + task + ", and " + use);
            }
        }
        if (!problems.isEmpty()) {
            throw new GradleException(String.join(" ", problems) + " " + step + " cannot go on: the test gate cannot "
                    + "compare or test class files, resources, or archives that may be older than their sources. Let "
                    + "the task run, or delete what it left. A task that has nothing to do is fine if Gradle finds "
                    + "that out by its inputs and outputs (up to date), and not by a condition. Use builtBy on the "
                    + "class path entry so that Gradle schedules its producer before the plan and recording.");
        }
    }

    private static final String NOT_RELATED = "If the task has nothing to do with what is tested, let check depend "
            + "on it, and not a task that the classes, the resources, or the archives of the project need.";

    /**
     * Called when Gradle has asked the conditions of a producer and none skipped it. The tasks that it depends on
     * have ended by now, so one of them that was not reached was skipped, and this task is about to read what that
     * one left, if it has such a file among its inputs.
     */
    private void reached(String name, Task task) {
        reached.add(name);
        Map<String, List<String>> outputs = producerOutputs();
        Deque<String> open = new ArrayDeque<>(producerDependencies().getOrDefault(name, List.of()));
        Set<String> seen = new HashSet<>();
        Set<File> inputs = null;
        while (!open.isEmpty()) {
            String dependency = open.remove();
            if (!seen.add(dependency)) {
                continue;
            }
            open.addAll(producerDependencies().getOrDefault(dependency, List.of()));
            List<String> roots = outputs.get(dependency);
            if (roots == null || reached.contains(dependency) || leftoverUses.containsKey(dependency)) {
                continue;
            }
            if (roots.contains(UNKNOWN)) {
                leftoverUses.put(dependency, "the test gate cannot tell whether " + name + " reads what it left from "
                        + "an earlier build: its outputs are not known. " + NOT_RELATED);
                continue;
            }
            if (inputs == null) {
                try {
                    inputs = task.getInputs().getFiles().getFiles();
                } catch (RuntimeException e) {
                    leftoverUses.put(dependency, "the test gate cannot tell whether " + name + " reads what it left "
                            + "from an earlier build: the inputs of " + name + " are not known (" + e.getMessage()
                            + "). " + NOT_RELATED);
                    continue;
                }
            }
            String file = leftover(roots, inputs);
            if (file != null) {
                leftoverUses.put(dependency, name + " reads what it left from an earlier build: " + file + ".");
            }
        }
    }

    /**
     * @param roots files and directories that a skipped task declares as its outputs
     * @param used  files and directories that something reads
     * @return a file or directory that exists and is both below a root and among what is read, or null. A path that
     *         cannot be resolved counts as one, for example a link that leads nowhere
     */
    static String leftover(List<String> roots, Set<File> used) {
        Map<File, Place> places = new HashMap<>();
        for (String root : roots) {
            String path = root;
            try {
                Place output = Place.of(Path.of(root));
                for (File file : used) {
                    path = file.getPath();
                    Place place = places.get(file);
                    if (place == null) {
                        place = Place.of(file.toPath());
                        places.put(file, place);
                    }
                    if (place.isIn(output) && file.exists()) {
                        return path;
                    }
                    if (output.isIn(place) && Files.exists(output.path())) {
                        return root;
                    }
                }
            } catch (IOException e) {
                return path;
            }
        }
        return null;
    }

    private Map<String, List<String>> producerOutputs() {
        Map<String, List<String>> outputs = producerOutputs;
        if (outputs == null) {
            outputs = getParameters().getProducerOutputs().getOrElse(Map.of());
            producerOutputs = outputs;
        }
        return outputs;
    }

    private Map<String, List<String>> producerDependencies() {
        Map<String, List<String>> dependencies = producerDependencies;
        if (dependencies == null) {
            dependencies = getParameters().getProducerDependencies().getOrElse(Map.of());
            producerDependencies = dependencies;
        }
        return dependencies;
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

    /** @param listener what listens to the tests of the task in this execution */
    void owners(String taskPath, TestOwners listener) {
        owners.put(taskPath, listener);
    }

    TestOwners owners(String taskPath) {
        TestOwners listener = owners.remove(taskPath);
        if (listener == null) {
            throw new GradleException("The test gate did not listen to the tests of " + taskPath + ". Did a plugin "
                    + "remove an action of the task?");
        }
        return listener;
    }

    /** The task has compared its complete setup with the plan, after everything that it depends on. */
    void setupCompared(String taskPath) {
        comparedSetups.add(taskPath);
    }

    /**
     * Each participating test task must have compared itself with the plan in this build, also one that the plan
     * gives nothing to do: the plan was made before the task had its turn, and may be wrong about it. A task that is
     * disabled, or that a condition of the build script skips, never gets as far.
     *
     * @param step  the task that asks
     * @param tasks paths of the participating test tasks
     * @param run   what they compare themselves with, for the message
     */
    public void requireSetupsCompared(String step, Collection<String> tasks, String run) {
        // NO-SOURCE bypasses the action that would have reported a failure from the condition.
        tasks.stream().sorted().forEach(this::failIfStopped);
        List<String> missing = tasks.stream().filter(task -> !comparedSetups.contains(task)).sorted().toList();
        if (!missing.isEmpty()) {
            throw new GradleException(step + " cannot accept this run: " + String.join(", ", missing) + " did not "
                    + "compare itself with " + run + " in this build. The task is disabled, or a condition skipped it "
                    + "before the test gate was asked. Every task of testGate.testTasks must get its turn, also if "
                    + run + " has none of its tests: only then is it known that its filters, its options, and its "
                    + "class path are those of " + run + ". Leave a task that should not take part out of "
                    + "testGate.testTasks.");
        }
    }

    /** @param reason why the task must not go on, found where Gradle would not show it */
    void stopped(String taskPath, RuntimeException reason) {
        stopped.put(taskPath, reason);
    }

    /** Fails with the reason that {@link #stopped} was given for the task. */
    void failIfStopped(String taskPath) {
        RuntimeException reason = stopped.get(taskPath);
        if (reason != null) {
            throw reason;
        }
    }

    /** The tests of this task ran without the power to fail the build. */
    void gatedTestsRan(String taskPath) {
        gatedTests.add(taskPath);
    }

    /**
     * From here on the build is green only if a task has its say.
     *
     * @param task its name
     */
    public void expectVerdict(String task) {
        expectedVerdict = task;
    }

    /** The task that has the last word starts now: it passes, or it fails the build itself. */
    public void verdictStarted() {
        verdict = true;
    }

    /** @param text what the start of the run has just written */
    void prepared(Prepared what, String text) {
        prepared.put(what, text);
    }

    /**
     * What a run goes by must not change after its start: the tests that ran and the tests that the result names are
     * the same only then. The id in the file cannot show a change.
     *
     * @param file where the step found the text, for the message. A build script can give a task another file
     */
    void requirePrepared(Prepared what, File file, String text) {
        // Without a start in this build, the last step fails with the name of the task that did not run.
        String before = prepared.get(what);
        if (before != null && !before.equals(text)) {
            throw new GradleException(file + " changed while the build ran, or it is not the file that the test gate "
                    + "wrote for this run. What this run goes by must stay as it is: nothing else may write there, "
                    + "and no task may be given another file. Run again, one build at a time in one directory.");
        }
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
     * has no earlier moment to remove the result of the last run: it skips the code that runs when the task graph is
     * ready. A run that fails early, in a compiler for example, never reaches a task of the gate, and the old receipt,
     * of a run or of a part of a recording, would look like the result of this run.
     */
    @Override
    public void onFinish(FinishEvent event) {
        if (event instanceof TaskFinishEvent task && task.getResult() instanceof TaskFailureResult) {
            taskFailed = true;
        }
        removeEarlierResult();
    }

    /**
     * Not if a task failed: the build is red then, and the task that did not run is no news. If the news of a failed
     * task comes late, this adds a second failure to a failed build, which does no harm.
     */
    @Override
    public void close() {
        if ((expectedVerdict != null || !gatedTests.isEmpty()) && !verdict && !taskFailed) {
            SortedSet<String> tasks = new TreeSet<>(gatedTests);
            String last = expectedVerdict == null ? "testGateVerify" : expectedVerdict;
            String start = last.equals("testGateVerify") ? "testGatePlan selected tests" : "The test gate made a start";
            throw new GradleException((tasks.isEmpty() ? start
                    : "The test gate ran " + String.join(", ", tasks)) + " for " + last + ", but that task did not "
                    + "run: it is disabled, or a condition skipped it. In a gate run the tests do not fail the build "
                    + "themselves, so nothing has checked that the selected tests ran and passed, and there is no "
                    + "receipt. To run tests without the gate, leave " + last + " out of the build.");
        }
    }

    /** Only the first call of a build deletes, so that the result that this build writes stays. */
    public synchronized void removeEarlierResult() {
        if (!earlierResultRemoved) {
            earlierResultRemoved = true;
            getParameters().getEarlierResult().get().forEach(file -> RunFiles.delete(file.getAsFile()));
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
            service.get().reached(path, task);
            return true;
        }
    }
}
