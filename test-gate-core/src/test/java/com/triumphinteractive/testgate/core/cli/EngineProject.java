package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.JunitXmlReports;
import com.triumphinteractive.testgate.core.coverage.Ledger;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.TemporaryRepository;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

/** A compiled Java project in a Git repository, and requests for it. */
final class EngineProject {

    final TemporaryRepository repo;
    final Path root;
    final Map<String, String> environment = new HashMap<>();
    final Map<String, Object> toolchain = new TreeMap<>(Map.of("java", "21"));
    final Map<String, Object> policy = new TreeMap<>();
    final List<String> gateFiles = new ArrayList<>();
    final List<String> otherGateFiles = new ArrayList<>();
    final Map<String, String> discovery = new TreeMap<>(Map.of("excludes", "[]"));
    final List<String> excluded = new ArrayList<>();
    /** What the patterns of the second task leave out in addition. */
    final List<String> excludedFromSecond = new ArrayList<>();
    final List<String> classpath = new ArrayList<>(List.of("junit.jar 1", "library.jar 2"));
    /** The path of the only test task. A test can rename it after the baseline was recorded. */
    String task = ":test";
    /** Class directories of libraries that the tests compile and run against. */
    final List<Path> libraries = new ArrayList<>();
    final List<String> mainClassDirs = new ArrayList<>(List.of("build/classes/main"));
    /** The member {@code testClasspath} of a plan request, or {@code null} to leave it out as an older plugin does. */
    List<String> testClasspath;
    /** Repository-relative source directories. A test can add one, for example for generated sources. */
    final List<String> mainSourceDirs = new ArrayList<>(List.of("src/main/java"));
    final List<String> testSourceDirs = new ArrayList<>(List.of("src/test/java"));
    /** Repository-relative resource directories. A test can add one, for example for a file that the build writes. */
    final List<String> mainResourceDirs = new ArrayList<>(List.of("src/main/resources"));
    /**
     * The path of a second test task, or {@code null}. Its sources are in {@link #SECOND_SOURCES}, its classes in
     * {@code build/classes/it}, its results in {@code build/itresults}, and its marker is {@code build/itmarker}.
     */
    String secondTask;
    boolean splitByTag;
    /** The class path of the second task in a plan request; that of the first task if {@code null}. */
    List<String> secondTestClasspath;
    String output;
    String errors;
    /** Report directory to the results of a real run that its reports are from. */
    private final Map<String, List<Ran>> ran = new HashMap<>();
    /** Report directory to results of reports that a test wrote, where the reported class did not run on its own. */
    private final Map<String, List<Ran>> owned = new HashMap<>();

    EngineProject(Path root) throws Exception {
        this.root = root;
        this.repo = new TemporaryRepository(root);
        for (String name : List.of("baseline/coverage.json", "baseline/graph.json", "baseline/receipt.json",
                "killswitch.json", "killswitch-audit.log")) {
            gateFiles.add(path(".test-gate/" + name));
        }
        policy.putAll(Map.of("alwaysFullRun", List.of(), "disabledRules", List.of(), "ignored", List.of(),
                "escalateOnBootSetTouch", true, "bodyChanges", "recorded", "enforceAppendOnlyTestEdits", true,
                "canaries", List.of(), "sourceReadingTests", Map.of()));
    }

    /** A project in {@code root} with the files of {@code template}, which {@link #createWithBaseline} made. */
    static EngineProject copyOf(Path template, Path root) throws Exception {
        try (Stream<Path> files = Files.walk(template)) {
            for (Path file : files.toList()) {
                Files.copy(file, root.resolve(template.relativize(file).toString()));
            }
        }
        return new EngineProject(root);
    }

    /** Two production classes with one test each, and a recorded baseline that is not committed yet. */
    void createWithBaseline() throws Exception {
        repo.write(".gitignore", "build/\n");
        repo.write("README.md", "# Sample\n");
        repo.write("src/main/java/p/Adder.java", adder("a + b"));
        repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        repo.write("src/test/java/p/AdderTest.java", test("Adder", "one", "new Adder().add(1, 2);"));
        repo.write("src/test/java/p/UpperTest.java", test("Upper", "one", "new Upper().of(\"x\");"));
        repo.commit();
        graph();
        report("AdderTest", "one()");
        report("UpperTest", "one()");
        shard("Adder", "Upper");
        expect(0, "merge", mergeRequest());
    }

