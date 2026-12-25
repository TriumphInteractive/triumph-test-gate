package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.GateFiles;
import com.triumphinteractive.testgate.gradle.internal.GatedTest;
import com.triumphinteractive.testgate.gradle.internal.OwnFiles;
import com.triumphinteractive.testgate.gradle.internal.PluginInfo;
import com.triumphinteractive.testgate.gradle.internal.RecordedTest;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.SourceLayout;
import com.triumphinteractive.testgate.gradle.internal.TestSetup;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.function.Function;
import javax.inject.Inject;
import org.gradle.TaskExecutionRequest;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.JavaVersion;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.attributes.Usage;
import org.gradle.api.configuration.BuildFeatures;
import org.gradle.api.execution.TaskExecutionGraph;
import org.gradle.api.file.Directory;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.compile.GroovyCompile;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.build.event.BuildEventsListenerRegistry;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.jvm.toolchain.JavaToolchainService;

/** Adds the {@code testGate} extension and its tasks, and wires them to the {@code Test} tasks of the project. */
public abstract class TestGatePlugin implements Plugin<Project> {

    private static final String GROUP = "test gate";

    private final PluginInfo info = PluginInfo.load();

    @Inject
    protected abstract JavaToolchainService getToolchains();

    @Inject
    protected abstract BuildFeatures getFeatures();

