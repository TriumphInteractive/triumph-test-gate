package com.triumphinteractive.testgate.gradle;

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
import java.util.function.Supplier;
import org.gradle.api.Project;
import org.gradle.api.Task;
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
 * <p>It asks the test tasks and everything before them for their dependencies. Gradle answers that only while it puts
 * the task graph together, and never with isolated projects.
 */
final class DependencyProjects {

    private static final Found NOTHING = new Found(List.of(), Set.of(), Set.of(), List.of(), List.of(), Map.of(),
            Map.of(), Map.of(), List.of(), Set.of(), List.of());

    private final Project project;
    private final SourceLayout own;
    private final Supplier<List<Test>> testTasks;
    private final Supplier<Boolean> grails;
    private final boolean isolated;
    private final Map<Task, Set<Task>> dependencies = new HashMap<>();
    private boolean ready;
    private boolean searching;
    private Found found;

    /**
     * What the gate takes from the covered projects, and what it can leave out.
     *
     * @param classesDirs    class directories, with the tasks that build them
     * @param classesTasks   tasks after which the classes are complete
     * @param directoryNames class and resource directories, with their names on a class path
     * @param jars           jar to the directories that it is built from
     * @param jarNames       the same jars with their names on a class path
     * @param notCovered     projects on a class path that stay unknown, each with the reason
     * @param unrelated      directories that no participating test task has to do with
     * @param laterInputs    of the test tasks and of the tasks that may run after the plan
     */
    record Found(
            List<Object> classesDirs,
            Set<File> sourceDirs,
            Set<File> resourceDirs,
            List<File> grailsAppDirs,
            List<Task> classesTasks,
            Map<File, String> directoryNames,
            Map<File, List<File>> jars,
            Map<File, String> jarNames,
            List<String> notCovered,
            Set<File> unrelated,
            List<FileCollection> laterInputs) {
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
            } finally {
                searching = false;
                dependencies.clear();
            }
        }
        return found == null ? NOTHING : found;
    }

    /** Projects whose changes run everything although the test tasks may use them, each with the reason. */
    List<String> notCovered() {
        Found result = get();
        // The plan has a message of its own for isolated projects.
        if (result == NOTHING && !isolated && project.getRootProject().getAllprojects().size() > 1) {
            return List.of("other projects (Gradle configures on demand, so their tasks are known too late)");
        }
        return result.notCovered();
    }

    /** The task graph is ready. */
    void close() {
        ready = false;
    }

    private Found search() {
        List<Test> tests = testTasks.get();
        SortedSet<Task> walk = upstream(tests);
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
        SortedMap<Project, SourceLayout> covered = new TreeMap<>();
        supplied.forEach((owner, names) -> covered.put(owner, new SourceLayout(owner, names, () -> List.of(), grails)));
        Map<Project, String> obstacles = obstacles(walk, tests, covered.values());
        List<String> notCovered = new ArrayList<>();
        for (Project owner : supplied.keySet()) {
            if (obstacles.containsKey(owner)) {
                covered.remove(owner);
                notCovered.add(owner.getPath() + " (" + obstacles.get(owner) + ")");
            }
        }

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
            layout.jars(true).forEach((jar, builtFrom) -> {
                jars.put(jar, builtFrom);
                jarNames.put(jar, prefix + jar.getName());
            });
        });
        SortedSet<Task> later = new TreeSet<>(walk);
        later.removeAll(upstream(suppliers));
        return new Found(classesDirs, sourceDirs, resourceDirs, grailsAppDirs, classesTasks, directoryNames, jars,
                jarNames, notCovered, unrelated(walk, covered),
                later.stream().map(task -> task.getInputs().getFiles()).toList());
    }

    /**
     * Projects whose code changes more than the classes that the graph compares: a resource that a task or an
     * annotation processor makes with it looks the same to the graph, whatever is in it.
     */
    private Map<Project, String> obstacles(Set<Task> walk, List<Test> tests, Collection<SourceLayout> supplied) {
        Set<File> outputs = new HashSet<>(own.outputDirs(own.mainClassesDirs()).keySet());
        supplied.forEach(layout -> outputs.addAll(layout.outputDirs(layout.mainClassesDirs()).keySet()));
        SortedMap<Project, String> result = new TreeMap<>();
        for (Task task : walk) {
            CompileOptions options = task instanceof JavaCompile java ? java.getOptions()
                    : task instanceof GroovyCompile groovy ? groovy.getOptions() : null;
            if (options != null && options.getAnnotationProcessorPath() != null) {
                for (Task builder : builders(options.getAnnotationProcessorPath(), task)) {
                    result.putIfAbsent(builder.getProject(), "on the annotation processor path of " + task.getPath());
                }
            }
            if (!(task instanceof AbstractCompile) && !tests.contains(task) && TaskOutputs.mayBeIn(task, outputs)) {
                for (Task needed : upstream(Set.of(task))) {
                    if (!needed.getProject().equals(task.getProject())) {
                        result.putIfAbsent(needed.getProject(), task.getPath()
                                + " needs it and writes classes or resources");
                    }
                }
            }
        }
        return result;
    }

    private Set<File> unrelated(Set<Task> walk, Map<Project, SourceLayout> covered) {
        // By path: Gradle can hand out more than one object for a project.
        SortedMap<String, Path> related = new TreeMap<>();
        walk.forEach(task -> related.put(task.getProject().getPath(), task.getProject().getProjectDir().toPath()));
        related.put(project.getPath(), project.getProjectDir().toPath());
        related.put(project.getRootProject().getPath(), project.getRootProject().getProjectDir().toPath());
        List<Path> used = new ArrayList<>(related.values());
        project.getGradle().getIncludedBuilds().forEach(build -> used.add(build.getProjectDir().toPath()));
        Set<File> known = new HashSet<>(own.testSourceDirs());
        known.addAll(own.testResourceDirs());
        List<SourceLayout> layouts = new ArrayList<>(covered.values());
        layouts.add(own);
        for (SourceLayout layout : layouts) {
            known.addAll(layout.mainSourceDirs());
            known.addAll(layout.mainResourceDirs());
        }

        Set<File> result = new TreeSet<>();
        for (Project other : project.getRootProject().getAllprojects()) {
            if (!related.containsKey(other.getPath())) {
                result.add(other.getProjectDir());
            }
        }
        // The tests of a library, for example. If one of its tasks is in the walk, something uses it.
        for (Project owner : covered.keySet()) {
            for (SourceSet sourceSet : SourceLayout.sourceSets(owner)) {
                if (walk.stream().noneMatch(task -> task.getProject().equals(owner) && builds(task, sourceSet))) {
                    result.addAll(sourceSet.getAllSource().getSrcDirs());
                }
            }
        }
        result.removeIf(directory -> {
            Path path = directory.toPath();
            return used.stream().anyMatch(other -> other.startsWith(path)) || known.stream().map(File::toPath)
                    .anyMatch(other -> other.startsWith(path) || path.startsWith(other));
        });
        return result;
    }

    private static boolean builds(Task task, SourceSet sourceSet) {
        return List.of(sourceSet.getClassesTaskName(), sourceSet.getProcessResourcesTaskName(),
                sourceSet.getJarTaskName()).contains(task.getName())
                || TaskOutputs.areIn(task, sourceSet.getOutput().getClassesDirs().getFiles());
    }

    /** The given tasks and everything that they depend on in this build. The tasks of the gate take no part. */
    private SortedSet<Task> upstream(Collection<? extends Task> roots) {
        SortedSet<Task> result = new TreeSet<>();
        Deque<Task> open = new ArrayDeque<>(roots);
        while (!open.isEmpty()) {
            Task task = open.remove();
            if (task instanceof EngineTask || task.getProject().getGradle() != project.getGradle()
                    || !result.add(task)) {
                continue;
            }
            Set<Task> direct = dependencies.get(task);
            if (direct == null) {
                direct = new HashSet<>(task.getTaskDependencies().getDependencies(task));
                dependencies.put(task, direct);
            }
            open.addAll(direct);
        }
        return result;
    }

    private static Set<Task> builders(FileCollection files, Task user) {
        return new HashSet<>(files.getBuildDependencies().getDependencies(user));
    }
}