    /** Writes what the recorder would: every test ran the class that it is named after. */
    void shard(String... subjects) throws IOException {
        Map<String, Object> classes = new TreeMap<>();
        Map<String, Object> tests = new TreeMap<>();
        for (String subject : subjects) {
            classes.put("p/" + subject, Digests.sha256(root.resolve("build/classes/main/p/" + subject + ".class")));
            tests.put("p." + subject + "Test", List.of("p/" + subject));
        }
        Map<String, Object> shard = new TreeMap<>(Map.of("schemaVersion", 2, "task", task, "complete", true,
                "uncertain", List.of(), "classes", classes, "boot", Map.of(), "initialized", List.of(), "tests", tests));
        shard.put("contextTests", List.of());
        shard.put("compilingTests", List.of());
        shard.put("stats", Map.of("boots", 0, "evictions", 0, "gapFlushes", 0, "millis", 1));
        CanonicalJson.writeFile(root.resolve("build/shards/worker-1-1.json"), shard);
        repo.write("build/recorded", "recording\n");
    }

    /**
     * Writes what the recorder would for test classes of the package {@code p} that ran classes of it.
     *
     * @param tests simple name of a test class to the simple names of production classes
     */
    void shard(Map<String, List<String>> tests) throws IOException {
        shard("Adder", "Upper");
        Map<String, Object> shard = new TreeMap<>(json("build/shards/worker-1-1.json"));
        Map<String, Object> recorded = new TreeMap<>();
        tests.forEach((test, classes) -> recorded.put("p." + test, classes.stream().map(name -> "p/" + name).toList()));
        shard.put("tests", recorded);
        CanonicalJson.writeFile(root.resolve("build/shards/worker-1-1.json"), shard);
    }

    /** The codes of the escalations of a selection, in their order. */
    static List<String> codes(Map<String, Object> selection) {
        List<String> codes = new ArrayList<>();
        for (Object reason : CanonicalJson.array(selection.get("escalations"), "escalations")) {
            codes.add((String) CanonicalJson.object(reason, "reason").get("code"));
        }
        return codes;
    }

    static String adder(String expression) {
        return "package p;\npublic class Adder {\n    public int add(int a, int b) { return " + expression + "; }\n}\n";
    }

    static String test(String subject, String method, String body) {
        return "package p;\nimport org.junit.jupiter.api.Test;\nclass " + subject + "Test {\n    @Test void " + method
                + "() { " + body + " }\n}\n";
    }

    static final String UPPER_TEST = "src/test/java/p/UpperTest.java";
    static final String SECOND_SOURCES = "src/integrationTest/java";
    static final String OWNERS = "build/owners.json";
    static final String SECOND_OWNERS = "build/itowners.json";

    /** Makes UpperTest a test that passes for real, and records a baseline with it. */
    void recordUpperTest(String source) throws Exception {
        repo.write(UPPER_TEST, source);
        repo.commit();
        graph();
        Throwable failure = runTest("UpperTest");
        if (failure != null) {
            throw new AssertionError("UpperTest fails before any change", failure);
        }
        shard("Adder", "Upper");
        expect(0, "merge", mergeRequest());
        Map<String, Object> selected = CanonicalJson.object(plan().get("selectedTests"), "selectedTests");
        if (!selected.values().stream().allMatch(List.of()::equals)) {
            throw new AssertionError("Nothing changed, but the plan selects " + selected);
        }
    }

    /** Compiles the edit, proves that UpperTest fails with it for real, and plans. */
    Map<String, Object> planAfterUpperTestBroke(String failure) throws Exception {
        graph();
        Throwable thrown = runTest("UpperTest");
        if (!(thrown instanceof AssertionError) || !thrown.getMessage().contains(failure)) {
            throw new AssertionError("UpperTest should fail with '" + failure + "'", thrown);
        }
        return plan();
    }

