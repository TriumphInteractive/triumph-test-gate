package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.CoverageException;
import com.triumphinteractive.testgate.core.coverage.CoverageMerger;
import com.triumphinteractive.testgate.core.coverage.JunitXmlReports;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.json.CanonicalJson;

/** Runs the classes of the {@code samples} source set in a JVM of their own, with the packaged agent. */
@Execution(ExecutionMode.CONCURRENT)
class EndToEndTest {

    private static final Set<String> IN_SPEC_SUITE = Set.of("InShared", "InSetupSpec", "InSetup", "InFeature",
            "InIteration", "InCleanupSpec", "InBaseSetupSpec", "BaseSpec", "FirstSpec", "InStepShared",
            "InStepSetupSpec", "InStep", "StepSpec", "InSecond", "SecondTest");

    @TempDir
    Path directory;

    private final List<String> jvmOptions = new ArrayList<>();
    private boolean attachAgent = true;
    private String output;
    private int exitCode;

    @ParameterizedTest
    @ValueSource(strings = {"sample.libraries", "sample.nextLibraries"})
    void jupiterLifecycleBelongsToTheTopLevelClass(String libraries) throws Exception {
        run(libraries, "FirstTest,SecondTest,ClassTemplateTest,DisabledTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.FirstTest", "sample.SecondTest", "sample.ClassTemplateTest", "sample.DisabledTest"),
                tests(shard).keySet());
        assertEquals(Set.of("InStaticInit", "InField", "InBeforeAll", "InBeforeEach", "InTest", "InNested",
                "InParameterized", "InDynamic", "InAfterAll", "FirstTest", "FirstTest$Inner"),
                covered(shard, "FirstTest"));
        assertEquals(Set.of("InSecond", "SecondTest"), covered(shard, "SecondTest"));
        assertEquals(Set.of("InClassTemplate", "ClassTemplateTest"), covered(shard, "ClassTemplateTest"));
        assertEquals(Set.of(), covered(shard, "DisabledTest"));
        assertEquals(Map.of(), boot(shard));
        assertEquals(List.of("sample/FirstTest"), shard.get("initialized"));
    }

    /** A member class that runs on its own as well is a test class of its own, before and after the suite. */
    @ParameterizedTest
    @ValueSource(strings = {"sample.libraries", "sample.nextLibraries"})
    void whatASuiteRunsBelongsToTheSuite(String libraries) throws Exception {
        run(libraries, "MemberSuite,FirstTest,SecondTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.FirstTest", "sample.MemberSuite", "sample.SecondTest"), tests(shard).keySet());
        assertEquals(Set.of("SecondTest", "InSecond", "ClassTemplateTest", "InClassTemplate"),
                covered(shard, "MemberSuite"));
        assertEquals(Set.of("SecondTest", "InSecond"), covered(shard, "SecondTest"));
        assertFalse(covered(shard, "FirstTest").contains("InSecond"));
    }

    /**
     * Spock runs the initializers of shared fields before it reports the start of a specification. In a suite they are
     * the suite's, like everything else that its members do.
     */
    @ParameterizedTest
    @ValueSource(strings = {"sample.libraries", "sample.nextLibraries"})
    void whatASpecificationDoesInASuiteBelongsToTheSuite(String libraries) throws Exception {
        run(libraries, "SpecSuite");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.SpecSuite"), tests(shard).keySet());
        assertEquals(IN_SPEC_SUITE, covered(shard, "SpecSuite"));
        assertEquals(Map.of(), boot(shard));
    }

    /** Each run of a specification has its own owner, whichever comes first. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSpecificationRunsInASuiteAndOnItsOwn(boolean suiteLast) throws Exception {
        jvmOptions.add("-Dsample.log=true");
        // Within one test plan the order of the engines decides, so each side has a plan of its own.
        String alone = "FirstSpec,StepSpec,SecondTest";
        run("sample.libraries", suiteLast ? alone : "SpecSuite", suiteLast ? "SpecSuite" : alone);

        List<String> started = startedOnTheirOwn();
        assertEquals(4, started.size(), started.toString());
        assertEquals(suiteLast ? 3 : 0, started.indexOf("sample.SpecSuite"), started.toString());
        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.SpecSuite", "sample.FirstSpec", "sample.StepSpec", "sample.SecondTest"),
                tests(shard).keySet());
        assertEquals(IN_SPEC_SUITE, covered(shard, "SpecSuite"));
        assertEquals(Set.of("InShared", "InSetupSpec", "InSetup", "InFeature", "InIteration", "InCleanupSpec",
                "InBaseSetupSpec", "BaseSpec", "FirstSpec"), covered(shard, "FirstSpec"));
        assertEquals(Set.of("InStepShared", "InStepSetupSpec", "InStep", "StepSpec"), covered(shard, "StepSpec"));
        assertEquals(Set.of("InSecond", "SecondTest"), covered(shard, "SecondTest"));
    }

    /** Two specifications at the same time overlap. In a suite, all that runs at the same time is the suite's. */
    @Test
    void parallelSpecificationsAreUncertainUnlessASuiteRunsThem() throws Exception {
        Path configuration = Files.writeString(directory.resolve("SpockConfig.groovy"),
                "runner { parallel { enabled true; fixed 2 } }\n");
        jvmOptions.add("-Dspock.configuration=" + configuration);
        run("ParallelASpec,ParallelBSpec");

        assertPassed();
        assertEquals(List.of("Test classes overlapped: sample.ParallelASpec, sample.ParallelBSpec"),
                shard().get("uncertain"));

        Files.delete(shardFile());
        run("ParallelSpecSuite");
        assertComplete(shard());
        assertEquals(Set.of("sample.ParallelSpecSuite"), tests(shard()).keySet());
    }

    /**
     * A known limit: nothing reports the test plan of such a launcher. The extension of Spock still sees the
     * initializers, and takes them for those of a member if a suite is open.
     */
    @Test
    void aSpecificationOfALauncherWithoutListenersIsNotNoticedInASuite() throws Exception {
        run("QuietLaunchTest");
        assertPassed();
        assertEquals(List.of("Test classes overlapped: sample.FirstSpec, sample.QuietLaunchTest"),
                shard().get("uncertain"));

        Files.delete(shardFile());
        run("QuietLaunchSuite");
        assertComplete(shard());
        assertEquals(Set.of("sample.QuietLaunchSuite"), tests(shard()).keySet());
        assertTrue(covered(shard(), "QuietLaunchSuite").contains("InShared"));
    }

    @Test
    void spockLifecycleBelongsToTheSpecification() throws Exception {
        run("FirstSpec,SecondSpec");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.FirstSpec", "sample.SecondSpec"), tests(shard).keySet());
        assertEquals(Set.of("InShared", "InSetupSpec", "InSetup", "InFeature", "InIteration", "InCleanupSpec",
                "InBaseSetupSpec", "BaseSpec", "FirstSpec"), covered(shard, "FirstSpec"));
        assertEquals(Set.of("InSecondSpec", "SecondSpec"), covered(shard, "SecondSpec"));
        // Spock creates the shared instance before it reports the start; only its base classes are not known as own.
        assertEquals(Set.of("sample/BaseSpec"), boot(shard).keySet());
    }

    /** The reason for the Spock extension: the platform listener alone would credit the boot set and a neighbor. */
    @Test
    void initializersOfSharedFieldsBelongToTheSpecificationOnly() throws Exception {
        run("SharedOnlySpec,SecondSpec");
        assertEquals(Map.of(), boot(shard()));
        assertEquals(Set.of("SharedOnlySpec", "InShared"), covered(shard(), "SharedOnlySpec"));
        Files.delete(shardFile());
        run("SecondSpec,SharedOnlySpec");
        assertEquals(Set.of("SecondSpec", "InSecondSpec"), covered(shard(), "SecondSpec"));
    }

    @Test
    void backgroundThreadInAGapBelongsToBothNeighbors() throws Exception {
        run("GapFirstTest,GapSecondTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("GapFirstTest", "InGapFirst", "InGap", "InExtension"), covered(shard, "GapFirstTest"));
        assertEquals(Set.of("GapSecondTest", "GapSecondTest$Release", "InGapSecond", "InGap", "InExtension"),
                covered(shard, "GapSecondTest"));
        assertEquals(Map.of(), boot(shard));
    }

    @Test
    void compiledHotLoopIsCreditedToTheLaterTestToo() throws Exception {
        run("LoopFirstTest,LoopSecondTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertTrue(covered(shard, "LoopFirstTest").contains("InLoop"));
        assertTrue(covered(shard, "LoopSecondTest").contains("InLoop"));
    }

    @Test
    void methodsLeftByAnExceptionAreRecorded() throws Exception {
        run("ExceptionTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("ExceptionTest", "LeftByCallee", "LeftByNull", "LeftInConstructor", "LeftInInitializer"),
                covered(shard, "ExceptionTest"));
        assertEquals(List.of("sample/LeftInInitializer"), shard.get("initialized"));
    }

    @Test
    void parallelTestClassesAreUncertain() throws Exception {
        jvmOptions.addAll(List.of("-Djunit.jupiter.execution.parallel.enabled=true",
                "-Djunit.jupiter.execution.parallel.mode.classes.default=concurrent",
                "-Djunit.jupiter.execution.parallel.config.strategy=fixed",
                "-Djunit.jupiter.execution.parallel.config.fixed.parallelism=2"));
        run("ParallelATest,ParallelBTest");

        assertEquals(List.of("Test classes overlapped: sample.ParallelATest, sample.ParallelBTest"),
                shard().get("uncertain"));
    }

    @Test
    void bootWindowsAreSeparatedByMethod() throws Exception {
        run("SecondTest,BootTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Map.of("sample/InBoot", List.of("hit()V")), boot(shard));
        assertEquals(Set.of("BootTest", "InBootTest"), covered(shard, "BootTest"));
        assertEquals(List.of("sample.BootTest"), shard.get("contextTests"));
    }

    @Test
    void severalPlansInOneJvmShareAShard() throws Exception {
        run("sample.libraries", "FirstTest", "SecondTest", "method-engine");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("sample.FirstTest", "sample.SecondTest", "sample.MethodEngine"), tests(shard).keySet());
        assertTrue(covered(shard, "SecondTest").contains("InSecond"));
        assertFalse(covered(shard, "FirstTest").contains("InSecond"));
        assertTrue(covered(shard, "MethodEngine").contains("InMethodEngine"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"HaltTest", "ExitTest"})
    void aJvmThatDiesLeavesAnIncompleteShard(String testClass) throws Exception {
        run("SecondTest", testClass);

        assertEquals(3, exitCode);
        assertEquals(false, shard().get("complete"));
    }

    @Test
    void withoutThePropertyNothingIsWrittenOrInstrumented() throws Exception {
        jvmOptions.add("-Dtestgate.record=false");
        run("FirstTest");

        assertPassed();
        assertFalse(Files.exists(directory.resolve("shards")));
    }

    @Test
    void withoutTheAgentTheRecordingIsUncertain() throws Exception {
        attachAgent = false;
        run("SecondTest");

        assertPassed();
        assertEquals(List.of("The recording agent is not attached"), shard().get("uncertain"));
    }

    @Test
    void reflectionAndSerializationSeeUnchangedClasses() throws Exception {
        run("UnchangedTest");

        assertComplete(shard());
        String seen = output.lines().filter(line -> line.startsWith("PLAIN ")).findFirst().orElseThrow();
        List<URL> urls = new ArrayList<>();
        for (Path path : paths("sample.classes")) {
            urls.add(path.toUri().toURL());
        }
        for (Path path : paths("sample.libraries")) {
            urls.add(path.toUri().toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Object expected = loader.loadClass("sample.UnchangedTest").getMethod("describe", Class.class)
                    .invoke(null, loader.loadClass("sample.Plain"));
            assertEquals("PLAIN " + expected, seen);
        }
    }

    /** JaCoCo identifies a class by the bytes that it is given, so its report only works if it sees the original. */
    @ParameterizedTest
    @CsvSource({"true, 0.8.13", "true, 0.8.16", "false, 0.8.16"})
    void worksTogetherWithJacoco(boolean jacocoFirst, String version) throws Exception {
        String agent = "-javaagent:" + jacoco(version) + "=output=file,classdumpdir="
                + directory.resolve("dump") + ",destfile=" + directory.resolve("jacoco.exec");
        if (jacocoFirst) {
            jvmOptions.add(agent);
        } else {
            attachAgent = false;
            jvmOptions.add("-javaagent:" + System.getProperty("sample.agent"));
            jvmOptions.add(agent);
        }
        run("FirstTest,SecondTest,FirstSpec,ExceptionTest,BranchesTest");

        Map<String, Object> shard = shard();
        assertComplete(shard);
        assertEquals(Set.of("InSecond", "SecondTest"), covered(shard, "SecondTest"));
        assertTrue(Files.size(directory.resolve("jacoco.exec")) > 0);
        Path original = paths("sample.classes").stream().map(path -> path.resolve("sample/InSecond.class"))
                .filter(Files::exists).findFirst().orElseThrow();
        try (Stream<Path> dumped = Files.list(directory.resolve("dump/sample"))) {
            Path seen = dumped.filter(file -> file.getFileName().toString().startsWith("InSecond.")).findFirst()
                    .orElseThrow();
            assertEquals(-1, Files.mismatch(original, seen));
        }
        merge();
    }

    @ParameterizedTest
    @ValueSource(strings = {"named", "unnamed"})
    void aProjectClassOfAnotherLoaderIsRecorded(String mode) throws Exception {
        jvmOptions.add("-Dsample.mode=" + mode);
        run("LoaderTest");

        assertComplete(shard());
        assertEquals(Set.of("LoaderTest", "InSecond"), covered(shard(), "LoaderTest"));
        merge();
    }

    @Test
    void aProjectClassWithOtherMethodsIsUncertainAndStillInstrumented() throws Exception {
        jvmOptions.add("-Dsample.mode=changed");
        run("LoaderTest");

        assertPassed();
        assertTrue(covered(shard(), "LoaderTest").contains("InSecond"));
        assertEquals(List.of("Class sample/InSecond was loaded with other code than its class file has"),
                shard().get("uncertain"));
    }

    /** Only the old version ran, so the test is no evidence that the class of the project did. */
    @Test
    void anOldVersionThatATestCompilesIsNoCoverageOfTheClass() throws Exception {
        run("OldVersionTest,SecondTest");

        assertComplete(shard());
        assertEquals(Set.of("OldVersionTest"), covered(shard(), "OldVersionTest"));
        assertTrue(covered(shard(), "SecondTest").contains("InSecond"));
        assertEquals(List.of("sample.OldVersionTest"), shard().get("compilingTests"));
        assertEquals(Set.of("sample.OldVersionTest"), merge().compilingTests());
    }

    @Test
    void anOldVersionWithACallbackIsUncertain() throws Exception {
        jvmOptions.add("-Dsample.callback=true");
        run("OldVersionTest");

        assertPassed();
        assertEquals(List.of("Another version of class sample/InSecond was compiled at run time, and a library can "
                + "call writeTo(Ljava/io/Writer;)Ljava/io/Writer; of it"), shard().get("uncertain"));
        assertThrows(CoverageException.class, this::merge);
    }

    /** A known gap: the name says nothing about the project, and a class that is only referred to never runs. */
    @Test
    void aCompiledClassWithANameThatTheProjectDoesNotHaveIsNotSeen() throws Exception {
        run("OtherNameTest");

        assertComplete(shard());
        assertEquals(Set.of("OtherNameTest"), covered(shard(), "OtherNameTest"));
        assertEquals(Set.of(), merge().compilingTests());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aChangedBodyWithTheOriginalResourceIsUncertain(boolean codeSource) throws Exception {
        jvmOptions.add("-Dsample.domain=" + codeSource);
        run("ChangedBodyTest");

        assertPassed();
        assertTrue(covered(shard(), "ChangedBodyTest").contains("ChangedBodyTest$Value"));
        assertEquals(List.of("Class sample/ChangedBodyTest$Value was loaded with other code than its class file has"),
                shard().get("uncertain"));
        assertThrows(CoverageException.class, this::merge);
    }

    /** Inline mocks change classes after the recorder has. JaCoCo has changed them before. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void worksTogetherWithInlineMocks(boolean jacoco) throws Exception {
        if (jacoco) {
            jvmOptions.add("-javaagent:" + jacoco("0.8.16") + "=destfile="
                    + directory.resolve("jacoco.exec"));
        }
        run("InlineMockTest");

        assertComplete(shard());
        assertEquals(Set.of("InlineMockTest", "InlineMockTest$Greeting", "InlineMockTest$Base", "InlineMockTest$Person"),
                covered(shard(), "InlineMockTest"));
        merge();
    }

    @Test
    void equalLoadersAreNotTheSameLoader() throws Exception {
        run("EqualLoadersTest");

        assertPassed();
        assertEquals(List.of("Class sample/InSecond was loaded by a class loader that cannot see the recorder"),
                shard().get("uncertain"));
    }

    @Test
    void classesFromAJarOfTheProjectAreRecorded() throws Exception {
        Path jar = directory.resolve("app.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            for (Path root : paths("sample.classes")) {
                try (Stream<Path> files = Files.walk(root)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        out.putNextEntry(new java.util.zip.ZipEntry(root.relativize(file).toString().replace('\\', '/')));
                        Files.copy(file, out);
                    }
                }
            }
        }
        runClassPath(jar.toString(), "sample.libraries", "FirstTest");

        assertComplete(shard());
        assertTrue(covered(shard(), "FirstTest").contains("InNested"));
    }

    @Test
    void shardsOfSeveralJvmsAndTheirReportsBecomeABaseline() throws Exception {
        run("FirstTest,SecondTest,BootTest");
        run("FirstSpec,SecondSpec,FirstTest");

        CoverageBaseline baseline = merge();
        assertEquals(Set.of("sample.FirstTest", "sample.SecondTest", "sample.BootTest", "sample.FirstSpec",
                "sample.SecondSpec"), baseline.testCoverage().keySet());
        assertEquals(new TreeSet<>(List.of("sample/InSecond", "sample/SecondTest")),
                baseline.testCoverage().get("sample.SecondTest"));
        assertEquals(new TreeSet<>(List.of("hit()V")), baseline.bootMethods().get("sample/InBoot"));
        assertEquals(new TreeSet<>(List.of("sample.BootTest")), baseline.contextTests());
        assertTrue(baseline.initialized().contains("sample/FirstTest"));
        assertEquals(baseline.testCoverage().keySet(), baseline.inventory().get(":test").keySet());

        try (Stream<Path> shards = Files.list(directory.resolve("shards"))) {
            for (Path shard : shards.toList()) {
                if (Files.readString(shard).contains("SecondSpec\"")) {
                    Files.delete(shard);
                }
            }
        }
        assertEquals(List.of("Test class sample.FirstSpec of :test ran but is in no shard",
                "Test class sample.SecondSpec of :test ran but is in no shard"),
                assertThrows(CoverageException.class, this::merge).problems());
    }

    @Test
    void testPlanWithinATestIsUncertain() throws Exception {
        run("LaunchTest");
        assertTrue(shard().get("uncertain").toString().contains("Two test plans"));
    }

    private CoverageBaseline merge() throws Exception {
        TreeMap<String, List<Path>> testClasses = new TreeMap<>(Map.of(":test", paths("sample.classes")));
        ProjectLayout layout = new ProjectLayout(directory, directory, List.of(), testClasses, List.of(), List.of(),
                List.of(), List.of(), new TreeSet<>());
        Path owners = directory.resolve("owners.json");
        writeOwners(owners);
        return CoverageMerger.merge(layout,
                new DependencyGraph("0".repeat(40), "sources", new TreeMap<>(), new TreeSet<>(), new TreeMap<>()),
                directory.resolve("shards"), Map.of(":test", directory.resolve("reports")),
                Map.of(":test", owners), "recording",
                new TreeMap<>(Map.of(":test", new TestTaskSetup(new TreeMap<>(), new TreeSet<>(), List.of()))),
                Set.of(":test"), Set.of(":test"),
                "0".repeat(40), new TreeMap<>(Map.of("java", "21")), null).coverage();
    }

    /** The test owners that the plugin would write: here each class runs its own tests, as the reports say. */
    private void writeOwners(Path file) throws Exception {
        List<Object> results = new ArrayList<>();
        JunitXmlReports.read(directory.resolve("reports")).classes().forEach((reportedClass, reported) -> {
            reported.names().forEach((name, tally) -> results.add(Map.of("classes", List.of(reportedClass),
                    "method", name, "executed", tally.executed() > 0 ? Map.of(name, tally.executed()) : Map.of(),
                    "skipped", tally.skipped() > 0 ? Map.of(name, tally.skipped()) : Map.of(),
                    "failed", Map.of(), "childless", List.of())));
        });
        CanonicalJson.writeFile(file, Map.of("schemaVersion", 3, "task", ":test", "run", "recording", "results",
                results, "testJvms", 1));
    }

    private static Path jacoco(String version) {
        return paths("sample.jacoco").stream().filter(path -> path.getFileName().toString().contains(version))
                .findFirst().orElseThrow();
    }

    private void run(String... plans) throws Exception {
        boolean other = plans[0].startsWith("sample.");
        runClassPath(System.getProperty("sample.classes"), other ? plans[0] : "sample.libraries",
                other ? Arrays.copyOfRange(plans, 1, plans.length) : plans);
    }

    private void runClassPath(String classes, String libraries, String... plans) throws Exception {
        Path list = Files.write(directory.resolve("classes.txt"),
                paths("sample.classes").stream().map(Path::toString).toList());
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of("-Dtestgate.record=true", "-Dtestgate.task=:test", "-Dtestgate.classes=" + list,
                "-Dtestgate.shards=" + directory.resolve("shards"), "-XX:TieredStopAtLevel=1", "-Xshare:auto"));
        command.addAll(jvmOptions);
        if (attachAgent) {
            command.add("-javaagent:" + System.getProperty("sample.agent"));
        }
        // Reports of one engine have the same name in each run.
        Path reports = directory.resolve("reports");
        Path newReports = Files.createDirectories(directory.resolve("new"));
        command.addAll(List.of("-cp", String.join(File.pathSeparator, classes, System.getProperty(libraries),
                System.getProperty("sample.agent")), "sample.RunTests", newReports.toString()));
        command.addAll(List.of(plans));
        Path log = directory.resolve("output.txt");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(2, TimeUnit.MINUTES));
        exitCode = process.exitValue();
        output = Files.readString(log);
        Files.createDirectories(reports);
        try (Stream<Path> files = Files.list(newReports)) {
            for (Path file : files.toList()) {
                Files.move(file, reports.resolve("TEST-" + process.pid() + file.getFileName()));
            }
        }
    }

    /** The classes that ran and are no members of a suite, in the order of their starts. */
    private List<String> startedOnTheirOwn() {
        return Pattern.compile("Execution Started: .* - \\[engine:[^]]+]/\\[(?:class|spec|suite):([^]]+)]\\R")
                .matcher(output).results().map(start -> start.group(1)).toList();
    }

    private void assertPassed() {
        assertEquals(0, exitCode, output);
        assertTrue(output.contains("PLAN found="), output);
        assertFalse(output.contains("Failures ("), output);
    }

    private void assertComplete(Map<String, Object> shard) {
        assertPassed();
        assertEquals(List.of(), shard.get("uncertain"));
        assertEquals(true, shard.get("complete"));
        assertEquals(":test", shard.get("task"));
    }

    private Path shardFile() throws Exception {
        try (Stream<Path> files = Files.list(directory.resolve("shards"))) {
            List<Path> all = files.toList();
            assertEquals(1, all.size(), all + output);
            return all.getFirst();
        }
    }

    private Map<String, Object> shard() throws Exception {
        Map<String, Object> shard = CanonicalJson.readFile(shardFile());
        assertEquals(CanonicalJson.write(shard), Files.readString(shardFile()));
        return shard;
    }

    private static Map<String, Object> tests(Map<String, Object> shard) {
        return object(shard, "tests");
    }

    /** Without RunTests, a project class like any other: it runs before the first and after the last test class. */
    private static SortedSet<String> covered(Map<String, Object> shard, String test) {
        return CanonicalJson.strings(tests(shard).get("sample." + test), test).stream()
                .map(name -> name.substring("sample/".length()))
                .filter(name -> !name.equals("RunTests")).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Map<String, Object> boot(Map<String, Object> shard) {
        Map<String, Object> boot = object(shard, "boot");
        boot.remove("sample/RunTests");
        return boot;
    }

    private static Map<String, Object> object(Map<String, Object> shard, String name) {
        return CanonicalJson.object(shard.get(name), name);
    }

    private static List<Path> paths(String property) {
        return Arrays.stream(System.getProperty(property).split(File.pathSeparator)).map(Path::of).toList();
    }
}
