package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.OtherProjects;
import com.triumphinteractive.testgate.gradle.internal.Place;
import com.triumphinteractive.testgate.gradle.internal.SourceLayout;
import com.triumphinteractive.testgate.gradle.internal.TaskInputs;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.gradle.api.Action;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.execution.TaskExecutionGraph;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.compile.AbstractCompile;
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

    private static final Found NOTHING = new Found(List.of(), Set.of(), Set.of(), List.of(), Set.of(), Map.of(),
            Map.of(), Map.of());

    /** They run in every complete build and read what other projects build. No test finds what becomes of it. */
    private static final List<String> ENDS_OF_A_BUILD = List.of(
            "org.gradle.api.tasks.application.CreateStartScripts",
            "org.springframework.boot.gradle.plugin.ResolveMainClassName",
            "org.grails.gradle.plugin.run.FindMainClassTask");

    /**
     * The index has the names of the tags, for the compiler and for the jar. Only the page compiler reads the
     * scaffolded views. For a page linked to a GSP file the file decides, as for every other such page.
     */
    private static final List<String> GRAILS_GENERATORS = List.of(
            "org.grails.gradle.plugin.views.gsp.GenerateTagLibraryIndexTask",
            "org.grails.gradle.plugin.scaffolding.GenerateScaffoldedViewsTask");

    private static final List<String> KNOWN_TYPES = List.of("org.gradle.", "org.springframework.boot.gradle.",
            "org.grails.", "org.jetbrains.kotlin.");

    private final Project project;
    private final SourceLayout own;
    private final Supplier<List<Test>> testTasks;
    private final Supplier<Boolean> grails;
    private final boolean isolated;
    private final Map<Task, Set<Task>> dependencies = new HashMap<>();
    private final SortedMap<Project, SourceLayout> covered = new TreeMap<>();
    /** What the tests and the gate need, filled by the search. */
    private final Set<Task> needed = new HashSet<>();
    private final Map<Task, Set<Task>> processorBuilders = new HashMap<>();
    private String problem;
    private boolean ready;
    private boolean searching;
    private Found found;
    private OtherProjects others;
    private Provider<CurrentBuild> current;
    private final SortedMap<String, TaskInputs> inputs = new TreeMap<>();
    private final List<TaskProvider<TestGateReadInputs>> lookers = new ArrayList<>();

    /**
     * What the gate takes from the covered projects.
     *
     * @param classesDirs    class directories, with the tasks that build them
     * @param producers      tasks that build them for the class paths, which need these tasks anyway
     * @param directoryNames class and resource directories, with their names on a class path
     * @param jars           jar to the directories that it is built from
     * @param jarNames       the same jars with their names on a class path
     */
    record Found(
            List<Object> classesDirs,
            Set<File> sourceDirs,
            Set<File> resourceDirs,
            List<File> grailsAppDirs,
            Set<Task> producers,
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

    /**
     * Gives every other project a task that looks at the inputs of its tasks for the plan.
     *
     * @param action what the plan waits for, too
     */
    void registerLookers(Provider<CurrentBuild> current, Action<Task> action) {
        this.current = current;
        if (isolated) {
            return;
        }
        project.getGradle().projectsEvaluated(gradle -> {
            // Too late for the plan with configure on demand, which knows nothing about the other projects then.
            if (gradle.getStartParameter().isConfigureOnDemand()) {
                return;
            }
            for (Project other : project.getRootProject().getAllprojects()) {
                String path = other.getPath();
                if (!path.equals(project.getPath())) {
                    // More than one project can have a gate, and a task name cannot have a colon.
                    lookers.add(other.getTasks().register("testGateReadInputs-" + URLEncoder.encode(
                            project.getPath().substring(1), StandardCharsets.UTF_8), TestGateReadInputs.class, task -> {
                                task.getTaskInputs().set(project.provider(() -> inputs(path)));
                                task.getCurrentBuild().set(current);
                                task.usesService(current);
                                action.execute(task);
                            }));
                }
            }
        });
    }

    List<TaskProvider<TestGateReadInputs>> lookers() {
        return lookers;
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
            others = new OtherProjects(null);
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
                others = new OtherProjects(coveredSources(), notFollowed, Map.of(), Map.of(), Set.of(), List.of(),
                        List.of());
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

    /** Projects with a source directory that another one has too: it is not known whose reasons count there. */
    private SortedMap<String, String> sharedSources() {
        SortedMap<String, Set<Place>> places = new TreeMap<>();
        places.put(project.getPath(), places(own.mainSourceDirs()));
        places.get(project.getPath()).addAll(places(own.testSourceDirs()));
        covered.forEach((owner, layout) -> places.put(owner.getPath(), places(layout.mainSourceDirs())));
        SortedMap<String, String> result = new TreeMap<>();
        places.forEach((owner, directories) -> places.forEach((other, others) -> {
            if (!other.equals(owner)) {
                directories.stream().filter(directory -> others.stream().anyMatch(directory::overlaps)).findFirst()
                        .ifPresent(shared -> result.putIfAbsent(owner, "it shares sources with " + other));
            }
        }));
        return result;
    }

    private static Set<Place> places(Collection<File> directories) {
        try {
            Set<Place> result = new HashSet<>();
            for (File directory : directories) {
                result.add(Place.of(directory.toPath()));
            }
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static OtherProjects unknown(String reason) {
        return new OtherProjects(reason);
    }

    private String describe(RuntimeException e) {
        project.getLogger().info("The test gate cannot tell what {} uses of other projects", project, e);
        return "Gradle does not say what the tests use of them (" + e + ")";
    }

    /** What the plan has to know. Ask after {@link #close}. */
    OtherProjects others() {
        return others;
    }

    /** What the tasks of a project have to tell the plan, or {@code null}. Ask after {@link #close}. */
    TaskInputs inputs(String path) {
        return inputs.get(path);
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
                        sourceSet.getOutput().getClassesDirs().getFiles())) {
                    supplied.computeIfAbsent(owner, key -> new HashSet<>()).add(sourceSet.getName());
                }
            }
        }
        Set<Task> producers = new HashSet<>();
        supplied.forEach((owner, names) -> {
            SourceLayout layout = new SourceLayout(owner, names, () -> List.of(), grails);
            covered.put(owner, layout);
            // The class paths need these tasks anyway. Another one could come after a test, and that would be a circle.
            producers.addAll(builders(owner.files(layout.mainClassesDirs()), null));
            suppliers.stream().filter(task -> task.getProject().equals(owner)
                    && layout.mainSourceSets().stream().anyMatch(sourceSet -> builds(task, sourceSet)))
                    .forEach(producers::add);
        });
        remember(tests, producers);

        List<Object> classesDirs = new ArrayList<>();
        Set<File> sourceDirs = new TreeSet<>();
        Set<File> resourceDirs = new TreeSet<>();
        List<File> grailsAppDirs = new ArrayList<>();
        Map<File, String> directoryNames = new HashMap<>();
        Map<File, List<File>> jars = new HashMap<>();
        Map<File, String> jarNames = new HashMap<>();
        covered.forEach((owner, layout) -> {
            String prefix = owner.getPath() + "/";
            classesDirs.addAll(layout.mainClassesDirs());
            sourceDirs.addAll(layout.mainSourceDirs());
            resourceDirs.addAll(layout.mainResourceDirs());
            grailsAppDirs.add(owner.file("grails-app"));
            layout.outputDirs(layout.mainClassesDirs()).forEach(
                    (directory, name) -> directoryNames.putIfAbsent(directory, prefix + name));
            // Only a jar that the class paths need anyway: asking the project for its jar task would create one.
            layout.jars(name -> suppliers.stream().filter(task -> task.getProject().equals(owner)
                    && task.getName().equals(name)).findFirst().orElse(null), true).forEach((jar, builtFrom) -> {
                        jars.put(jar, builtFrom);
                        jarNames.put(jar, prefix + jar.getName());
                    });
        });
        return new Found(classesDirs, sourceDirs, resourceDirs, grailsAppDirs, producers, directoryNames, jars,
                jarNames);
    }

    /** Everything that the tests and the gate need, as it is known before the task graph is ready. */
    private void remember(List<Test> tests, Set<Task> producers) {
        List<Task> roots = new ArrayList<>(tests);
        roots.addAll(own.classesTasks());
        roots.addAll(producers);
        needed.addAll(closure(roots, task -> {
            Set<Task> result = new HashSet<>(dependencies(task));
            result.removeIf(DependencyProjects::isOfGate);
            return result;
        }));
        for (Task task : needed) {
            FileCollection processors = TaskInputs.processorPath(task);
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
        walk.removeIf(DependencyProjects::isOfGate);
        Set<File> classes = new HashSet<>(project.files(own.mainClassesDirs()).getFiles());
        own.sourceSetsWithTests().forEach(set -> classes.addAll(set.getOutput().getClassesDirs().getFiles()));
        covered.forEach((owner, layout) -> classes.addAll(owner.files(layout.mainClassesDirs()).getFiles()));
        Set<File> outputs = new HashSet<>(own.outputDirs(own.mainClassesDirs()).keySet());
        covered.values().forEach(layout -> outputs.addAll(layout.outputDirs(layout.mainClassesDirs()).keySet()));
        Predicate<Task> mayWrite = TaskOutputs.mayBeIn(outputs);
        // Nobody orders these, or only an order that cannot be asked for any more: they can run between the tests.
        SortedSet<Task> loose = new TreeSet<>(scheduled);
        loose.removeIf(task -> walk.contains(task) || isOfGate(task) || !task.getEnabled() && !mayWrite.test(task)
                || scheduled.containsAll(tests) && closure(List.of(task), direct).containsAll(tests));

        SortedMap<String, String> sources = coveredSources();
        Set<Task> before = new TreeSet<>(walk);
        before.addAll(loose);

        SortedMap<String, String> notFollowed = sharedSources();
        Set<String> declaredProcessors = new TreeSet<>();
        for (Task task : walk) {
            if (TaskInputs.processorPath(task) != null) {
                // Without an answer from before, the files on the path count as undeclared.
                Set<Task> builders = processorBuilders.getOrDefault(task, Set.of());
                builders.forEach(builder -> declaredProcessors.addAll(TaskOutputs.of(builder)));
                closure(builders, direct).forEach(needed -> notFollowed.putIfAbsent(needed.getProject().getPath(),
                        "the annotation processors of " + task.getPath() + " use it"));
            }
        }
        // A resource that a task makes with the code of a project looks the same to the graph, whatever is in it.
        for (Task task : before) {
            if (!(task instanceof AbstractCompile && compilesInto(task, classes))
                    && !tests.contains(task) && mayWrite.test(task)) {
                closure(List.of(task), direct).forEach(needed -> {
                    if (!needed.getProject().equals(task.getProject())) {
                        notFollowed.putIfAbsent(needed.getProject().getPath(),
                                task.getPath() + " needs it and writes classes or resources");
                    }
                });
            }
        }
        notFollowed.keySet().retainAll(sources.values());

        Set<Task> earlier = closure(scheduled.stream().filter(
                task -> task instanceof TestGatePlan && task.getProject().equals(project)).toList(), direct);
        Map<String, Set<Task>> writers = new HashMap<>();
        SortedMap<String, String> built = new TreeMap<>();
        Set<String> code = new TreeSet<>();
        project.getRootProject().getAllprojects().forEach(other -> built.put(
                other.getLayout().getBuildDirectory().get().getAsFile().getAbsolutePath(), other.getPath()));
        for (Task task : before) {
            Path directory = task.getProject().getLayout().getBuildDirectory().get().getAsFile().toPath();
            // A generator of a library can run its own code from a second jar.
            boolean archive = task instanceof AbstractArchiveTask && covered.containsKey(task.getProject());
            for (String output : TaskOutputs.of(task)) {
                if (task.getEnabled() && scheduled.contains(task) && earlier.contains(task)
                        && !output.equals(CurrentBuild.UNKNOWN)) {
                    writers.computeIfAbsent(output, key -> new HashSet<>()).add(task);
                }
                if (archive || !Path.of(output).startsWith(directory)) {
                    built.putIfAbsent(output, task.getProject().getPath());
                }
                if (archive) {
                    code.add(output);
                }
            }
        }
        built.remove(CurrentBuild.UNKNOWN);
        covered.forEach((owner, layout) -> {
            Set<File> files = new TreeSet<>(owner.files(layout.mainClassesDirs()).getFiles());
            found.jars().keySet().stream().filter(jar -> found.jarNames().get(jar).startsWith(owner.getPath() + "/"))
                    .forEach(files::add);
            files.forEach(file -> {
                built.put(file.getAbsolutePath(), owner.getPath());
                code.add(file.getAbsolutePath());
            });
        });

        Map<String, String> unrelated = unrelated(walk, loose);
        Set<String> directories = new TreeSet<>(sources.keySet());
        directories.addAll(unrelated.keySet());
        Set<String> ends = new TreeSet<>();
        Set<Task> compilers = new TreeSet<>();
        for (Task task : loose) {
            if (task instanceof AbstractCompile && task.getEnabled() && sourceSetOf(task) != null) {
                compilers.add(task);
                ends.add(task.getPath());
            } else if (endOfBuild(task)) {
                ends.add(task.getPath());
            }
        }
        List<OtherProjects.Output> checked = new ArrayList<>();
        for (Task compiler : compilers) {
            for (String output : TaskOutputs.of(compiler)) {
                directories.add(output);
                checked.add(new OtherProjects.Output(compiler.getPath(), output, false, ends, Set.of()));
            }
        }
        Set<Task> replacements = new HashSet<>();
        for (Task task : new TreeSet<>(scheduled)) {
            if (!task.getEnabled() && !isOfGate(task)
                    && (!before.contains(task) || !task.getInputs().getHasInputs())) {
                for (String output : TaskOutputs.of(task)) {
                    Set<Task> active = writers.getOrDefault(output, Set.of());
                    // A library can disable bootJar and give jar the same name. The plan waits for that jar.
                    if (found.jars().containsKey(new File(output))
                            && active.stream().anyMatch(writer -> writer instanceof AbstractArchiveTask)) {
                        continue;
                    }
                    replacements.addAll(active);
                    directories.add(output);
                    checked.add(new OtherProjects.Output(task.getPath(), output, true, ends,
                            afterWriter(active, before, direct)));
                }
            }
        }
        directories.remove(CurrentBuild.UNKNOWN);
        List<OtherProjects.Reader> readers = new ArrayList<>();
        for (Task task : before) {
            if (!task.getInputs().getHasInputs() && !replacements.contains(task)) {
                continue;
            }
            String owner = task.getProject().getPath();
            boolean archive = task instanceof AbstractArchiveTask && isKnownType(task);
            // Before the plan, a task that makes a resource can read what these make.
            boolean harmless = !earlier.contains(task) && endOfBuild(task);
            boolean compiler = compilesInto(task, classes) || isOneOf(GRAILS_GENERATORS, task);
            boolean user = !compiler && !tests.contains(task) && !harmless;
            boolean processors = walk.contains(task) && TaskInputs.processorPath(task) != null;
            TaskInputs looker = inputs.computeIfAbsent(owner,
                    key -> new TaskInputs(directories, built.keySet(), declaredProcessors));
            boolean disabled = !task.getEnabled() && !tests.contains(task);
            boolean groovy = task instanceof GroovyCompile && sourceSetOf(task) != null;
            if (earlier.contains(task) && !task.getState().getExecuted()) {
                looker.observe(task, user, processors, groovy, current);
            } else if (!disabled && (tests.contains(task) || isKnownType(task))) {
                looker.keep(task, user, processors, groovy);
            }
            readers.add(new OtherProjects.Reader(task.getPath(), owner, compiler, user, user && !archive,
                    disabled ? TaskOutputs.of(task) : null));
        }
        return new OtherProjects(sources, notFollowed, unrelated, built, code, readers, checked);
    }

    /** Neither the engine nor what looks for the plan leaves something that a test finds. */
    private static boolean isOfGate(Task task) {
        return task instanceof EngineTask || task instanceof TestGateReadInputs;
    }

    /**
     * Source directories that no task of the walk belongs to. A loose task can run before a test and leave something
     * that the test finds, so its project is not unrelated.
     *
     * @return each with the path of its project
     */
    private Map<String, String> unrelated(Set<Task> walk, Set<Task> loose) {
        // By path: Gradle can hand out more than one object for a project.
        Set<String> related = new HashSet<>();
        Set<String> busy = new HashSet<>();
        walk.forEach(task -> related.add(task.getProject().getPath()));
        loose.forEach(task -> busy.add(task.getProject().getPath()));

        Map<Project, List<SourceSet>> unused = new HashMap<>();
        List<Path> projects = new ArrayList<>();
        for (Project other : project.getRootProject().getAllprojects()) {
            projects.add(other.getProjectDir().toPath());
            if (!related.contains(other.getPath()) && !busy.contains(other.getPath())) {
                SourceLayout.sourceSets(other).forEach(
                        sourceSet -> unused.computeIfAbsent(other, key -> new ArrayList<>()).add(sourceSet));
            }
        }
        // The tests of a library, for example.
        for (Project owner : covered.keySet()) {
            for (SourceSet sourceSet : SourceLayout.sourceSets(owner)) {
                if (!busy.contains(owner.getPath()) && walk.stream().noneMatch(
                        task -> task.getProject().equals(owner) && builds(task, sourceSet))) {
                    unused.computeIfAbsent(owner, key -> new ArrayList<>()).add(sourceSet);
                }
            }
        }
        List<Path> builds = project.getGradle().getIncludedBuilds().stream()
                .map(build -> build.getProjectDir().toPath()).toList();
        projects.addAll(builds);
        Map<String, String> result = new TreeMap<>();
        unused.forEach((owner, sourceSets) -> SourceLayout.sourceDirs(sourceSets).forEach(directory -> {
            Path path = directory.toPath();
            // Build logic, or the whole directory of a project: it has more than the sources of this source set.
            if (projects.stream().noneMatch(other -> other.startsWith(path))
                    && builds.stream().noneMatch(path::startsWith)) {
                result.put(directory.getAbsolutePath(), owner.getPath());
            }
        }));
        return result;
    }

    private static SourceSet sourceSetOf(Task task) {
        for (SourceSet sourceSet : SourceLayout.sourceSets(task.getProject())) {
            if ((task instanceof JavaCompile && sourceSet.getCompileJavaTaskName().equals(task.getName())
                    || task instanceof GroovyCompile && sourceSet.getCompileTaskName("groovy").equals(task.getName()))
                    && compilesInto(task, sourceSet.getOutput().getClassesDirs().getFiles())) {
                return sourceSet;
            }
        }
        return null;
    }

    private static boolean builds(Task task, SourceSet sourceSet) {
        return List.of(sourceSet.getClassesTaskName(), sourceSet.getProcessResourcesTaskName(),
                sourceSet.getJarTaskName()).contains(task.getName())
                || TaskOutputs.areIn(sourceSet.getOutput().getClassesDirs().getFiles()).test(task);
    }

    private static boolean compilesInto(Task task, Set<File> classes) {
        if (task instanceof AbstractCompile compiler) {
            File destination = compiler.getDestinationDirectory().getAsFile().getOrNull();
            return destination != null && classes.contains(destination);
        }
        return task.getClass().getName().startsWith("org.jetbrains.kotlin.gradle.tasks.")
                && TaskOutputs.of(task).stream().map(File::new).anyMatch(classes::contains);
    }

    /** Only a dependency puts the writer before the reader for certain. The plan waits for the writers too. */
    private Set<String> afterWriter(Set<Task> writers, Set<Task> before, Function<Task, Set<Task>> direct) {
        if (writers.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new TreeSet<>();
        for (Task reader : before) {
            if (!Collections.disjoint(closure(direct.apply(reader), direct), writers)) {
                result.add(reader.getPath());
            }
        }
        return result;
    }

    private static boolean endOfBuild(Task task) {
        return (task instanceof AbstractArchiveTask || task instanceof Test) && isKnownType(task)
                || isOneOf(ENDS_OF_A_BUILD, task);
    }

    /**
     * The inputs of a task that can run after the plan have to be stored with another task. An input that refers to its
     * own task, as a type of the user or of any plugin can have it, would make the configuration cache fail the build.
     */
    private static boolean isKnownType(Task task) {
        return isOneOf(KNOWN_TYPES, task);
    }

    private static boolean isOneOf(List<String> types, Task task) {
        String type = task.getClass().getName();
        return types.stream().anyMatch(type::startsWith);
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