    /**
     * Compiles a library that the project does not build, as a jar on the class path of the tests would be.
     *
     * @param sources file name to content, in pairs
     * @return its class directory
     */
    Path library(String name, String... sources) throws IOException {
        Path directory = root.resolve("build/libraries/" + name);
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < sources.length; i += 2) {
            files.add(repo.write("build/libraries/" + name + "-sources/" + sources[i], sources[i + 1]));
        }
        compile(files, Files.createDirectories(directory), System.getProperty("java.class.path"));
        libraries.add(directory);
        return directory;
    }

    /**
     * Runs the method {@code one} of a compiled test class of the package {@code p} for real, with the classes of the
     * project on the class path.
     *
     * @return what the test threw, or {@code null} if it passed
     */
    Throwable runTest(String simpleName) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        List<URL> classes = new ArrayList<>(List.of(root.resolve("build/classes/main").toUri().toURL(),
                root.resolve("build/classes/test").toUri().toURL()));
        for (Path library : libraries) {
            classes.add(library.toUri().toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(classes.toArray(URL[]::new), before)) {
            thread.setContextClassLoader(loader);
            Class<?> type = loader.loadClass("p." + simpleName);
            Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Method test = type.getDeclaredMethod("one");
            test.setAccessible(true);
            test.invoke(constructor.newInstance());
            return null;
        } catch (InvocationTargetException e) {
            return e.getCause();
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    /**
     * Runs compiled test classes of the package {@code p} with the JUnit Platform, each one by its name, as a test
     * task does for the class files that it keeps.
     *
     * @return the class and the name of every test that ran, as a report has them, with {@code !} before a failed one
     */
    List<String> launch(String... simpleNames) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        List<String> results = new ArrayList<>();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.resolve("build/classes/main").toUri().toURL(),
                root.resolve("build/classes/test").toUri().toURL()}, before)) {
            thread.setContextClassLoader(loader);
            List<ClassSelector> selectors = new ArrayList<>();
            for (String name : simpleNames) {
                selectors.add(DiscoverySelectors.selectClass(loader.loadClass("p." + name)));
            }
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().selectors(selectors).build(),
                    new TestExecutionListener() {
                        @Override
                        public void executionFinished(TestIdentifier test, TestExecutionResult result) {
                            if (test.isTest() && test.getSource().orElse(null) instanceof MethodSource method) {
                                results.add((result.getStatus() == TestExecutionResult.Status.SUCCESSFUL ? "" : "!")
                                        + method.getClassName() + " " + test.getDisplayName());
                            }
                        }
                    });
        } finally {
            thread.setContextClassLoader(before);
        }
        return results.stream().sorted().toList();
    }

    /**
     * Runs the tests of compiled class directories with the JUnit Platform, as a test task with a tag filter does.
     *
     * @param slow        whether to run only tests with the tag {@code slow}, or all others
     * @param directories below {@code build/classes}
     */
    TestExecutionSummary launchTagged(boolean slow, String... directories) throws Exception {
        Set<Path> roots = new LinkedHashSet<>();
        List<URL> urls = new ArrayList<>(List.of(root.resolve("build/classes/main").toUri().toURL()));
        for (String directory : directories) {
            Path classes = root.resolve("build/classes/" + directory);
            roots.add(classes);
            urls.add(classes.toUri().toURL());
        }
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), previous)) {
            thread.setContextClassLoader(loader);
            SummaryGeneratingListener listener = new SummaryGeneratingListener();
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                    .selectors(DiscoverySelectors.selectClasspathRoots(roots))
                    .filters(slow ? TagFilter.includeTags("slow") : TagFilter.excludeTags("slow")).build(), listener);
            return listener.getSummary();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * One result of a run of the JUnit Platform, as Gradle passes it to a listener.
     *
     * @param classes    the class descriptors that it is in, from the outermost one to the one that a report names
     * @param method     the descriptor of the method above its invocations
     * @param name       the display name, as in a report
     * @param descriptor what Gradle calls the name of a container that ended without a child, or {@code null} for a
     *                   test. It is the last of {@code classes} if the container is that class
     */
    record Ran(List<String> classes, String name, String descriptor, boolean skipped, boolean failed,
            String method) {

        Ran(List<String> classes, String name, String descriptor, boolean skipped, boolean failed) {
            this(classes, name, descriptor, skipped, failed, descriptor == null ? name : descriptor);
        }

        /** The top-level class that JUnit ran, which is what the recorder writes into a shard. */
        String runner() {
            return TestOwners.topLevel(classes.getFirst());
        }

        String reportedClass() {
            return classes.getLast();
        }

        boolean isClass() {
            return reportedClass().equals(descriptor);
        }
    }

    /**
     * Runs the tests of compiled class directories with the JUnit Platform, as a test task does, and says for every
     * result which classes it ran in. The events become results as Gradle does it: what a skipped or an aborted
     * container did not start is skipped with it, and a container without a child is a result of its own.
     *
     * @param includeTag  the only tag to run, or {@code null}
     * @param excludeTag  a tag to leave out, or {@code null}
     * @param directories below {@code build/classes}
     */
    List<Ran> launchTask(String includeTag, String excludeTag, String... directories) throws Exception {
        Set<Path> roots = new LinkedHashSet<>();
        List<URL> urls = new ArrayList<>(List.of(root.resolve("build/classes/main").toUri().toURL()));
        for (Path library : libraries) {
            urls.add(library.toUri().toURL());
        }
        for (String directory : directories) {
            Path classes = root.resolve("build/classes/" + directory);
            if (Files.exists(classes)) {
                roots.add(classes);
                urls.add(classes.toUri().toURL());
            }
        }
        GradleEvents events = new GradleEvents();
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), previous)) {
            thread.setContextClassLoader(loader);
            LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request()
                    .selectors(DiscoverySelectors.selectClasspathRoots(roots));
            if (includeTag != null) {
                request.filters(TagFilter.includeTags(includeTag));
            }
            if (excludeTag != null) {
                request.filters(TagFilter.excludeTags(excludeTag));
            }
            LauncherFactory.create().execute(request.build(), events);
        } finally {
            thread.setContextClassLoader(previous);
        }
        if (!events.failed.isEmpty()) {
            throw new AssertionError(events.failed);
        }
        return events.results.stream().sorted(Comparator.comparing(Ran::toString)).toList();
    }

    /** Results as Gradle 9.9.4 makes them from the events of the JUnit Platform. */
    private static final class GradleEvents implements TestExecutionListener {

        private final List<Ran> results = new ArrayList<>();
        private final List<String> failed = new ArrayList<>();
        private final Set<UniqueId> seen = new HashSet<>();
        private final Set<UniqueId> withChildren = new HashSet<>();
        private TestPlan plan;

        @Override
        public void testPlanExecutionStarted(TestPlan testPlan) {
            plan = testPlan;
        }

        @Override
        public void executionStarted(TestIdentifier test) {
            seen.add(test.getUniqueIdObject());
            test.getParentIdObject().ifPresent(withChildren::add);
        }

        @Override
        public void executionFinished(TestIdentifier test, TestExecutionResult result) {
            if (result.getStatus() == TestExecutionResult.Status.FAILED) {
                failed.add(test.getUniqueId() + " " + result);
            }
            end(test, result.getStatus() == TestExecutionResult.Status.ABORTED);
        }

        @Override
        public void executionSkipped(TestIdentifier test, String reason) {
            executionStarted(test);
            end(test, true);
        }

        private void end(TestIdentifier test, boolean skipped) {
            if (skipped) {
                for (TestIdentifier child : plan.getChildren(test)) {
                    if (!seen.contains(child.getUniqueIdObject())) {
                        executionSkipped(child, null);
                    }
                }
            }
            List<String> classes = new ArrayList<>();
            String method = test.getLegacyReportingName();
            for (TestIdentifier level = test; level != null; level = plan.getParent(level).orElse(null)) {
                if (isClass(level)) {
                    classes.addFirst(((ClassSource) level.getSource().orElseThrow()).getClassName());
                } else if (classes.isEmpty() && level.getSource().orElse(null) instanceof MethodSource) {
                    method = level.getLegacyReportingName();
                }
            }
            if (test.isTest()) {
                results.add(new Ran(classes, test.getDisplayName(), null, skipped, false, method));
            } else if (!classes.isEmpty() && !withChildren.contains(test.getUniqueIdObject())) {
                // Gradle calls a class a success, also if it is disabled.
                results.add(new Ran(classes, test.getDisplayName(), isClass(test) ? classes.getLast()
                        : test.getLegacyReportingName(), skipped && !isClass(test), false));
            }
        }

        private static boolean isClass(TestIdentifier test) {
            return test.getSource().orElse(null) instanceof ClassSource
                    && !test.getUniqueIdObject().getLastSegment().getType().endsWith("-invocation");
        }
    }

    /**
     * Writes the reports of a test task for the results of a run, as Gradle does: one file for a class, and for a class
     * that several classes ran either one file for each of them, as Gradle 9.9.4 does, or one for all of them, as
     * Gradle 9.0.0 does. The two also differ in what they write for a container without a child. The test owners of the
     * task will have the same results.
     *
     * @param directory  {@code build/results} or {@code build/itresults}
     * @param filePerRun whether to write the files of Gradle 9.9.4
     */
    void report(String directory, List<Ran> results, boolean filePerRun) throws IOException {
        Map<String, Map<String, List<String>>> byClass = new TreeMap<>();
        for (Ran one : results) {
            String reportedClass = one.reportedClass();
            String name = one.name();
            if (one.isClass()) {
                reportedClass = one.classes().size() > 1 ? one.classes().get(one.classes().size() - 2)
                        : "Gradle Test Run " + (directory.equals("build/results") ? task : secondTask);
            }
            if (one.descriptor() != null && !filePerRun) {
                if (one.isClass() || !one.skipped()) {
                    continue;
                }
                name = one.descriptor();
            }
            byClass.computeIfAbsent(reportedClass, key -> new TreeMap<>())
                    .computeIfAbsent(filePerRun ? one.runner() : "", key -> new ArrayList<>())
                    .add((one.skipped() ? "?" : one.failed() ? "!" : "") + name);
        }
        for (Map.Entry<String, Map<String, List<String>>> ofClass : byClass.entrySet()) {
            String test = ofClass.getKey();
            int run = 0;
            for (List<String> methods : ofClass.getValue().values()) {
                run++;
                reportOf(directory, "TEST-" + test.replace(':', '-') + (ofClass.getValue().size() == 1 ? "" : "-" + run)
                        + ".xml", test, methods.toArray(String[]::new));
            }
        }
        ran.put(directory, List.copyOf(results));
    }

    /**
     * Says which class ran results of reports that a test writes itself. Without this, a reported class ran on its
     * own, or in the classes that it is nested in.
     *
     * @param testClass     simple name of the class of the package {@code p} that ran the results
     * @param reportedClass simple name of the class that the reports name for them
     * @param methods       as for {@link #reportSecond}
     */
    void owner(String testClass, String reportedClass, String... methods) {
        ownerIn("build/results", testClass, reportedClass, methods);
    }

    void ownerSecond(String testClass, String reportedClass, String... methods) {
        ownerIn("build/itresults", testClass, reportedClass, methods);
    }

    private void ownerIn(String directory, String testClass, String reportedClass, String... methods) {
        for (String method : methods) {
            boolean skipped = method.startsWith("?");
            boolean failed = method.startsWith("!");
            owned.computeIfAbsent(directory, key -> new ArrayList<>()).add(new Ran(List.of("p." + testClass,
                    "p." + reportedClass), skipped || failed ? method.substring(1) : method, null, skipped, failed));
        }
    }

    /** The test owners of both tasks for the reports that are there now, with the ids of their markers. */
    private void writeOwners(String marker, String secondMarker) throws IOException {
        writeOwners(OWNERS, task, "build/results", marker);
        if (secondTask != null) {
            writeOwners(SECOND_OWNERS, secondTask, "build/itresults", secondMarker);
        }
    }

    private void writeOwners(String file, String ofTask, String directory, String marker) throws IOException {
        Files.deleteIfExists(root.resolve(file));
        if (!Files.exists(root.resolve(marker))) {
            return;
        }
        Ledger ledger = new Ledger();
        for (Ran one : ran.getOrDefault(directory, owned.getOrDefault(directory, List.of()))) {
            int skipped = one.skipped() ? 1 : 0;
            if (one.descriptor() == null) {
                ledger.tests(one.classes(), one.name(), one.method(), 1 - skipped, skipped,
                        one.failed() ? 1 : 0);
            } else {
                ledger.childless(one.classes(), one.name(), one.descriptor(), 1 - skipped, skipped, 0);
            }
        }
        if (!ran.containsKey(directory) && Files.isDirectory(root.resolve(directory))) {
            ledger.addReports(JunitXmlReports.read(root.resolve(directory)));
        }
        ledger.write(root.resolve(file), ofTask, Files.readString(root.resolve(marker)).strip());
    }

    /**
     * Writes what the recorder would for results of the package {@code p}: every class that ran a test ran the class
     * Upper, and AdderTest ran Adder, and each one the classes of its tests.
     *
     * @param second the results of the second task, or {@code null} if there is none
     */
    void shards(List<Ran> first, List<Ran> second) throws IOException {
        shard("Adder", "Upper");
        writeShard("build/shards/worker-1-1.json", task, first);
        if (second != null) {
            writeShard("build/shards/worker-2-1.json", secondTask, second);
            repo.write("build/itrecorded", "recording\n");
        }
    }

    private void writeShard(String file, String ofTask, List<Ran> results) throws IOException {
        Map<String, Object> shard = new TreeMap<>(json("build/shards/worker-1-1.json"));
        Map<String, Object> digests = new TreeMap<>();
        Map<String, Set<String>> tests = new TreeMap<>();
        for (Ran one : results) {
            Set<String> classes = tests.computeIfAbsent(one.runner(), key -> new TreeSet<>());
            classes.add(one.runner().equals("p.AdderTest") ? "p/Adder" : "p/Upper");
            one.classes().forEach(name -> classes.add(name.replace('.', '/')));
        }
        Map<String, Object> covered = new TreeMap<>();
        for (Map.Entry<String, Set<String>> ofTest : tests.entrySet()) {
            List<String> ofProject = new ArrayList<>();
            for (String name : ofTest.getValue()) {
                for (String set : List.of("main", "test", "it")) {
                    Path classFile = root.resolve("build/classes/" + set + "/" + name + ".class");
                    if (Files.exists(classFile)) {
                        digests.put(name, Digests.sha256(classFile));
                        ofProject.add(name);
                        break;
                    }
                }
            }
            covered.put(ofTest.getKey(), ofProject);
        }
        shard.put("task", ofTask);
        shard.put("classes", digests);
        shard.put("tests", covered);
        CanonicalJson.writeFile(root.resolve(file), shard);
    }

    /** Puts the files below {@code src} back to the commit, and compiles them. */
    void restoreSources() throws Exception {
        repo.git("checkout", "-q", "--", "src");
        repo.git("clean", "-q", "-f", "-d", "--", "src");
        graph();
    }

    void graph() throws Exception {
        compile();
        expect(0, "graph", graphRequest());
    }

    Map<String, Object> graphRequest() {
        Map<String, Object> request = with("output", path("build/graph.json"));
        request.put("gateFiles", gateFiles);
        return request;
    }

    Map<String, Object> planRequest() throws IOException {
        Map<String, Object> request = with("mode", "authoritative");
        request.put("forceFull", false);
        request.put("baseRef", "origin/main");
        request.put("headGraph", path("build/graph.json"));
        request.put("baseline", new TreeMap<>(Map.of("coverage", path(".test-gate/baseline/coverage.json"), "graph",
                path(".test-gate/baseline/graph.json"), "receipt", path(".test-gate/baseline/receipt.json"),
                "requireSealed", true)));
        request.put("toolchain", toolchain);
        request.put("testTasks", testTasks());
        request.put("candidates", candidates());
        request.put("policy", policy);
        request.put("killSwitch", path(".test-gate/killswitch.json"));
        request.put("auditLog", path(".test-gate/killswitch-audit.log"));
        request.put("otherGateFiles", otherGateFiles);
        request.put("output", path("build/selection.json"));
        if (testClasspath != null) {
            Map<String, Object> ofTasks = new TreeMap<>(Map.of(task, testClasspath));
            if (secondTask != null) {
                ofTasks.put(secondTask, secondTestClasspath == null ? testClasspath : secondTestClasspath);
            }
            request.put("testClasspath", ofTasks);
        }
        return request;
    }

    Map<String, Object> mergeRequest() throws IOException {
        writeOwners("build/recorded", "build/itrecorded");
        Map<String, Object> request = with("headGraph", path("build/graph.json"));
        recordingPolicy(request);
        request.put("gateFiles", gateFiles);
        request.put("shards", path("build/shards"));
        request.put("junitXml", ofTasks("build/results", "build/itresults"));
        request.put("testOwners", ofTasks(OWNERS, SECOND_OWNERS));
        request.put("recordingId", "recording");
        // The second task ran no tests while the baseline was recorded.
        request.put("executions", ofTasks("build/recorded", "build/itrecorded"));
        request.put("testTasks", testTasks());
        request.put("candidates", candidates());
        request.put("toolchain", toolchain);
        request.put("outputCoverage", path(".test-gate/baseline/coverage.json"));
        request.put("outputGraph", path(".test-gate/baseline/graph.json"));
        request.put("outputReceipt", path(".test-gate/baseline/receipt.json"));
        return request;
    }

    /** Test task to the class files in its class directories, without the excluded classes. */
    Map<String, Object> candidates() throws IOException {
        Map<String, Object> result = new TreeMap<>();
        Map<String, Object> directories = CanonicalJson.object(CanonicalJson.object(
                with("project", "").get("project"), "project").get("testClassDirs"), "testClassDirs");
        for (Map.Entry<String, Object> entry : directories.entrySet()) {
            Set<String> names = new TreeSet<>();
            List<String> excluded = excludedFrom(entry.getKey());
            for (String directory : CanonicalJson.strings(entry.getValue(), entry.getKey())) {
                if (Files.isDirectory(Path.of(directory))) {
                    Path classes = Path.of(directory).toRealPath();
                    try (Stream<Path> files = Files.walk(classes)) {
                        files.filter(Files::isRegularFile)
                                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                                .filter(name -> !excluded.contains(name.replace(".class", "").replace('/', '.')))
                                .forEach(names::add);
                    }
                }
            }
            result.put(entry.getKey(), List.copyOf(names));
        }
        return result;
    }

    private List<String> excludedFrom(String testTask) {
        List<String> names = new ArrayList<>(excluded);
        if (testTask.equals(secondTask)) {
            names.addAll(excludedFromSecond);
        }
        return names;
    }

    private Map<String, Object> testTasks() {
        Map<String, Object> tasks = new TreeMap<>(Map.of(task,
                Map.of("discovery", discovery, "excluded", excluded, "classpath", classpath)));
        if (secondTask != null) {
            tasks.put(secondTask, Map.of("discovery", splitByTag ? Map.of("includeTags", "[slow]") : discovery,
                    "excluded", excludedFrom(secondTask), "classpath", classpath));
        }
        return tasks;
    }

    /** A path for the test task, and another one for the second task if there is one. */
    private Map<String, Object> ofTasks(String first, String second) {
        Map<String, Object> paths = new TreeMap<>(Map.of(task, path(first)));
        if (secondTask != null) {
            paths.put(secondTask, path(second));
        }
        return paths;
    }

    Map<String, Object> verifyRequest() throws IOException {
        writeOwners("build/marker", "build/itmarker");
        Map<String, Object> request = with("selection", path("build/selection.json"));
        recordingPolicy(request);
        request.put("headGraph", path("build/graph.json"));
        request.put("baselineGraph", path(".test-gate/baseline/graph.json"));
        request.put("baselineCoverage", path(".test-gate/baseline/coverage.json"));
        request.put("junitXml", ofTasks("build/results", "build/itresults"));
        request.put("testOwners", ofTasks(OWNERS, SECOND_OWNERS));
        request.put("executions", ofTasks("build/marker", "build/itmarker"));
        request.put("toolchain", toolchain);
        request.put("killSwitch", path(".test-gate/killswitch.json"));
        request.put("auditLog", path(".test-gate/killswitch-audit.log"));
        request.put("otherGateFiles", otherGateFiles);
        request.put("tripOnMissedFailure", true);
        request.put("infrastructureFailures", List.of());
        request.put("output", path("build/receipt.json"));
        return request;
    }

    private void recordingPolicy(Map<String, Object> request) {
        if (policy.containsKey("perCallCallbacks")) {
            request.put("policy", Map.of("perCallCallbacks", policy.get("perCallCallbacks")));
        }
    }

    Map<String, Object> checkReceiptRequest() {
        Map<String, Object> request = with("receipt", path("build/receipt.json"));
        request.put("selection", path("build/selection.json"));
        request.put("requireSealed", false);
        request.put("head", null);
        request.put("allowDirty", false);
        request.put("modes", List.of("authoritative"));
        return request;
    }

    /** Plans, and returns the selection. */
    Map<String, Object> plan() throws Exception {
        expect(0, "plan", planRequest());
        return json("build/selection.json");
    }

    /** Pretends that the test task ran for the current plan; the results come from {@link #report}. */
    void clearResults() throws Exception {
        for (String directory : List.of("build/results", "build/itresults")) {
            Path results = root.resolve(directory);
            if (Files.exists(results)) {
                try (Stream<Path> files = Files.list(results)) {
                    for (Path file : files.toList()) {
                        Files.delete(file);
                    }
                }
            }
        }
        repo.write("build/marker", json("build/selection.json").get("planId") + "\n");
        if (secondTask != null) {
            repo.write("build/itmarker", json("build/selection.json").get("planId") + "\n");
        }
        ran.clear();
        owned.clear();
    }

    void report(String test, String... methods) throws IOException {
        reportIn("build/results", test, methods);
    }

    /** A result of the second task. A method that begins with {@code !} failed, one with {@code ?} was skipped. */
    void reportSecond(String test, String... methods) throws IOException {
        reportIn("build/itresults", test, methods);
    }

    /**
     * One of several results of a class, as Gradle 9.9.4 writes them when test classes inherit a {@code @Nested}
     * class: {@code TEST-p.Base$Cases-1.xml} for the first class that ran it, {@code -2} for the second. Gradle 9.0.0
     * writes one file with all of them, which {@link #report} does.
     */
    void reportRun(int run, String test, String... methods) throws IOException {
        reportOf("build/results", "TEST-p." + test + "-" + run + ".xml", "p." + test, methods);
    }

    private void reportIn(String directory, String test, String... methods) throws IOException {
        reportOf(directory, "TEST-p." + test + ".xml", "p." + test, methods);
    }

    private void reportOf(String directory, String file, String test, String... methods) throws IOException {
        StringBuilder xml = new StringBuilder("<testsuite name=\"" + test + "\">\n");
        for (String method : methods) {
            boolean failed = method.startsWith("!");
            boolean skipped = method.startsWith("?");
            xml.append("<testcase name=\"").append((failed || skipped ? method.substring(1) : method)
                            .replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;"))
                    .append("\" classname=\"").append(test).append("\">")
                    .append(failed ? "<failure/>" : skipped ? "<skipped/>" : "").append("</testcase>\n");
        }
        repo.write(directory + "/" + file, xml.append("</testsuite>\n").toString());
    }

    void expect(int exitCode, String command, Map<String, Object> request) throws Exception {
        Path file = root.resolve("build/request.json");
        CanonicalJson.writeFile(file, request);
        int actual = run(command, "--request", file.toString());
        if (actual != exitCode) {
            throw new AssertionError(command + " returned " + actual + "\n" + output + errors);
        }
    }

    void expectRefusedReceipt(String problem) throws Exception {
        expect(2, "verify", verifyRequest());
        if (!errors.contains(problem)) {
            throw new AssertionError(errors);
        }
        Map<String, Object> check = checkReceiptRequest();
        check.put("allowDirty", true);
        expect(2, "check-receipt", check);
        if (!errors.contains("RECEIPT_NOT_PASSED")) {
            throw new AssertionError(errors);
        }
    }

    /** A run that ends before anything is compared: there is no receipt, also none of an earlier run. */
    void expectNoReceipt(String problem) throws Exception {
        expect(2, "verify", verifyRequest());
        if (!errors.contains(problem)) {
            throw new AssertionError(errors);
        }
        String refused = errors;
        Map<String, Object> check = checkReceiptRequest();
        check.put("allowDirty", true);
        expect(2, "check-receipt", check);
        if (!errors.contains("RECEIPT_MISSING")) {
            throw new AssertionError(errors);
        }
        errors = refused;
    }

    int run(String... arguments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exitCode = Main.run(arguments, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                Clock.fixed(Instant.parse("2030-01-02T03:04:05Z"), ZoneOffset.UTC));
        output = out.toString(StandardCharsets.UTF_8);
        errors = err.toString(StandardCharsets.UTF_8);
        return exitCode;
    }

    Map<String, Object> json(String path) throws IOException {
        return CanonicalJson.readFile(root.resolve(path));
    }

    String path(String relative) {
        return root.resolve(relative).toString();
    }

    Map<String, Object> with(String member, Object value) {
        Map<String, Object> request = new TreeMap<>();
        request.put("schemaVersion", 1);
        request.put(member, value);
        Map<String, Object> project = new TreeMap<>();
        project.put("repoRoot", root.toString());
        project.put("projectDir", root.toString());
        project.put("mainClassDirs", mainClassDirs.stream().map(this::path).toList());
        Map<String, Object> testClassDirs = new TreeMap<>(Map.of(task, List.of(path("build/classes/test"))));
        List<String> testSources = new ArrayList<>(testSourceDirs);
        if (secondTask != null) {
            testClassDirs.put(secondTask, splitByTag ? List.of(path("build/classes/test"), path("build/classes/it"))
                    : List.of(path("build/classes/it")));
            testSources.add(SECOND_SOURCES);
        }
        project.put("testClassDirs", testClassDirs);
        project.put("mainSourceDirs", mainSourceDirs.stream().map(this::path).toList());
        project.put("testSourceDirs", testSources.stream().map(this::path).toList());
        project.put("mainResourceDirs", mainResourceDirs.stream().map(this::path).toList());
        project.put("testResourceDirs", List.of(path("src/test/resources")));
        project.put("adapters", List.of());
        request.put("project", project);
        return request;
    }

    private void compile() throws IOException {
        Path classes = root.resolve("build/classes");
        if (Files.exists(classes)) {
            try (Stream<Path> files = Files.walk(classes)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
        String separator = System.getProperty("path.separator");
        StringBuilder classPath = new StringBuilder(System.getProperty("java.class.path"));
        libraries.forEach(library -> classPath.append(separator).append(library));
        compile(mainSourceDirs, "main", classPath.toString());
        String withMain = classes.resolve("main") + separator + classPath;
        compile(testSourceDirs, "test", withMain);
        if (secondTask != null && Files.exists(root.resolve(SECOND_SOURCES))) {
            compile(List.of(SECOND_SOURCES), "it", withMain);
        }
    }

    private void compile(List<String> sourceDirs, String set, String classPath) throws IOException {
        List<Path> sources = new ArrayList<>();
        for (String dir : sourceDirs) {
            try (Stream<Path> files = Files.walk(root.resolve(dir))) {
                sources.addAll(files.filter(file -> file.toString().endsWith(".java")).toList());
            }
        }
        compile(sources, Files.createDirectories(root.resolve("build/classes/" + set)), classPath);
    }

    private static void compile(List<Path> sources, Path output, String classPath) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StringWriter messages = new StringWriter();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, null)) {
            List<String> options = List.of("-proc:none", "-d", output.toString(), "-cp", classPath);
            if (!compiler.getTask(messages, manager, null, options, null, manager.getJavaFileObjectsFromPaths(sources))
                    .call()) {
                throw new IllegalStateException(messages.toString());
            }
        }
    }
}
