package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.OtherProjects;
import com.triumphinteractive.testgate.gradle.internal.SourceLayout;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.execution.TaskExecutionGraph;
import org.gradle.api.file.FileCollection;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.compile.AbstractCompile;
import org.gradle.api.tasks.compile.CompileOptions;
import org.gradle.api.tasks.compile.GroovyCompile;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;

/**
 * What the participating test tasks use of the other projects of their build, by the rules of docs/CONTRACTS.md,
 * section 14. Whatever it cannot decide on stays unknown to the engine, which then runs everything.
 *
 * <p>It asks tasks for their dependencies. Gradle answers that only while it puts the task graph together, and never
 * with isolated projects. {@link #get} is part of that, because the graph of the gate depends on the classes that it
 * finds. The rest waits for {@link #close}, when it is known which other tasks run.
 */
final class DependencyProjects {

    private static final Found NOTHING = new Found(List.of(), Set.of(), Set.of(), List.of(), List.of(), Map.of(),
            Map.of(), Map.of());

    private final Project project;
    private final SourceLayout own;
    private final Supplier<List<Test>> testTasks;
    private final Supplier<Boolean> grails;
    private final boolean isolated;
    private final Map<Task, Set<Task>> dependencies = new HashMap<>();
    private final SortedMap<Project, SourceLayout> covered = new TreeMap<>();
    /** Projects on a class path that stay unknown, each with the reason. */
    private final SortedMap<String, String> notCovered = new TreeMap<>();
    /** What the tests and the gate need, filled by the search. */
    private final Set<Task> needed = new HashSet<>();
    private final Map<Task, Set<Task>> processorBuilders = new HashMap<>();
    private String problem;
    private boolean ready;
    private boolean searching;
    private Found found;
    private OtherProjects others;

    /**
     * What the gate takes from the covered projects.
     *
     * @param classesDirs    class directories, with the tasks that build them
     * @param classesTasks   tasks after which the classes are complete
     * @param directoryNames class and resource directories, with their names on a class path
     * @param jars           jar to the directories that it is built from
     * @param jarNames       the same jars with their names on a class path
     */
    record Found(
            List<Object> classesDirs,
            Set<File> sourceDirs,
            Set<File> resourceDirs,
            List<File> grailsAppDirs,
            List<Task> classesTasks,
            Map<File, String> directoryNames,
            Map<File, List<File>> jars,
            Map<File, String> jarNames) {
    }

    DependencyProjects(Project project, SourceLayout own, Supplier<List<Test>> testTasks, Supplier<Boolean> grails,
            boolean isolated) {
        this.project = project;
        this.own = own;
        this.testTasks = testTasks;
        this.grails = grails;
        this.isolated = isolated;
        if (!isolated) {
            // Before, a build script can still add a dependency. With configure on demand this comes too late.
            project.getGradle().projectsEvaluated(gradle -> ready = true);
        }
    }

    /** Nothing before all projects are evaluated, and nothing new once the task graph is ready. */
    Found get() {
        // In a recording a test task depends on the classes that this finds, so the search comes back here.
        if (found == null && ready && !searching) {
            searching = true;
            try {
                found = search();
            } catch (RuntimeException e) {
                // If it matters to the build, Gradle comes across it as well and says so.
                problem = describe(e);
                found = NOTHING;
            } finally {
                searching = false;
            }
        }
        return found == null ? NOTHING : found;
    }

    /**
     * The task graph is ready.
     *
     * @param taskGraph {@code null} if there is no plan to make
     */
    void close(TaskExecutionGraph taskGraph) {
        ready = false;
        if (taskGraph == null) {
            return;
        }
        // The plan has a message of its own for isolated projects, which may not even look at the tasks of others.
        if (isolated || project.getRootProject().getAllprojects().size() == 1) {
            others = new OtherProjects(Map.of());
        } else if (found == null) {
            others = unknown("Gradle configures on demand, so their tasks are known too late");
        } else if (problem != null) {
            others = unknown(problem);
        } else {
            try {
                others = examine(taskGraph);
            } catch (RuntimeException e) {
                // The graph has the classes of the covered projects, so each of them needs the reason.
                SortedMap<String, String> notFollowed = new TreeMap<>();
                covered.keySet().forEach(owner -> notFollowed.put(owner.getPath(), describe(e)));
                others = new OtherProjects(notCovered, coveredSources(), notFollowed, Set.of(), project.files(),
                        Map.of(), Map.of(), project.files(), Set.of(), Set.of());
            }
        }
        needed.clear();
        dependencies.clear();
        processorBuilders.clear();
    }

