package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.GateFiles;
import com.triumphinteractive.testgate.gradle.internal.GatedTest;
import com.triumphinteractive.testgate.gradle.internal.PluginInfo;
import com.triumphinteractive.testgate.gradle.internal.RecordedTest;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.SourceLayout;
import com.triumphinteractive.testgate.gradle.internal.TaskRun;
import com.triumphinteractive.testgate.gradle.internal.TestClassPaths;
import com.triumphinteractive.testgate.gradle.internal.TestSetup;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.inject.Inject;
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
import org.gradle.api.tasks.TaskState;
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

        // Recording workers and all three engine commands must see the same policy.
        extension.getPolicy().getPerCallCallbacks().finalizeValueOnRead();
        AlwaysFullRunSpec alwaysFullRun = extension.getPolicy().getAlwaysFullRun();
        alwaysFullRun.getEscalateOnBootSetTouch().convention(true);
        alwaysFullRun.getEnforceAppendOnlyTestEdits().convention(false);
        // The only place with this default.
        extension.getPolicy().getBodyChanges().convention("recorded");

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

        private static final String PART_PROPERTY = "testGatePart";
        private static final String TESTS_PROPERTY = "testGateTests";
        private static final String PARTS_PROPERTY = "testGateParts";
        private static final String RUN_PROPERTY = "testGateRun";
        private static final String RUN_ID_PROPERTY = "testGateRunId";
        private static final String UNFINISHED_PROPERTY = "testGateUnfinished";
        private static final String DECLARE_PRODUCER = "Let the class directories of the test task say which task "
                + "builds them: use the classesDirs of a source set, or declare it with "
                + "testClassesDirs = files(<directory>).builtBy(<task>).";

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
        /** The file that says what this build has of a split recording or of a gate run in parts. */
        private final Provider<RegularFile> partFile;
        /** What the builds of a gate run in parts share. */
        private final Provider<Directory> runDirectory;
        private final Provider<GateFiles> allGateFiles;
        private final Provider<CurrentBuild> current;
        /** What {@link CurrentBuild} deletes when the first task ends. Empty for a run that has no such result. */
        private List<RegularFile> earlierResult = List.of();
        private final Map<String, List<String>> producerOutputs = new TreeMap<>();
        private final Map<String, List<String>> producerDependencies = new TreeMap<>();
        /** What the class path of a test task says about the tasks that build it. */
        private final Map<Test, Set<Task>> classPathBuilders = new HashMap<>();
        private Set<Task> declaredWriters = Set.of();
        /** Test task path to its class directories that no known task writes. */
        private final Map<String, List<String>> unknownProducers = new TreeMap<>();
        private List<Object> gateFiles;
        private TaskProvider<TestGateGraph> graph;
        private TaskProvider<TestGatePlan> plan;
        private TaskProvider<TestGateVerify> verify;
        private TaskProvider<TestGatePrepareRecording> prepare;
        private TaskProvider<TestGateMergeCoverage> merge;
        private TaskProvider<TestGateListTests> list;
        private TaskProvider<TestGateRecordPart> recordPart;
        private TaskProvider<TestGateMergeParts> mergeParts;
        private TaskProvider<TestGateStartParts> startParts;
        private TaskProvider<TestGatePreparePart> preparePart;
        private TaskProvider<TestGateRunPart> runPart;
        private TaskProvider<TestGateVerifyParts> verifyParts;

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
            this.sources = new SourceLayout(project, this::testTasks,
                    () -> extension.getAdapters().get().contains("grails"));
            this.output = project.getLayout().getBuildDirectory().dir("test-gate");
            this.recording = flag("testGateCollect");
            this.partFile = project.getLayout().getProjectDirectory().file(
                    project.getProviders().gradleProperty(PART_PROPERTY));
            this.runDirectory = project.getLayout().getProjectDirectory().dir(
                    project.getProviders().gradleProperty(RUN_PROPERTY));
            this.allGateFiles = GateFiles.of(project.getGradle());
            this.current = project.getGradle().getSharedServices().registerIfAbsent(
                    "testGateBuild" + project.getPath(), CurrentBuild.class, spec -> {
                        // Known when the task graph is ready, which is before anything asks for the service.
                        spec.getParameters().getEarlierResult().set(project.provider(() -> earlierResult));
                        spec.getParameters().getProducerOutputs().set(project.provider(() -> producerOutputs));
                        spec.getParameters().getProducerDependencies().set(
                                project.provider(() -> producerDependencies));
                    });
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
                        task.getBodyChanges().set(policy.getBodyChanges());
                        task.getCanaries().set(policy.getCanaries());
                        task.getSourceReadingTests().set(policy.getSourceReadingTests());
                        task.getKillSwitch().set(shadow.getKillSwitchFile());
                        task.getAuditLog().set(shadow.getAuditLogFile());
                        task.getSelectionFile().set(file("selection.json"));
                        task.dependsOn((Callable<Object>) this::classpaths);
                    });
            verify = projectTask("testGateVerify", TestGateVerify.class,
                    "Runs the planned tests, checks that all of them ran and passed, and writes the receipt.", task -> {
                        giveVerdict(task);
                        task.getReceiptFile().set(file("receipt.json"));
                        task.dependsOn((Callable<Object>) this::testTasks);
                    });
            prepare = projectTask("testGatePrepareRecording",
                    TestGatePrepareRecording.class, null,
                    task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getPartFile().set(partFile);
                        // After the graph, so that both describe the same classes, and none that a test wrote.
                        task.dependsOn(graph, (Callable<Object>) this::classpaths);
                    });
            merge = projectTask("testGateMergeCoverage", TestGateMergeCoverage.class,
                    "Creates a new baseline from a complete recording run (-PtestGateCollect=true).", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getCoverageFile().set(baseline.getCoverageFile());
                        task.getGraphFile().set(baseline.getGraphFile());
                        task.getReceiptFile().set(baseline.getReceiptFile());
                        task.dependsOn((Callable<Object>) this::testTasks);
                    });
            list = projectTask("testGateListTests", TestGateListTests.class,
                    "Lists the test classes of a recording that is split over several builds.", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getTestsFile().set(file("tests.json"));
                        task.dependsOn((Callable<Object>) this::classpaths);
                    });
            recordPart = projectTask("testGateRecordPart", TestGateRecordPart.class,
                    "Records one part of a split recording (-PtestGateCollect=true -PtestGatePart=<file>).", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getCoverageFile().set(file("part/coverage.json"));
                        task.getReceiptFile().set(file("part/part.json"));
                        task.dependsOn((Callable<Object>) this::testTasks);
                    });
            mergeParts = projectTask("testGateMergeParts", TestGateMergeParts.class,
                    "Creates a new baseline from all parts of a split recording (-PtestGateTests=<file> "
                            + "-PtestGateParts=<directory>). Runs no test.", task -> {
                        Directory directory = project.getLayout().getProjectDirectory();
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getTestsFile().set(directory.file(
                                project.getProviders().gradleProperty(TESTS_PROPERTY)));
                        task.getPartsDirectory().set(directory.dir(
                                project.getProviders().gradleProperty(PARTS_PROPERTY)));
                        task.getCoverageFile().set(baseline.getCoverageFile());
                        task.getGraphFile().set(baseline.getGraphFile());
                        task.getReceiptFile().set(baseline.getReceiptFile());
                        task.dependsOn((Callable<Object>) this::classpaths);
                    });
            startParts = projectTask("testGateStartParts", TestGateStartParts.class,
                    "Plans a gate run whose tests run in several builds (-PtestGateRun=<directory>).", task -> {
                        task.getSelectionFile().set(plan.flatMap(TestGatePlan::getSelectionFile));
                        task.getRunDirectory().set(runDirectory);
                    });
            preparePart = projectTask("testGatePreparePart", TestGatePreparePart.class, null, task -> {
                task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                task.getPartFile().set(partFile);
                task.getRunDirectory().set(runDirectory);
                task.getKillSwitch().set(shadow.getKillSwitchFile());
                task.getAuditLog().set(shadow.getAuditLogFile());
                // After the graph, so that both describe the same classes, and none that a test wrote.
                task.dependsOn(graph, (Callable<Object>) this::classpaths);
            });
            runPart = projectTask("testGateRunPart", TestGateRunPart.class,
                    "Runs one part of a gate run (-PtestGateRun=<directory> -PtestGatePart=<file>).", task -> {
                        task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
                        task.getRunDirectory().set(runDirectory);
                        task.getKillSwitch().set(shadow.getKillSwitchFile());
                        task.getAuditLog().set(shadow.getAuditLogFile());
                        task.dependsOn(preparePart, (Callable<Object>) this::testTasks);
                    });
            verifyParts = projectTask("testGateVerifyParts", TestGateVerifyParts.class,
                    "Checks all parts of a gate run and writes the receipt (-PtestGateRun=<directory> "
                            + "-PtestGateRunId=<id>). Runs no test.", task -> {
                        giveVerdict(task);
                        task.getRunDirectory().set(runDirectory);
                        task.getRunId().set(project.getProviders().gradleProperty(RUN_ID_PROPERTY));
                        task.getUnfinished().set(project.getProviders().gradleProperty(UNFINISHED_PROPERTY)
                                .map(ids -> List.of(ids.split("\\s*,\\s*"))).orElse(List.of()));
                        // The one of testGateVerify, also if a build script moves it, and no dependency on that task.
                        task.getReceiptFile().convention(project.provider(() -> verify.get().getReceiptFile().get()));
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
                        task.getReceiptFile().convention(project.provider(() -> verify.get().getReceiptFile().get()));
                        task.getSelectionFile().convention(project.provider(this::selectionFile));
                        // In one build with a gate run, the receipt of that run is the one to check.
                        task.mustRunAfter(verify, verifyParts);
                    });

            project.getTasks().withType(Test.class).configureEach(test -> {
                // Ordering only. The real dependency comes from the task that needs the tests, so a plain test run
                // needs no plan.
                test.mustRunAfter(plan, list, mergeParts, startParts, preparePart, verifyParts);
                if (recording) {
                    test.dependsOn((Callable<Object>) () ->
                            isControlled(test) ? List.of(prepare, runtime, classesDirs()) : List.of());
                }
            });
            project.getGradle().getTaskGraph().whenReady(this::activate);
        }

        private void giveVerdict(VerdictTask task) {
            ShadowSpec shadow = extension.getShadow();
            task.getSelectionFile().set(plan.flatMap(TestGatePlan::getSelectionFile));
            task.getHeadGraph().set(graph.flatMap(TestGateGraph::getGraphFile));
            task.getBaselineCoverage().set(extension.getBaseline().getCoverageFile());
            task.getBaselineGraph().set(extension.getBaseline().getGraphFile());
            task.getKillSwitch().set(shadow.getKillSwitchFile());
            task.getAuditLog().set(shadow.getAuditLogFile());
            task.getTripOnMissedFailure().set(shadow.getTripOnMissedFailure());
            task.getInfrastructureFailures().set(shadow.getInfrastructureFailures());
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
                task.dependsOn((Callable<Object>) this::classesDirs, (Callable<Object>) this::classesTasks,
                        (Callable<Object>) this::classesProducers);
                task.getGateFiles().from(gateFiles);
                task.getAllGateFiles().set(allGateFiles);
                task.usesService(allGateFiles);
                task.getPluginVersion().set(info.version());
                task.getPerCallCallbacks().set(extension.getPolicy().getPerCallCallbacks());
                task.getPerCallCallbacks().disallowChanges();
                task.getShardsDirectory().set(output.map(directory -> directory.dir("shards")));
                task.getRunState().set(file("run.json"));
                task.getCurrentBuild().set(current);
                task.usesService(current);
                task.getClassPaths().set(project.provider(this::classPaths));
                task.getClassPathProducers().convention(Set.of());
                task.getOtherProjectsUnknown().convention(false);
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
            Set<String> compared = extension.getComparedSystemProperties().get();
            spec.getDiscovery().set(TestSetup.settings(test, compared));
            spec.getUncomparedSystemProperties().set(TestSetup.uncompared(test, compared));
            spec.getJunitSystemProperties().set(TestSetup.junitSystemProperties(test));
            spec.getJunitArguments().set(TestSetup.junitArguments(test));
            spec.getWorkingDirectory().set(test.getWorkingDir());
            spec.getFailsWithoutTests().set(TestSetup.failsWithoutTests(test));
            spec.getCandidates().from(test.getCandidateClassFiles());
            spec.getClasspath().from(test.getClasspath());
            // The value, because the property itself would bring a dependency on the test task.
            spec.getJunitXml().set(test.getReports().getJunitXml().getOutputLocation().get());
            spec.getOwnReports().set(reports(test));
            spec.getTestOwners().set(owners(test));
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
            List<Test> tests = testTasks();
            if (!isolated()) {
                tests.forEach(test -> classPathBuilders.put(test, builders(test, test.getClasspath())));
            }
            return tests.stream().<Object>map(Test::getClasspath).toList();
        }

        /**
         * The tasks that write the class directories of the test tasks. A directory can be a plain file that does
         * not say who writes it, while the test task depends on that task itself. The graph has to wait for it, too:
         * otherwise it would not have these tests, and nobody would miss them.
         */
        private Set<Task> classesProducers() {
            Set<Task> result = new HashSet<>();
            if (isolated()) {
                // Isolated projects may not ask for dependencies.
                return result;
            }
            declaredWriters = builders(null, project.files(classesDirs()));
            Set<File> known = new HashSet<>();
            for (SourceSet sourceSet : sources.sourceSetsWithTests()) {
                known.addAll(sourceSet.getOutput().getClassesDirs().getFiles());
            }
            for (Test test : testTasks()) {
                Set<Task> builders = builders(test, test.getTestClassesDirs());
                Set<File> plain = new HashSet<>(test.getTestClassesDirs().getFiles());
                plain.removeAll(known);
                plain.removeIf(directory -> builders.stream()
                        .anyMatch(task -> declaresOutputIn(task, Set.of(directory))));
                if (!plain.isEmpty()) {
                    result.addAll(writersBefore(test, plain));
                }
            }
            return result;
        }

        /**
         * Only while Gradle puts the task graph together: once it is ready, Gradle refuses to look up a task of
         * another project by its path.
         */
        private static Set<Task> builders(Test test, FileCollection files) {
            return new HashSet<>(files.getBuildDependencies().getDependencies(test));
        }

        /** The tasks that a test task depends on, directly or not, and that write to one of the directories. */
        private Set<Task> writersBefore(Test test, Set<File> directories) {
            Set<Task> result = new HashSet<>();
            Set<Task> seen = new HashSet<>(Set.of(test));
            Deque<Task> open = new ArrayDeque<>(seen);
            while (!open.isEmpty()) {
                Task task = open.remove();
                for (Task dependency : task.getTaskDependencies().getDependencies(task)) {
                    // The tasks of the gate ask this method. A task of another build is not ours to look into before
                    // the task graphs are ready; observeWriters does that.
                    if (dependency instanceof EngineTask || dependency.getProject().getGradle() != project.getGradle()
                            || !seen.add(dependency)) {
                        continue;
                    }
                    if (writes(dependency, directories)) {
                        result.add(dependency);
                    }
                    open.add(dependency);
                }
            }
            return result;
        }

        private boolean isolated() {
            return features.getIsolatedProjects().getActive().get();
        }

        /** Tells what the entries of a test class path are. A gate run has no recorder. */
        private TestClassPaths classPaths() {
            return new TestClassPaths(outputDirs(), ownJars(), recording ? runtime : project.files());
        }

        /**
         * The class and resource directories that the graph and the recorder know about, each with its name. The
         * name stands for the directory on a class path, so two directories must not have one name: the order of
         * the two could change without a trace.
         */
        private Map<File, String> outputDirs() {
            Map<File, String> result = new HashMap<>();
            for (SourceSet sourceSet : sources.sourceSetsWithTests()) {
                for (File classes : sourceSet.getOutput().getClassesDirs().getFiles()) {
                    result.putIfAbsent(classes, name(classes, sourceSet.getName() + ":classes:"));
                }
                File resources = sourceSet.getOutput().getResourcesDir();
                if (resources != null) {
                    result.putIfAbsent(resources, name(resources, sourceSet.getName() + ":resources:"));
                }
            }
            // Class directories of a test task that are of no source set, and compiled views.
            for (File directory : project.files(classesDirs()).getFiles()) {
                result.putIfAbsent(directory, name(directory, ""));
            }
            Map<String, File> byName = new HashMap<>();
            new TreeMap<>(result).forEach((directory, name) -> {
                File other = byName.put(name, directory);
                if (other != null) {
                    throw new GradleException("The test gate cannot tell " + other + " and " + directory + " apart on "
                            + "a class path: both are outside of " + project + " and would be called '" + name
                            + "'. Put the classes and resources of the project below its directory, or give the two "
                            + "directories different names.");
                }
            });
            return result;
        }

        /**
         * The same on every machine, wherever the project and its build directory are.
         *
         * @param role source set and kind of a directory, which tell directories outside of the project apart
         */
        private String name(File directory, String role) {
            Path path = directory.toPath();
            Path build = project.getLayout().getBuildDirectory().get().getAsFile().toPath();
            Path root = project.getProjectDir().toPath();
            if (path.startsWith(build)) {
                return "build:" + build.relativize(path).toString().replace(File.separatorChar, '/');
            }
            if (path.startsWith(root)) {
                return "project:" + root.relativize(path).toString().replace(File.separatorChar, '/');
            }
            return "outside:" + role + directory.getName();
        }

        /**
         * The jar of a source set with the directories of that source set that the graph knows. A directory that a
         * build script adds to the output of the source set is not among them, so what the jar has from there counts
         * as content of the jar.
         */
        private Map<File, List<File>> ownJars() {
            Map<File, List<File>> result = new HashMap<>();
            for (SourceSet sourceSet : sources.mainSourceSets()) {
                if (project.getTasks().findByName(sourceSet.getJarTaskName()) instanceof AbstractArchiveTask jar) {
                    List<File> builtFrom = new ArrayList<>(sourceSet.getOutput().getClassesDirs().getFiles());
                    if (sourceSet.getOutput().getResourcesDir() != null) {
                        builtFrom.add(sourceSet.getOutput().getResourcesDir());
                    }
                    result.put(jar.getArchiveFile().get().getAsFile(), builtFrom);
                }
            }
            return result;
        }

        private List<Test> testTasks() {
            List<Test> result = new ArrayList<>();
            // The gate keeps reports, a marker, and a list of classes for each task under the name of the task. On
            // Windows and macOS two names that differ only in case are one file. The same rule on every system, so
            // that a build does not depend on where it runs.
            Map<String, String> names = new HashMap<>();
            for (String name : new TreeSet<>(extension.getTestTasks().get())) {
                String other = names.put(name.toLowerCase(Locale.ROOT), name);
                if (other != null) {
                    throw new GradleException("testGate.testTasks names the tasks '" + other + "' and '" + name
                            + "' of " + project + ", whose names differ only in upper and lower case. The test gate "
                            + "keeps the reports of each task under the name of the task, and on Windows and macOS "
                            + "the two would share them. Rename one of the tasks, or leave one out of "
                            + "testGate.testTasks.");
                }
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

        /** Where the tasks write, also if a build script moves it. The receipt first: a part is nothing without it. */
        private List<RegularFile> resultFiles(boolean recordingPart, boolean inParts) {
            if (recordingPart) {
                return List.of(recordPart.get().getReceiptFile().get(), recordPart.get().getCoverageFile().get());
            }
            RegularFile receipt = verify.get().getReceiptFile().get();
            // Mostly both are the same file, but a build script can give each a place of its own.
            return inParts ? List.of(receipt, verifyParts.get().getReceiptFile().get()) : List.of(receipt);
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
            boolean part = isPlanned(taskGraph, recordPart);
            boolean starting = isPlanned(taskGraph, startParts);
            boolean runningPart = isPlanned(taskGraph, runPart);
            boolean verifyingParts = isPlanned(taskGraph, verifyParts);
            boolean hasResult = gating || part || starting || runningPart || verifyingParts;
            if (hasResult) {
                startRun(part, !gating);
            }
            if (!(gating || starting || verifyingParts) && isPlanned(taskGraph, plan)) {
                plan.get().getPreview().set(true);
            }
            boolean merging = isPlanned(taskGraph, merge);
            if (recording) {
                for (TaskProvider<?> task : List.of(verify, startParts, runPart, verifyParts)) {
                    if (isPlanned(taskGraph, task)) {
                        throw new GradleException(task.getName() + " and -PtestGateCollect=true do not work in one "
                                + "build: a baseline needs a complete run of its own.");
                    }
                }
            }
            requireOneKindOfRun(taskGraph);
            if (merging && !recording) {
                throw new GradleException("testGateMergeCoverage needs -PtestGateCollect=true.");
            }
            checkSplitRecording(taskGraph);
            checkRunInParts(taskGraph);
            if (starting) {
                plan.get().getStartedRun().set(runDirectory);
            }
            if (verifyingParts) {
                plan.get().getRepeatedRun().set(runDirectory);
            }

            List<Test> planned = new ArrayList<>();
            boolean gated = gating || runningPart;
            if (gated || recording) {
                for (Test test : testTasks()) {
                    if (taskGraph.hasTask(test)) {
                        planned.add(test);
                    }
                }
            }
            rejectExclusions(taskGraph, planned);
            Map<Test, Set<String>> lateProducers = isPlanned(taskGraph, graph)
                    ? observeProducers(taskGraph, planned) : Map.of();
            if (hasResult) {
                // After the producers are known: the service takes them with it when something asks for it.
                listeners.onTaskCompletion(current);
            }

            if (planned.isEmpty()) {
                return;
            }
            // The JVM reads options from these, and they can set junit.* properties. The tasks read them when they
            // run. Asked through Gradle here as well, so that a build from the configuration cache starts anew when
            // one of them has another value: a test task whose environment a build script touched keeps the
            // variables of the build that filled the cache, and would not agree with the plan any more.
            for (String variable : TestSetup.JVM_OPTION_VARIABLES) {
                project.getProviders().environmentVariable(variable).getOrNull();
            }
            TestClassPaths classPaths = classPaths();
            File state = file("run.json").get().getAsFile();
            File selection = gating ? selectionFile().getAsFile() : null;
            Set<File> otherArchives = gated ? Set.of() : otherArchives(taskGraph);
            for (Test test : planned) {
                File owners = owners(test).get().getAsFile();
                // With the reports: whatever restores or removes the outputs of the task takes both.
                test.getOutputs().file(owners).withPropertyName("testGateOwners");
                TaskRun run = new TaskRun(state, marker(test), reports(test).get().getAsFile(), owners,
                        project.getProjectDir(), classPaths, lateProducers.getOrDefault(test, Set.of()),
                        unknownProducers.getOrDefault(test.getPath(), List.of()),
                        extension.getComparedSystemProperties().get(), current);
                if (gated) {
                    GatedTest.configure(test, selection, run, current);
                } else {
                    RecordedTest.configure(test, new RecordedTest.Recorder(runtime,
                            project.files((Callable<Object>) this::classesDirs), otherArchives,
                            file("shards").get().getAsFile(),
                            file("recording/" + test.getName() + "-classes.txt").get().getAsFile(),
                            extension.getPolicy().getPerCallCallbacks().get(), run),
                            project.getObjects(), current, part);
                }
            }
        }

        /**
         * From here on the receipt of the last run, or of the last part of a recording, must not be mistaken for the
         * result of this one, also if the build fails before a task of the gate runs. Now, because the checks that
         * follow can fail the build, and again when the first task ends, because a build from the configuration cache
         * does not come here. A dry run is no run: it ends no task, and so it deletes nothing here either.
         */
        private void startRun(boolean recordingPart, boolean inParts) {
            earlierResult = resultFiles(recordingPart, inParts);
            if (!project.getGradle().getStartParameter().isDryRun()) {
                earlierResult.forEach(file -> RunFiles.delete(file.getAsFile()));
            }
        }

        /** They share the marker, the reports, and the state of the run, and each has another idea of what is complete. */
        private void requireOneKindOfRun(TaskExecutionGraph taskGraph) {
            List<String> runs = List.of(verify, merge, recordPart, mergeParts, startParts, runPart, verifyParts)
                    .stream()
                    .filter(task -> isPlanned(taskGraph, task)).map(TaskProvider::getName).toList();
            if (runs.size() > 1) {
                throw new GradleException(String.join(" and ", runs) + " do not work in one build: each of them is a "
                        + "run of its own.");
            }
        }

        private void checkSplitRecording(TaskExecutionGraph taskGraph) {
            boolean part = isPlanned(taskGraph, recordPart);
            if (part && !(recording && partFile.isPresent())) {
                throw new GradleException("testGateRecordPart needs -PtestGateCollect=true and -P" + PART_PROPERTY
                        + "=<file>, which says what this build has to record.");
            }
            requireTask(taskGraph, PART_PROPERTY, ", so all tests would run", List.of(recordPart, runPart));
            if (isPlanned(taskGraph, mergeParts)) {
                if (recording) {
                    throw new GradleException("testGateMergeParts and -PtestGateCollect=true do not work in one build: "
                            + "the parts are recorded, and no test runs for the baseline.");
                }
                if (!mergeParts.get().getTestsFile().isPresent() || !mergeParts.get().getPartsDirectory().isPresent()) {
                    throw new GradleException("testGateMergeParts needs -P" + TESTS_PROPERTY + "=<tests.json> and -P"
                            + PARTS_PROPERTY + "=<directory with one directory for each part>.");
                }
            }
        }

        private void checkRunInParts(TaskExecutionGraph taskGraph) {
            requireProperties(taskGraph, startParts, Map.of(RUN_PROPERTY, "a directory that is missing or empty"));
            requireProperties(taskGraph, runPart, Map.of(RUN_PROPERTY, "the directory of the run",
                    PART_PROPERTY, "the file that says what this build has to run"));
            requireProperties(taskGraph, verifyParts, Map.of(RUN_PROPERTY, "the directory of the run",
                    RUN_ID_PROPERTY, "the id that testGateStartParts printed"));
            requireTask(taskGraph, RUN_PROPERTY, "", List.of(startParts, runPart, verifyParts));
            requireTask(taskGraph, RUN_ID_PROPERTY, "", List.of(verifyParts));
            requireTask(taskGraph, UNFINISHED_PROPERTY, "", List.of(verifyParts));
        }

        private boolean isGiven(String property) {
            return project.getProviders().gradleProperty(property).isPresent();
        }

        private void requireProperties(TaskExecutionGraph taskGraph, TaskProvider<?> task,
                Map<String, String> properties) {
            List<String> missing = new TreeMap<>(properties).entrySet().stream()
                    .filter(property -> !isGiven(property.getKey()))
                    .map(property -> "-P" + property.getKey() + " (" + property.getValue() + ")").toList();
            if (isPlanned(taskGraph, task) && !missing.isEmpty()) {
                throw new GradleException(task.getName() + " needs " + String.join(" and ", missing) + ".");
            }
        }

        /** A property that nothing looks at would let the build do something else than its author thinks. */
        private void requireTask(TaskExecutionGraph taskGraph, String property, String consequence,
                List<TaskProvider<?>> tasks) {
            List<String> names = tasks.stream().map(TaskProvider::getName).toList();
            if (isGiven(property) && tasks.stream().noneMatch(task -> isPlanned(taskGraph, task))
                    && !isForAnotherProject(taskGraph, names)) {
                throw new GradleException("-P" + property + " works only with " + String.join(" or ", names)
                        + ". Nothing else in this build looks at it" + consequence + ".");
            }
        }

        /**
         * The property is one for the whole build, and a project that the build does nothing with has no say.
         *
         * @param users names of the tasks that look at the property
         */
        private boolean isForAnotherProject(TaskExecutionGraph taskGraph, List<String> users) {
            if (List.of(graph, plan, prepare, list, preparePart).stream()
                    .anyMatch(task -> isPlanned(taskGraph, task))
                    || testTasks().stream().anyMatch(taskGraph::hasTask)) {
                return false;
            }
            // Isolated projects may not look at the tasks of other projects.
            return isolated() || taskGraph.getAllTasks().stream()
                    .anyMatch(task -> users.contains(task.getName()));
        }

        private boolean isPlanned(TaskExecutionGraph taskGraph, TaskProvider<?> task) {
            return taskGraph.hasTask(project.absoluteProjectPath(task.getName()));
        }

        // Without a compile task the engine would compare old class files with new sources and see no change.
        private void rejectExclusions(TaskExecutionGraph taskGraph, List<Test> planned) {
            if (project.getGradle().getStartParameter().getExcludedTaskNames().isEmpty()) {
                return;
            }
            Deque<Task> open = new ArrayDeque<>(planned);
            for (TaskProvider<?> task : List.of(graph, plan, verify, merge, list, recordPart, mergeParts,
                    startParts, runPart, verifyParts)) {
                if (isPlanned(taskGraph, task)) {
                    open.add(task.get());
                }
            }
            Set<Task> seen = new HashSet<>(open);
            while (!open.isEmpty()) {
                Task task = open.remove();
                Set<Task> direct = new HashSet<>(directDependencies(task));
                try {
                    // Gradle documents the dependencies in the task graph as a part of that graph. The versions that we
                    // test also have the excluded ones there. Another version may not, so ask the task as well.
                    direct.addAll(task.getTaskDependencies().getDependencies(task));
                } catch (RuntimeException e) {
                    // It depends on a task of another project by its path. Gradle cannot look that up any more.
                    project.getLogger().debug("The test gate asks only the task graph about {}", task.getPath(), e);
                }
                for (Task dependency : direct) {
                    if (!seen.add(dependency)) {
                        continue;
                    }
                    if (isScheduled(dependency)) {
                        open.add(dependency);
                    } else {
                        // Also a test task: one that is left out cannot show that the plan was right about it.
                        throw new GradleException("The test gate needs " + taskName(dependency)
                                + ", which -x excludes.");
                    }
                }
            }
        }

        /** Each build of a composite has a task graph of its own. They are all ready when one of them says so. */
        private static boolean isScheduled(Task task) {
            return task.getProject().getGradle().getTaskGraph().hasTask(task);
        }

        /** Of a scheduled task, as Gradle has already resolved them. Transitive dependencies are not in it. */
        private static Set<Task> directDependencies(Task task) {
            try {
                return task.getProject().getGradle().getTaskGraph().getDependencies(task);
            } catch (IllegalStateException e) {
                // Its build has already run it, for the plugins of this one, and keeps only the names of its tasks.
                return new HashSet<>(task.getTaskDependencies().getDependencies(task));
            }
        }

        /** The path of a task, which only tells tasks of one build apart. */
        private String taskName(Task task) {
            if (task.getProject().getGradle() == project.getGradle()) {
                return task.getPath();
            }
            String build = task.getProject().getBuildTreePath();
            return (build.equals(":") ? "" : build) + ":" + task.getName() + " (of another build)";
        }

        private Map<Test, Set<String>> observeProducers(TaskExecutionGraph taskGraph, List<Test> planned) {
            boolean isolated = isolated();
            Set<String> writers = observeWriters(taskGraph, isolated, planned);
            // Isolated projects may not ask for dependencies. The plan and recording say what is unknown.
            Set<Task> upstream = isolated ? Set.of() : classPathDependencies();
            Set<String> classPath = observeOutputs(upstream, writers, true);
            for (TaskProvider<? extends ProjectEngineTask> start : List.of(plan, prepare, list, mergeParts,
                    preparePart)) {
                if (isPlanned(taskGraph, start)) {
                    Set<String> candidates = new TreeSet<>(classPath);
                    if (!isolated) {
                        candidates.addAll(explicitProducers(start.get(), upstream, writers));
                    }
                    start.get().getClassPathProducers().set(candidates);
                    start.get().getOtherProjectsUnknown().set(isolated);
                }
            }
            // A dependency of the test alone may still be waiting for the plan. Only the test can tell then
            // whether it ran. Keep only names with the task actions, never the task graph.
            Map<Test, Set<String>> late = new HashMap<>();
            if (!isolated) {
                for (Test test : planned) {
                    late.put(test, explicitProducers(test, upstream, writers));
                }
            }
            return late;
        }

        private Set<String> observeWriters(TaskExecutionGraph taskGraph, boolean isolated, List<Test> planned) {
            Set<File> outputs = outputDirs().keySet();
            Set<Task> writers = new HashSet<>();
            Set<Task> before = isolated ? Set.of() : dependencies(List.of(graph.get()), task -> true).keySet();
            // Includes a shared suite compiled by another project, also behind a task that only depends on others.
            writers.addAll(declaredWriters);
            before.stream().filter(task -> !(task instanceof EngineTask) && declaresOutputIn(task, outputs))
                    .forEach(writers::add);
            if (!isolated) {
                requireNoLateWriters(planned, before);
            }
            // By name so that no task outside the graph is configured.
            for (String name : project.getTasks().getNames()) {
                if (!taskGraph.hasTask(project.absoluteProjectPath(name))) {
                    continue;
                }
                Task task = project.getTasks().getByName(name);
                if (!(task instanceof EngineTask) && writes(task, outputs)) {
                    if (!isolated && !before.contains(task)) {
                        throw new GradleException(task.getPath() + " writes to the classes or resources of " + project
                                + ", but the test gate cannot know when. Let the classes task of the source set "
                                + "depend on it. For classes from another project, use that project's classesDirs "
                                + "or declare their producer with builtBy.");
                    }
                    writers.add(task);
                }
            }
            Set<String> names = new TreeSet<>();
            for (Task task : writers) {
                if (isScheduled(task)) {
                    requireErrors(task);
                    if (hasRun(task)) {
                        continue;
                    }
                    String name = taskName(task);
                    names.add(name);
                    CurrentBuild.observe(task, name, current);
                }
            }
            graph.get().getProducers().set(names);
            findUnknownProducers(writers);
            graph.get().getUnknownProducers().set(unknownProducers);
            graph.get().getOtherProjectsUnknown().set(isolated);
            return names;
        }

        /** Tasks of this project are checked by name. These are the others, for example of an included build. */
        private void requireNoLateWriters(List<Test> planned, Set<Task> before) {
            for (Test test : planned) {
                Set<File> directories = test.getTestClassesDirs().getFiles();
                for (Task task : dependencies(List.of(test), task -> true).keySet()) {
                    if (!before.contains(task) && !task.getProject().equals(project)
                            && declaresOutputIn(task, directories)) {
                        throw new GradleException(taskName(task) + " writes to the classes of " + test.getPath()
                                + ", but testGateGraph does not wait for it. " + DECLARE_PRODUCER);
                    }
                }
            }
        }

        /**
         * Each directory on its own: what is known about one says nothing about another. A builder without outputs, such
         * as testClasses, stands for the tasks that it depends on, which are among the writers.
         */
        private void findUnknownProducers(Set<Task> writers) {
            for (Test test : testTasks()) {
                List<String> unknown = test.getTestClassesDirs().getFiles().stream()
                        .filter(directory -> writers.stream()
                                .noneMatch(task -> declaresOutputIn(task, Set.of(directory))))
                        .map(File::getAbsolutePath).sorted().toList();
                if (!unknown.isEmpty()) {
                    unknownProducers.put(test.getPath(), unknown);
                }
            }
        }

        // Only declared class path dependencies tell us which intermediate tasks read the outputs of others.
        private Set<Task> classPathDependencies() {
            Set<Task> roots = new HashSet<>();
            classPathBuilders.values().forEach(roots::addAll);
            Map<Task, Set<? extends Task>> upstream = dependencies(roots, task -> true);
            upstream.forEach((task, direct) -> producerDependencies.put(taskName(task),
                    direct.stream().map(this::taskName).sorted().toList()));
            return upstream.keySet();
        }

        // A plain dependsOn does not say which files it supplies. Check these outputs against the resolved
        // class path at execution time. An unrelated report, even one read by another report, is harmless.
        private Set<String> explicitProducers(Task start, Set<Task> upstream, Set<String> writers) {
            return observeOutputs(dependencies(List.of(start), task -> !upstream.contains(task)).keySet(),
                    writers, false);
        }

        private Set<String> observeOutputs(Set<Task> tasks, Set<String> writers, boolean classPath) {
            Set<String> candidates = new TreeSet<>();
            for (Task task : tasks) {
                if (task instanceof EngineTask || task instanceof Test test && isParticipating(test)
                        || !task.getOutputs().getHasOutput()) {
                    continue;
                }
                if (classPath) {
                    requireErrors(task);
                }
                if (hasRun(task)) {
                    continue;
                }
                String name = taskName(task);
                candidates.add(name);
                if (!producerOutputs.containsKey(name)) {
                    producerOutputs.put(name, outputs(task));
                    if (!writers.contains(name)) {
                        CurrentBuild.observe(task, name, current);
                    }
                }
            }
            return candidates;
        }

        /**
         * A build that has plugins of this one runs the tasks for them before the task graph is ready. They take no
         * condition of ours any more, but what they did is known. If a condition skipped one, nobody can tell any more
         * whether a later one read what it had left, so that is an error.
         */
        private boolean hasRun(Task task) {
            TaskState state = task.getState();
            if (!state.getExecuted()) {
                return false;
            }
            if (state.getSkipped() && !state.getUpToDate() && !state.getNoSource()) {
                throw new GradleException("A condition skipped " + taskName(task) + ", which ran for the plugins of "
                        + "this build before the test gate could observe it. What it left from an earlier build may be "
                        + "tested in the place of the code that is there now. Let the task run.");
            }
            return true;
        }

        private boolean isParticipating(Test test) {
            return test.getProject().equals(project) && isControlled(test);
        }

        private void requireErrors(Task task) {
            if (ignoresErrors(task)) {
                throw new GradleException("The test gate needs " + taskName(task) + " to fail if it cannot compile, "
                        + "but its failOnError is false.");
            }
        }

        /** Scheduled roots and their reachable tasks, each with its direct dependencies. */
        private static Map<Task, Set<? extends Task>> dependencies(Collection<Task> roots, Predicate<Task> follow) {
            Map<Task, Set<? extends Task>> result = new HashMap<>();
            Deque<Task> open = new ArrayDeque<>(roots);
            while (!open.isEmpty()) {
                Task task = open.remove();
                if (result.containsKey(task) || !isScheduled(task)) {
                    continue;
                }
                Set<Task> direct = directDependencies(task);
                result.put(task, direct);
                direct.stream().filter(follow).forEach(open::add);
            }
            return result;
        }

        /** The files and directories that a task declares as its outputs. */
        private static List<String> outputs(Task task) {
            try {
                return task.getOutputs().getFiles().getFiles().stream().map(File::getAbsolutePath).sorted().toList();
            } catch (RuntimeException e) {
                return List.of(CurrentBuild.UNKNOWN);
            }
        }

        /** Also if its outputs are not known yet: it may be one that writes there. */
        private static boolean writes(Task task, Set<File> directories) {
            List<String> files = outputs(task);
            return files.contains(CurrentBuild.UNKNOWN) || overlap(files, directories);
        }

        private static boolean declaresOutputIn(Task task, Set<File> directories) {
            List<String> files = outputs(task);
            return !files.contains(CurrentBuild.UNKNOWN) && overlap(files, directories);
        }

        private static boolean overlap(List<String> files, Set<File> directories) {
            return files.stream().map(Path::of).anyMatch(file -> directories.stream().map(File::toPath)
                    .anyMatch(directory -> file.startsWith(directory) || directory.startsWith(file)));
        }

        private static boolean ignoresErrors(Task task) {
            return task instanceof JavaCompile java && !java.getOptions().isFailOnError()
                    || task instanceof GroovyCompile groovy && !(groovy.getOptions().isFailOnError()
                            && groovy.getGroovyOptions().isFailOnError());
        }

        /**
         * Archives that this build makes of the project and that the recorder cannot look into, unlike the jars of
         * the source sets. By name and only from the task graph, so that no archive task is configured for this: an
         * archive that is on a test class path together with its task is in the graph.
         */
        private Set<File> otherArchives(TaskExecutionGraph taskGraph) {
            Set<File> result = new HashSet<>();
            for (String name : project.getTasks().withType(AbstractArchiveTask.class).getNames()) {
                if (taskGraph.hasTask(project.absoluteProjectPath(name))
                        && project.getTasks().getByName(name) instanceof AbstractArchiveTask archive
                        && archive.getArchiveFile().isPresent()) {
                    result.add(archive.getArchiveFile().get().getAsFile());
                }
            }
            result.removeAll(ownJars().keySet());
            return result;
        }

        private File marker(Test test) {
            return file("executions/" + test.getName() + ".txt").get().getAsFile();
        }

        /** Where a test task notes every result with the test class that ran it: next to its marker. */
        private Provider<RegularFile> owners(Test test) {
            return file("executions/" + test.getName() + ".owners.json");
        }

        /** Where a test task keeps copies of its reports, which no other task can replace. */
        private Provider<Directory> reports(Test test) {
            return output.map(directory -> directory.dir("reports/" + test.getName()));
        }
    }
}