    @Inject
    protected abstract BuildEventsListenerRegistry getListeners();

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("jvm-toolchains");
        TestGateExtension extension = project.getExtensions().create("testGate", TestGateExtension.class);
        setConventions(project, extension);
        FileCollection tools = toolsClasspath(project, extension);
        FileCollection runtime = runtimeClasspath(project);
        new Wiring(project, extension, tools, runtime, getToolchains(), getFeatures(), getListeners(), info)
                .register();
    }

    private static void setConventions(Project project, TestGateExtension extension) {
        Directory directory = project.getLayout().getProjectDirectory();
        // An edit of the build script is a change that runs everything, so the mode can come from outside.
        extension.getMode().convention(
                project.getProviders().gradleProperty(TestGatePlan.MODE_PROPERTY).orElse("authoritative"));
        extension.getBaseRef().convention("origin/main");
        extension.getTestTasks().convention(project.provider(
                () -> project.getTasks().withType(Test.class).getNames()));

        BaselineSpec baseline = extension.getBaseline();
        baseline.getCoverageFile().convention(directory.file(".test-gate/baseline/coverage.json"));
        baseline.getGraphFile().convention(directory.file(".test-gate/baseline/graph.json"));
        baseline.getReceiptFile().convention(directory.file(".test-gate/baseline/receipt.json"));
        baseline.getRequireSealed().convention(true);

        AlwaysFullRunSpec alwaysFullRun = extension.getPolicy().getAlwaysFullRun();
        alwaysFullRun.getEscalateOnBootSetTouch().convention(true);
        alwaysFullRun.getEnforceAppendOnlyTestEdits().convention(true);

        ShadowSpec shadow = extension.getShadow();
        shadow.getKillSwitchFile().convention(directory.file(".test-gate/killswitch.json"));
        shadow.getAuditLogFile().convention(shadow.getKillSwitchFile().map(file -> directory.file(
                file.getAsFile().getPath().replaceFirst("\\.json$", "") + "-audit.log")));
        shadow.getTripOnMissedFailure().convention(true);
    }

    private FileCollection toolsClasspath(Project project, TestGateExtension extension) {
        return isolated(project, "testGateTools", "The engine of the test gate, with its adapters.", true,
                extension.getAdapters().map(adapters -> {
                    List<String> modules = new ArrayList<>(List.of("test-gate-core"));
                    for (String adapter : new TreeSet<>(adapters)) {
                        modules.add("test-gate-" + adapter);
                    }
                    return modules;
                }));
    }

    // One module without its dependencies: the recorder must not put a library on a test class path. The adapters belong
    // to the engine.
    private FileCollection runtimeClasspath(Project project) {
        return isolated(project, "testGateRuntime", "The recorder that the test gate adds to test JVMs.", false,
                project.provider(() -> List.of("test-gate-runtime")));
    }

    /**
     * The named configuration declares the modules. A detached one resolves them, out of reach of plugins that align
     * versions in all configurations of a project: they would replace the engine's own libraries.
     */
    private FileCollection isolated(Project project, String name, String description, boolean transitive,
            Provider<List<String>> modules) {
        DependencyHandler dependencies = project.getDependencies();
        Provider<List<Dependency>> defaults = modules.map(
                names -> names.stream().map(module -> dependencies.create(info.module(module))).toList());
        Configuration declared = project.getConfigurations().create(name, configuration -> {
            configuration.setDescription(description);
            configuration.setCanBeConsumed(false);
            configuration.setCanBeResolved(true);
            configuration.setTransitive(transitive);
            useRuntimeVariant(project, configuration);
            configuration.getDependencies().addAllLater(defaults);
        });
        Configuration resolved = project.getConfigurations().detachedConfiguration();
        resolved.setTransitive(transitive);
        useRuntimeVariant(project, resolved);
        resolved.getDependencies().addAllLater(
                project.provider(() -> declared.getDependencies().stream().map(Dependency::copy).toList()));
        return resolved;
    }

    private static void useRuntimeVariant(Project project, Configuration configuration) {
        configuration.getAttributes().attribute(Usage.USAGE_ATTRIBUTE,
                project.getObjects().named(Usage.class, Usage.JAVA_RUNTIME));
    }

    /** Everything that needs the project. Nothing of it is reachable from a task action. */
    private static final class Wiring {

        private final Project project;
        private final TestGateExtension extension;
        private final FileCollection tools;
        private final FileCollection runtime;
        private final JavaToolchainService toolchains;
        private final BuildFeatures features;
        private final BuildEventsListenerRegistry listeners;
        private final PluginInfo info;
        private final SourceLayout sources;
        private final Provider<Directory> output;
        private final boolean recording;
        private final Provider<GateFiles> allGateFiles;
        private final Provider<CurrentBuild> current;

        private List<Object> gateFiles;
        private TaskProvider<TestGateGraph> graph;
        private TaskProvider<TestGatePlan> plan;
        private TaskProvider<TestGateVerify> verify;
        private TaskProvider<TestGateMergeCoverage> merge;

        Wiring(Project project, TestGateExtension extension, FileCollection tools, FileCollection runtime,
                JavaToolchainService toolchains, BuildFeatures features, BuildEventsListenerRegistry listeners,
                PluginInfo info) {
            this.project = project;
            this.extension = extension;
            this.tools = tools;
            this.runtime = runtime;
            this.toolchains = toolchains;
            this.features = features;
            this.listeners = listeners;
            this.info = info;
            this.sources = new SourceLayout(project, this::testTasks);
            this.output = project.getLayout().getBuildDirectory().dir("test-gate");
            this.recording = flag("testGateCollect");
            this.allGateFiles = GateFiles.of(project.getGradle());
            // The receipt is where testGateVerify writes it, also if a build script moves it.
            this.current = project.getGradle().getSharedServices().registerIfAbsent(
                    "testGateBuild" + project.getPath(), CurrentBuild.class,
                    spec -> spec.getParameters().getReceipt().set(project.provider(this::receiptFile)));
        }

        void register() {
            BaselineSpec baseline = extension.getBaseline();
            ShadowSpec shadow = extension.getShadow();
            PolicySpec policy = extension.getPolicy();

            gateFiles = List.of(baseline.getCoverageFile(), baseline.getGraphFile(),
                    baseline.getReceiptFile(), shadow.getKillSwitchFile(), shadow.getAuditLogFile());
            GateFiles.add(project.getGradle(), gateFiles);

            graph = projectTask("testGateGraph", TestGateGraph.class,
                    "Writes the dependency graph of the compiled project.", task -> {
                        task.getGraphFile().set(file("graph.json"));
                    });
            plan = projectTask("testGatePlan", TestGatePlan.class,
                    "Decides which tests the changes since the baseline need. Without testGateVerify it is a "
                            + "preview that leaves the results of the last run alone.", task -> {
                        task.getRequestedMode().set(project.getProviders().gradleProperty(TestGatePlan.MODE_PROPERTY));
                        task.getPreview().convention(false);
                        task.getMode().set(extension.getMode());
                        task.getForceFull().set(flag("testGateForceFull"));
                        task.getBaseRef().set(extension.getBaseRef());
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getBaselineCoverage().set(baseline.getCoverageFile());
                        task.getBaselineGraph().set(baseline.getGraphFile());
                        task.getBaselineReceipt().set(baseline.getReceiptFile());
                        task.getRequireSealed().set(baseline.getRequireSealed());
                        task.getAlwaysFullRun().set(policy.getAlwaysFullRun().getPaths());
                        task.getDisabledRules().set(policy.getDisabledRules());
                        task.getIgnored().set(policy.getIgnored());
                        task.getEscalateOnBootSetTouch().set(policy.getAlwaysFullRun().getEscalateOnBootSetTouch());
                        task.getEnforceAppendOnlyTestEdits()
                                .set(policy.getAlwaysFullRun().getEnforceAppendOnlyTestEdits());
                        task.getCanaries().set(policy.getCanaries());
                        task.getSourceReadingTests().set(policy.getSourceReadingTests());
                        task.getKillSwitch().set(shadow.getKillSwitchFile());
                        task.getAuditLog().set(shadow.getAuditLogFile());
                        task.getSelectionFile().set(file("selection.json"));
                        task.dependsOn((Callable<Object>) this::classpaths);
                    });
            verify = projectTask("testGateVerify", TestGateVerify.class,
                    "Runs the planned tests, checks that all of them ran and passed, and writes the receipt.", task -> {
                        task.getSelectionFile().set(plan.flatMap(TestGatePlan::getSelectionFile));
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getBaselineCoverage().set(baseline.getCoverageFile());
                        task.getKillSwitch().set(shadow.getKillSwitchFile());
                        task.getAuditLog().set(shadow.getAuditLogFile());
                        task.getTripOnMissedFailure().set(shadow.getTripOnMissedFailure());
                        task.getInfrastructureFailures().set(shadow.getInfrastructureFailures());
                        task.getReceiptFile().set(file("receipt.json"));
                        task.dependsOn((Callable<Object>) this::testTasks);
                    });
            TaskProvider<TestGatePrepareRecording> prepare = projectTask("testGatePrepareRecording",
                    TestGatePrepareRecording.class, null,
                    // After the graph, so that both describe the same classes, and none that a test wrote.
                    task -> task.dependsOn(graph, (Callable<Object>) this::classpaths));
            merge = projectTask("testGateMergeCoverage", TestGateMergeCoverage.class,
                    "Creates a new baseline from a complete recording run (-PtestGateCollect=true).", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getCoverageFile().set(baseline.getCoverageFile());
                        task.getGraphFile().set(baseline.getGraphFile());
                        task.getReceiptFile().set(baseline.getReceiptFile());
                        task.dependsOn((Callable<Object>) this::testTasks);
                    });
            projectTask("testGateExplain", TestGateExplain.class,
                    "Explains how a changed file (--file) and a test (--test) are connected.", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getBaselineCoverage().set(baseline.getCoverageFile());
                        task.getBaselineGraph().set(baseline.getGraphFile());
                        task.getBaselineReceipt().set(baseline.getReceiptFile());
                        task.getRequireSealed().set(baseline.getRequireSealed());
                    });
            engineTask("testGateClearKillSwitch", TestGateClearKillSwitch.class,
                    "Removes the kill-switch. Needs --reason.", task -> {
                        task.getKillSwitch().set(shadow.getKillSwitchFile());
                        task.getAuditLog().set(shadow.getAuditLogFile());
                    });
            engineTask("testGateCheckReceipt", TestGateCheckReceipt.class,
                    "Checks the receipt of a gate run before a release: outcome, seal, commit, and mode. "
                            + "Builds and runs nothing.", task -> {
                        describeLayout(task.getProjectLayout(), this::place);
                        // No task dependency: this task builds and runs nothing.
                        task.getReceiptFile().convention(project.provider(this::receiptFile));
                        task.getSelectionFile().convention(project.provider(this::selectionFile));
                        // In one build with a gate run, the receipt of that run is the one to check.
                        task.mustRunAfter(verify);
                    });

            project.getTasks().withType(Test.class).configureEach(test -> {
                // Ordering only. The real dependency comes from testGateVerify, so a plain test run needs no plan.
                test.mustRunAfter(plan);
                if (recording) {
                    test.dependsOn((Callable<Object>) () ->
                            isControlled(test) ? List.of(prepare, runtime, classesDirs()) : List.of());
                }
            });
            project.getGradle().getTaskGraph().whenReady(this::activate);
        }

        private <T extends EngineTask> TaskProvider<T> engineTask(String name, Class<T> type, String description,
                Action<? super T> action) {
            return project.getTasks().register(name, type, task -> {
                if (description != null) {
                    task.setGroup(GROUP);
                    task.setDescription(description);
                }
                task.getToolsClasspath().from(tools);
                // The Java version of Gradle itself: the plugin and the engine need the same one.
                Provider<JavaLauncher> launcher = toolchains.launcherFor(spec -> spec.getLanguageVersion().set(
                        JavaLanguageVersion.of(JavaVersion.current().getMajorVersion())));
                task.getEngineLauncher().convention(launcher);
                action.execute(task);
            });
        }

        private <T extends ProjectEngineTask> TaskProvider<T> projectTask(String name, Class<T> type,
                String description, Action<? super T> action) {
            return engineTask(name, type, description, task -> {
                describeLayout(task.getProjectLayout(), this::describe);
                task.dependsOn((Callable<Object>) this::classesDirs, (Callable<Object>) this::classesTasks);
                task.getGateFiles().from(gateFiles);
                task.getAllGateFiles().set(allGateFiles);
                task.usesService(allGateFiles);
                task.getPluginVersion().set(info.version());
                task.getShardsDirectory().set(output.map(directory -> directory.dir("shards")));
                task.getRunState().set(file("run.json"));
                task.getCurrentBuild().set(current);
                task.usesService(current);
                action.execute(task);
            });
        }

        private void describeLayout(ProjectLayoutSpec layout, Function<Test, TestTaskSpec> testTask) {
            layout.getProjectDirectory().set(project.getLayout().getProjectDirectory());
            layout.getGrailsAppDirectory().set(project.getLayout().getProjectDirectory().dir("grails-app"));
            layout.getMainClassesDirs().from((Callable<Object>) sources::mainClassesDirs);
            layout.getMainSourceDirs().from((Callable<Object>) sources::mainSourceDirs);
            layout.getTestSourceDirs().from((Callable<Object>) sources::testSourceDirs);
            layout.getMainResourceDirs().from((Callable<Object>) sources::mainResourceDirs);
            layout.getTestResourceDirs().from((Callable<Object>) sources::testResourceDirs);
            layout.getTestTasks().set(project.provider(() -> testTasks().stream().map(testTask).toList()));
            layout.getAdapters().set(extension.getAdapters());
        }

        /** Where the classes of a test task are, which is all that a task needs that only reads files. */
        private TestTaskSpec place(Test test) {
            TestTaskSpec spec = project.getObjects().newInstance(TestTaskSpec.class);
            spec.getPath().set(test.getPath());
            spec.getClassesDirs().from(test.getTestClassesDirs());
            return spec;
        }

        private TestTaskSpec describe(Test test) {
            TestTaskSpec spec = place(test);
            spec.getDiscovery().set(TestSetup.discovery(test));
            spec.getCandidates().from(test.getCandidateClassFiles());
            spec.getExternalClasspath().from(ownFiles().librariesOf(test.getClasspath()));
            // The value, because the property itself would bring a dependency on the test task.
            spec.getJunitXml().set(test.getReports().getJunitXml().getOutputLocation().get());
            spec.getExecutionMarker().set(file("executions/" + test.getName() + ".txt"));
            spec.getJavaLauncher().set(test.getJavaLauncher());
            return spec;
        }

        private List<Object> classesDirs() {
            List<Object> result = new ArrayList<>(sources.mainClassesDirs());
            for (Test test : testTasks()) {
                result.add(test.getTestClassesDirs());
            }
            return result;
        }

        // A task that changes class files after the compiler hangs there. The resources do, too.
        private List<Task> classesTasks() {
            return sources.sourceSetsWithTests().stream()
                    .map(sourceSet -> project.getTasks().findByName(sourceSet.getClassesTaskName()))
                    .filter(Objects::nonNull).toList();
        }

        private List<Object> classpaths() {
            return testTasks().stream().<Object>map(Test::getClasspath).toList();
        }

        /** What is on a test class path, but does not count as a library of it. A gate run has no recorder. */
        private OwnFiles ownFiles() {
            return new OwnFiles(outputDirs(), ownJars(), recording ? runtime : project.files());
        }

        /** The class and resource directories that the graph and the recorder know about. */
        private Set<File> outputDirs() {
            Set<File> result = new HashSet<>(project.files(classesDirs()).getFiles());
            for (SourceSet sourceSet : sources.sourceSetsWithTests()) {
                if (sourceSet.getOutput().getResourcesDir() != null) {
                    result.add(sourceSet.getOutput().getResourcesDir());
                }
            }
            return result;
        }

        private Map<File, List<File>> ownJars() {
            Map<File, List<File>> result = new HashMap<>();
            for (SourceSet sourceSet : sources.mainSourceSets()) {
                if (project.getTasks().findByName(sourceSet.getJarTaskName()) instanceof AbstractArchiveTask jar) {
                    result.put(jar.getArchiveFile().get().getAsFile(),
                            new ArrayList<>(sourceSet.getOutput().getFiles()));
                }
            }
            return result;
        }

        private List<Test> testTasks() {
            List<Test> result = new ArrayList<>();
            for (String name : new TreeSet<>(extension.getTestTasks().get())) {
                if (!(project.getTasks().findByName(name) instanceof Test test)) {
                    throw new GradleException("testGate.testTasks names '" + name + "', which is not a Test task of "
                            + project + ".");
                }
                result.add(test);
            }
            return result;
        }

        private boolean isControlled(Test test) {
            return extension.getTestTasks().get().contains(test.getName());
        }

        /** As the tasks have them, which a build script can change. */
        private RegularFile receiptFile() {
            return verify.get().getReceiptFile().get();
        }

        private RegularFile selectionFile() {
            return plan.get().getSelectionFile().get();
        }

        private Provider<RegularFile> file(String name) {
            return output.map(directory -> directory.file(name));
        }

        private boolean flag(String name) {
            String value = project.getProviders().gradleProperty(name).getOrElse("false");
            return switch (value) {
                case "", "true" -> true;
                case "false" -> false;
                default -> throw new GradleException("-P" + name + " must be true or false, not '" + value + "'.");
            };
        }

        private void activate(TaskExecutionGraph taskGraph) {
            boolean gating = isPlanned(taskGraph, verify);
            if (gating) {
                startGateRun();
            } else if (isPlanned(taskGraph, plan)) {
                plan.get().getPreview().set(true);
            }
            boolean merging = isPlanned(taskGraph, merge);
            if (gating && recording) {
                throw new GradleException("testGateVerify and -PtestGateCollect=true do not work in one build: "
                        + "a baseline needs a complete run of its own.");
            }
            if (merging && !recording) {
                throw new GradleException("testGateMergeCoverage needs -PtestGateCollect=true.");
            }

            List<Test> planned = new ArrayList<>();
            if (gating || recording) {
                for (Test test : testTasks()) {
                    if (taskGraph.hasTask(test)) {
                        planned.add(test);
                    }
                }
                if (gating || !planned.isEmpty()) {
                    rejectTestOptions();
                }
            }
            rejectExclusions(taskGraph, planned, gating);
            if (isPlanned(taskGraph, graph)) {
                observeProducers(taskGraph);
            }

            if (planned.isEmpty()) {
                return;
            }
            OwnFiles own = ownFiles();
            File state = file("run.json").get().getAsFile();
            if (gating) {
                File selection = selectionFile().getAsFile();
                for (Test test : planned) {
                    GatedTest.configure(test, selection, state, marker(test), own);
                }
            } else {
                Set<File> otherArchives = otherArchives();
                for (Test test : planned) {
                    RecordedTest.configure(test, new RecordedTest.Recorder(runtime,
                            project.files((Callable<Object>) this::classesDirs), own, otherArchives,
                            file("shards").get().getAsFile(),
                            file("recording/" + test.getName() + "-classes.txt").get().getAsFile(), state,
                            marker(test)), project.getObjects());
                }
            }
        }

        /**
         * From here on the receipt of the last run must not be mistaken for the result of this one, also if the
         * build fails before a task of the gate runs. Now, because the checks that follow can fail the build, and
         * again when the first task ends, because a build from the configuration cache does not come here. A dry
         * run is no run: it ends no task, and so it deletes nothing here either.
         */
        private void startGateRun() {
            if (!project.getGradle().getStartParameter().isDryRun()) {
                RunFiles.delete(receiptFile().getAsFile());
            }
            listeners.onTaskCompletion(current);
        }

        private boolean isPlanned(TaskExecutionGraph taskGraph, TaskProvider<?> task) {
            return taskGraph.hasTask(project.absoluteProjectPath(task.getName()));
        }

        private void rejectTestOptions() {
            for (TaskExecutionRequest request : project.getGradle().getStartParameter().getTaskRequests()) {
                for (String argument : request.getArgs()) {
                    if (argument.equals("--tests") || argument.startsWith("--tests=")
                            || argument.equals("--test-dry-run")) {
                        throw new GradleException(argument.split("=")[0] + " does not work together with "
                                + (recording ? "-PtestGateCollect=true: a recording must be complete."
                                        : "testGateVerify: the plan decides which tests run."));
                    }
                }
            }
        }

        // Without a compile task the engine would compare old class files with new sources and see no change.
        private void rejectExclusions(TaskExecutionGraph taskGraph, List<Test> planned, boolean gating) {
            if (project.getGradle().getStartParameter().getExcludedTaskNames().isEmpty()) {
                return;
            }
            Deque<Task> open = new ArrayDeque<>(planned);
            for (TaskProvider<?> task : List.of(graph, plan, verify, merge)) {
                if (isPlanned(taskGraph, task)) {
                    open.add(task.get());
                }
            }
            Set<Task> seen = new HashSet<>(open);
            while (!open.isEmpty()) {
                Task task = open.remove();
                for (Task dependency : task.getTaskDependencies().getDependencies(task)) {
                    if (dependency.getProject().getGradle() != project.getGradle() || !seen.add(dependency)) {
                        continue;
                    }
                    if (taskGraph.hasTask(dependency)) {
                        open.add(dependency);
                    } else if (!(gating && dependency instanceof Test)) {
                        // An excluded test task is left to testGateVerify, which misses its reports.
                        throw new GradleException("The test gate needs " + dependency.getPath()
                                + ", which -x excludes.");
                    }
                }
            }
        }

        /** Old class files would hide every change, so each task that writes some of them must do its work. */
        private void observeProducers(TaskExecutionGraph taskGraph) {
            Set<File> outputs = outputDirs();
            // Isolated projects may not ask for dependencies. The graph then only finds a writer that is still to come.
            boolean isolated = features.getIsolatedProjects().getActive().get();
            Set<Task> writers = new HashSet<>();
            if (!isolated) {
                writers.addAll(project.files(classesDirs()).getBuildDependencies().getDependencies(null));
            }
            // By name: asking for the tasks themselves would configure every task of the project, and isolated
            // projects may not list the task graph.
            for (String name : project.getTasks().getNames()) {
                if (!taskGraph.hasTask(project.absoluteProjectPath(name))) {
                    continue;
                }
                Task task = project.getTasks().getByName(name);
                if (!(task instanceof EngineTask) && writes(task, outputs)) {
                    writers.add(task);
                }
            }
            Set<Task> before = isolated ? writers : dependencies(graph.get());
            Set<String> producers = new TreeSet<>();
            for (Task task : writers) {
                if (!taskGraph.hasTask(task)) {
                    continue;
                }
                if (!before.contains(task)) {
                    throw new GradleException(task.getPath() + " writes to the classes or resources of " + project
                            + ", but the test gate cannot know when. Let the classes task depend on it.");
                }
                if (ignoresErrors(task)) {
                    throw new GradleException("The test gate needs " + task.getPath() + " to fail if it cannot compile, "
                            + "but its failOnError is false.");
                }
                producers.add(task.getPath());
                CurrentBuild.observe(task, current);
            }
            graph.get().getProducers().set(producers);
        }

        private Set<Task> dependencies(Task start) {
            Set<Task> result = new HashSet<>();
            Deque<Task> open = new ArrayDeque<>(List.of(start));
            while (!open.isEmpty()) {
                Task task = open.remove();
                for (Task dependency : task.getTaskDependencies().getDependencies(task)) {
                    // Other projects do not depend on this one: that would be a cycle.
                    if (result.add(dependency) && dependency.getProject().equals(project)) {
                        open.add(dependency);
                    }
                }
            }
            return result;
        }

        private static boolean writes(Task task, Set<File> directories) {
            Set<File> files;
            try {
                files = task.getOutputs().getFiles().getFiles();
            } catch (RuntimeException e) {
                // Its outputs are not known yet, so it may be one.
                return true;
            }
            return files.stream().map(File::toPath).anyMatch(file -> directories.stream().map(File::toPath)
                    .anyMatch(directory -> file.startsWith(directory) || directory.startsWith(file)));
        }

        private static boolean ignoresErrors(Task task) {
            return task instanceof JavaCompile java && !java.getOptions().isFailOnError()
                    || task instanceof GroovyCompile groovy && !(groovy.getOptions().isFailOnError()
                            && groovy.getGroovyOptions().isFailOnError());
        }

        /** Archives of this project that the recorder cannot look into, unlike the jars of the source sets. */
        private Set<File> otherArchives() {
            Set<File> result = new HashSet<>();
            for (AbstractArchiveTask archive : project.getTasks().withType(AbstractArchiveTask.class)) {
                if (archive.getArchiveFile().isPresent()) {
                    result.add(archive.getArchiveFile().get().getAsFile());
                }
            }
            result.removeAll(ownJars().keySet());
            return result;
        }

        private File marker(Test test) {
            return file("executions/" + test.getName() + ".txt").get().getAsFile();
        }
    }
}