    /** Source directories of the covered projects, each with the path of its project. */
    private SortedMap<String, String> coveredSources() {
        SortedMap<String, String> result = new TreeMap<>();
        covered.forEach((owner, layout) -> layout.mainSourceDirs().forEach(
                directory -> result.put(directory.getAbsolutePath(), owner.getPath())));
        return result;
    }

    private static OtherProjects unknown(String reason) {
        return new OtherProjects(Map.of("other projects", reason));
    }

    private String describe(RuntimeException e) {
        project.getLogger().info("The test gate cannot tell what {} uses of other projects", project, e);
        return "Gradle does not say what the tests use of them (" + e + ")";
    }

    /** What the plan has to know. Ask after {@link #close}. */
    OtherProjects others() {
        return others;
    }

    private Found search() {
        List<Test> tests = testTasks.get();
        Set<Task> suppliers = new HashSet<>();
        Set<File> testClasses = new HashSet<>();
        for (Test test : tests) {
            suppliers.addAll(builders(test.getClasspath(), test));
            testClasses.addAll(test.getTestClassesDirs().getFiles());
        }
        SortedMap<Project, Set<String>> supplied = new TreeMap<>();
        for (Task supplier : suppliers) {
            Project owner = supplier.getProject();
            if (owner.getGradle() != project.getGradle() || owner.equals(project)) {
                continue;
            }
            for (SourceSet sourceSet : SourceLayout.sourceSets(owner)) {
                if (builds(supplier, sourceSet) && Collections.disjoint(testClasses,
                        sourceSet.getOutput().getClassesDirs().getFiles()) && !waitsForGate(owner, sourceSet, tests)) {
                    supplied.computeIfAbsent(owner, key -> new HashSet<>()).add(sourceSet.getName());
                }
            }
        }
        supplied.forEach((owner, names) -> covered.put(owner, new SourceLayout(owner, names, () -> List.of(), grails)));
        remember(tests);

        List<Object> classesDirs = new ArrayList<>();
        Set<File> sourceDirs = new TreeSet<>();
        Set<File> resourceDirs = new TreeSet<>();
        List<File> grailsAppDirs = new ArrayList<>();
        List<Task> classesTasks = new ArrayList<>();
        Map<File, String> directoryNames = new HashMap<>();
        Map<File, List<File>> jars = new HashMap<>();
        Map<File, String> jarNames = new HashMap<>();
        covered.forEach((owner, layout) -> {
            String prefix = owner.getPath() + "/";
            classesDirs.addAll(layout.mainClassesDirs());
            sourceDirs.addAll(layout.mainSourceDirs());
            resourceDirs.addAll(layout.mainResourceDirs());
            grailsAppDirs.add(owner.file("grails-app"));
            classesTasks.addAll(layout.classesTasks());
            layout.outputDirs(layout.mainClassesDirs()).forEach(
                    (directory, name) -> directoryNames.putIfAbsent(directory, prefix + name));
            // Only a jar that the class paths need anyway: asking the project for its jar task would create one.
            layout.jars(name -> suppliers.stream().filter(task -> task.getProject().equals(owner)
                    && task.getName().equals(name)).findFirst().orElse(null), true).forEach((jar, builtFrom) -> {
                        jars.put(jar, builtFrom);
                        jarNames.put(jar, prefix + jar.getName());
                    });
        });
        return new Found(classesDirs, sourceDirs, resourceDirs, grailsAppDirs, classesTasks, directoryNames, jars,
                jarNames);
    }

    /**
     * The graph of the gate waits for the classes task, and the tests wait for the graph. A test task that needs only
     * the compiler of the source set can come before its classes task, and all of that would be a circle.
     */
    private boolean waitsForGate(Project owner, SourceSet sourceSet, List<Test> tests) {
        Task classes = owner.getTasks().findByName(sourceSet.getClassesTaskName());
        if (classes == null) {
            return false;
        }
        for (Task task : closure(List.of(classes), this::dependencies)) {
            if (tests.contains(task) || task instanceof EngineTask && task.getProject().equals(project)) {
                notCovered.put(owner.getPath(), classes.getPath() + " needs " + task.getPath());
                return true;
            }
        }
        return false;
    }

