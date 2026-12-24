package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.GatedTest;
import com.triumphinteractive.testgate.gradle.internal.PluginInfo;
import com.triumphinteractive.testgate.gradle.internal.RecordedTest;
import com.triumphinteractive.testgate.gradle.internal.SourceLayout;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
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
import org.gradle.api.execution.TaskExecutionGraph;
import org.gradle.api.file.Directory;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.testing.Test;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.jvm.toolchain.JavaToolchainService;

/** Adds the {@code testGate} extension and its tasks, and wires them to the {@code Test} tasks of the project. */
public abstract class TestGatePlugin implements Plugin<Project> {

    private static final String GROUP = "test gate";
    private static final int ENGINE_JAVA = 21;

    private final PluginInfo info = PluginInfo.load();

    @Inject
    protected abstract JavaToolchainService getToolchains();

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("jvm-toolchains");
        TestGateExtension extension = project.getExtensions().create("testGate", TestGateExtension.class);
        setConventions(project, extension);
        FileCollection tools = toolsClasspath(project, extension);
        FileCollection runtime = runtimeClasspath(project);
        new Wiring(project, extension, tools, runtime, getToolchains(), info).register();
    }

    private static void setConventions(Project project, TestGateExtension extension) {
        Directory directory = project.getLayout().getProjectDirectory();
        extension.getMode().convention("authoritative");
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
        private final PluginInfo info;
        private final SourceLayout sources;
        private final Provider<Directory> output;
        private final boolean recording;

        private TaskProvider<TestGateGraph> graph;
        private TaskProvider<TestGatePlan> plan;
        private TaskProvider<TestGateVerify> verify;
        private TaskProvider<TestGateMergeCoverage> merge;

        Wiring(Project project, TestGateExtension extension, FileCollection tools, FileCollection runtime,
                JavaToolchainService toolchains, PluginInfo info) {
            this.project = project;
            this.extension = extension;
            this.tools = tools;
            this.runtime = runtime;
            this.toolchains = toolchains;
            this.info = info;
            this.sources = new SourceLayout(project, this::testTasks);
            this.output = project.getLayout().getBuildDirectory().dir("test-gate");
            this.recording = flag("testGateCollect");
        }

        void register() {
            BaselineSpec baseline = extension.getBaseline();
            ShadowSpec shadow = extension.getShadow();
            PolicySpec policy = extension.getPolicy();

            List<Object> gateFiles = List.of(baseline.getCoverageFile(), baseline.getGraphFile(),
                    baseline.getReceiptFile(), shadow.getKillSwitchFile(), shadow.getAuditLogFile());

            graph = projectTask("testGateGraph", TestGateGraph.class,
                    "Writes the dependency graph of the compiled project.", task -> {
                        task.getGateFiles().from(gateFiles);
                        task.getGraphFile().set(file("graph.json"));
                    });
            plan = projectTask("testGatePlan", TestGatePlan.class,
                    "Decides which tests the changes since the baseline need.", task -> {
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
                        task.getRunReceipt().set(file("receipt.json"));
                        task.getSelectionFile().set(file("selection.json"));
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
                    TestGatePrepareRecording.class, null, task -> { });
            merge = projectTask("testGateMergeCoverage", TestGateMergeCoverage.class,
                    "Creates a new baseline from a complete recording run (-PtestGateCollect=true).", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getGateFiles().from(gateFiles);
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
                int current = Integer.parseInt(JavaVersion.current().getMajorVersion());
                Provider<JavaLauncher> launcher = toolchains.launcherFor(spec ->
                        spec.getLanguageVersion().set(JavaLanguageVersion.of(Math.max(ENGINE_JAVA, current))));
                task.getEngineLauncher().convention(launcher);
                action.execute(task);
            });
        }

        private <T extends ProjectEngineTask> TaskProvider<T> projectTask(String name, Class<T> type,
                String description, Action<? super T> action) {
            return engineTask(name, type, description, task -> {
                ProjectLayoutSpec layout = task.getProjectLayout();
                layout.getProjectDirectory().set(project.getLayout().getProjectDirectory());
                layout.getGrailsAppDirectory().set(project.getLayout().getProjectDirectory().dir("grails-app"));
                layout.getMainClassesDirs().from((Callable<Object>) sources::mainClassesDirs);
                layout.getMainSourceDirs().from((Callable<Object>) sources::mainSourceDirs);
                layout.getTestSourceDirs().from((Callable<Object>) sources::testSourceDirs);
                layout.getMainResourceDirs().from((Callable<Object>) sources::mainResourceDirs);
                layout.getTestResourceDirs().from((Callable<Object>) sources::testResourceDirs);
                layout.getTestTasks().set(project.provider(() -> testTasks().stream().map(this::describe).toList()));
                layout.getAdapters().set(extension.getAdapters());
                task.dependsOn((Callable<Object>) this::classesDirs);
                task.getPluginVersion().set(info.version());
                task.getShardsDirectory().set(output.map(directory -> directory.dir("shards")));
                action.execute(task);
            });
        }

        private TestTaskSpec describe(Test test) {
            TestTaskSpec spec = project.getObjects().newInstance(TestTaskSpec.class);
            spec.getPath().set(test.getPath());
            spec.getClassesDirs().from(test.getTestClassesDirs());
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

            if (gating) {
                File selection = file("selection.json").get().getAsFile();
                for (Test test : planned) {
                    GatedTest.configure(test, selection,
                            file("executions/" + test.getName() + ".txt").get().getAsFile());
                }
            } else if (recording) {
                for (Test test : planned) {
                    RecordedTest.configure(test, recorder(test));
                }
            }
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

        private RecordedTest.Recorder recorder(Test test) {
            Map<File, FileCollection> ownJars = new HashMap<>();
            Set<File> others = new HashSet<>();
            Set<String> jarTasks = new HashSet<>();
            for (SourceSet sourceSet : sources.mainSourceSets()) {
                String name = sourceSet.getJarTaskName();
                if (project.getTasks().findByName(name) instanceof AbstractArchiveTask jar) {
                    jarTasks.add(name);
                    ownJars.put(jar.getArchiveFile().get().getAsFile(), sourceSet.getOutput());
                }
            }
            for (AbstractArchiveTask archive : project.getTasks().withType(AbstractArchiveTask.class)) {
                if (!jarTasks.contains(archive.getName()) && archive.getArchiveFile().isPresent()) {
                    others.add(archive.getArchiveFile().get().getAsFile());
                }
            }
            others.removeAll(ownJars.keySet());
            return new RecordedTest.Recorder(runtime,
                    project.files((Callable<Object>) this::classesDirs), ownJars, others,
                    file("shards").get().getAsFile(),
                    file("recording/" + test.getName() + "-classes.txt").get().getAsFile());
        }
    }
}