    /** Everything that the tests and the gate need, as it is known before the task graph is ready. */
    private void remember(List<Test> tests) {
        List<Task> roots = new ArrayList<>(tests);
        roots.addAll(own.classesTasks());
        covered.values().forEach(layout -> roots.addAll(layout.classesTasks()));
        needed.addAll(closure(roots, task -> {
            Set<Task> result = new HashSet<>(dependencies(task));
            result.removeIf(EngineTask.class::isInstance);
            return result;
        }));
        for (Task task : needed) {
            FileCollection processors = processorPath(task);
            if (processors != null) {
                processorBuilders.put(task, builders(processors, task));
            }
        }
    }

    /** Only asks the task graph and what {@link #remember} left: no task can say what it depends on any more. */
    private OtherProjects examine(TaskExecutionGraph taskGraph) {
        Set<Task> scheduled = new HashSet<>(taskGraph.getAllTasks());
        Map<Task, Set<Task>> known = new HashMap<>();
        Function<Task, Set<Task>> direct = task -> known.computeIfAbsent(task, key -> {
            Set<Task> result = new HashSet<>(dependencies.getOrDefault(key, Set.of()));
            if (scheduled.contains(key)) {
                result.addAll(taskGraph.getDependencies(key));
            }
            return result;
        });
        List<Test> tests = testTasks.get();
        List<Task> roots = new ArrayList<>(needed);
        scheduled.stream().filter(task -> tests.contains(task)
                || task instanceof EngineTask && task.getProject().equals(project)).forEach(roots::add);
        SortedSet<Task> walk = closure(roots, direct);
        walk.removeIf(EngineTask.class::isInstance);
        // Nobody orders these, or only an order that cannot be asked for any more: they can run between the tests.
        SortedSet<Task> loose = new TreeSet<>(scheduled);
        loose.removeIf(task -> walk.contains(task) || task instanceof EngineTask
                || scheduled.containsAll(tests) && closure(List.of(task), direct).containsAll(tests));

        SortedMap<String, String> sources = coveredSources();
        List<FileCollection> compilers = new ArrayList<>();
        SortedMap<String, FileCollection> readers = new TreeMap<>();
        SortedMap<String, List<String>> looseOutputs = new TreeMap<>();
        for (Collection<Task> tasks : List.of(walk, loose)) {
            for (Task task : tasks) {
                if (isCompiler(task)) {
                    compilers.add(task.getInputs().getFiles());
                } else {
                    readers.put(task.getPath(), task.getInputs().getFiles());
                }
            }
        }
        loose.forEach(task -> looseOutputs.put(task.getPath(), TaskOutputs.of(task)));

        SortedMap<String, String> notFollowed = new TreeMap<>();
        List<FileCollection> processorPaths = new ArrayList<>();
        Set<String> declaredProcessors = new TreeSet<>();
        for (Task task : walk) {
            FileCollection processors = processorPath(task);
            if (processors != null) {
                processorPaths.add(processors);
                // Without an answer from before, the files on the path count as undeclared.
                Set<Task> builders = processorBuilders.getOrDefault(task, Set.of());
                builders.forEach(builder -> declaredProcessors.addAll(TaskOutputs.of(builder)));
                closure(builders, direct).forEach(needed -> notFollowed.putIfAbsent(needed.getProject().getPath(),
                        "the annotation processors of " + task.getPath() + " use it"));
            }
        }
        // A resource that a task makes with the code of a project looks the same to the graph, whatever is in it.
        Set<File> outputs = new HashSet<>(own.outputDirs(own.mainClassesDirs()).keySet());
        covered.values().forEach(layout -> outputs.addAll(layout.outputDirs(layout.mainClassesDirs()).keySet()));
        for (Task task : walk) {
            if (!(task instanceof AbstractCompile) && !tests.contains(task) && TaskOutputs.mayBeIn(task, outputs)) {
                closure(List.of(task), direct).stream().filter(needed -> !needed.getProject().equals(task.getProject()))
                        .forEach(needed -> notFollowed.putIfAbsent(needed.getProject().getPath(),
                                task.getPath() + " needs it and writes classes or resources"));
            }
        }
        notFollowed.keySet().retainAll(sources.values());

        Set<String> built = new TreeSet<>();
        project.getRootProject().getAllprojects().forEach(other -> built.add(
                other.getLayout().getBuildDirectory().get().getAsFile().getAbsolutePath()));
        scheduled.forEach(task -> built.addAll(TaskOutputs.of(task)));
        walk.forEach(task -> built.addAll(TaskOutputs.of(task)));
        built.remove(CurrentBuild.UNKNOWN);
        return new OtherProjects(notCovered, sources, notFollowed, unrelated(walk, loose),
                project.files(compilers), readers, looseOutputs, project.files(processorPaths), declaredProcessors,
                built);
    }

    /**
     * Source directories that no task of the walk belongs to. A loose task can run before a test and leave something
     * that the test finds, so its project is not unrelated.
     */
    private Set<String> unrelated(Set<Task> walk, Set<Task> loose) {
        // By path: Gradle can hand out more than one object for a project.
        Set<String> related = new HashSet<>();
        Set<String> busy = new HashSet<>();
        walk.forEach(task -> related.add(task.getProject().getPath()));
        loose.forEach(task -> busy.add(task.getProject().getPath()));

        List<SourceSet> unused = new ArrayList<>();
        List<Path> projects = new ArrayList<>();
        for (Project other : project.getRootProject().getAllprojects()) {
            projects.add(other.getProjectDir().toPath());
            if (!related.contains(other.getPath()) && !busy.contains(other.getPath())) {
                SourceLayout.sourceSets(other).forEach(unused::add);
            }
        }
        // The tests of a library, for example.
        for (Project owner : covered.keySet()) {
            for (SourceSet sourceSet : SourceLayout.sourceSets(owner)) {
                if (!busy.contains(owner.getPath()) && walk.stream().noneMatch(
                        task -> task.getProject().equals(owner) && builds(task, sourceSet))) {
                    unused.add(sourceSet);
                }
            }
        }
        List<Path> builds = project.getGradle().getIncludedBuilds().stream()
                .map(build -> build.getProjectDir().toPath()).toList();
        projects.addAll(builds);
        Set<String> result = new TreeSet<>();
        for (File directory : SourceLayout.sourceDirs(unused)) {
            Path path = directory.toPath();
            // Build logic, or the whole directory of a project: it has more than the sources of this source set.
            if (projects.stream().noneMatch(other -> other.startsWith(path))
                    && builds.stream().noneMatch(path::startsWith)) {
                result.add(directory.getAbsolutePath());
            }
        }
        return result;
    }

    private static boolean builds(Task task, SourceSet sourceSet) {
        return List.of(sourceSet.getClassesTaskName(), sourceSet.getProcessResourcesTaskName(),
                sourceSet.getJarTaskName()).contains(task.getName())
                || TaskOutputs.areIn(task, sourceSet.getOutput().getClassesDirs().getFiles());
    }

    // By name for Kotlin: the plugin must work without the Kotlin plugin on its class path.
    private static boolean isCompiler(Task task) {
        return task instanceof AbstractCompile
                || task.getClass().getName().startsWith("org.jetbrains.kotlin.gradle.tasks.");
    }

    private static FileCollection processorPath(Task task) {
        CompileOptions options = task instanceof JavaCompile java ? java.getOptions()
                : task instanceof GroovyCompile groovy ? groovy.getOptions() : null;
        return options == null ? null : options.getAnnotationProcessorPath();
    }

    /** Only while the task graph is put together: later, Gradle cannot look up a task of another project by path. */
    private Set<Task> dependencies(Task task) {
        Set<Task> result = dependencies.get(task);
        if (result == null) {
            result = new HashSet<>(task.getTaskDependencies().getDependencies(task));
            dependencies.put(task, result);
        }
        return result;
    }

    /** Stays in this build: Gradle does not let it ask for the dependencies of a task of another one. */
    private SortedSet<Task> closure(Collection<? extends Task> roots, Function<Task, Set<Task>> next) {
        SortedSet<Task> result = new TreeSet<>();
        Deque<Task> open = new ArrayDeque<>(roots);
        while (!open.isEmpty()) {
            Task task = open.remove();
            if (task.getProject().getGradle() == project.getGradle() && result.add(task)) {
                open.addAll(next.apply(task));
            }
        }
        return result;
    }

    private static Set<Task> builders(FileCollection files, Task user) {
        return new HashSet<>(files.getBuildDependencies().getDependencies(user));
    }
}
