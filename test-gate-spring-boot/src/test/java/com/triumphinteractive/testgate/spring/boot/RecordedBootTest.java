package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.triumphinteractive.testgate.runtime.TestGateRecorder;
import com.triumphinteractive.testgate.spring.boot.fixtures.recorded.RunRecorded;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.boot.json.BasicJsonParser;

/** Runs Spring Boot tests in a JVM of their own with the packaged agent, and reads the shard that it writes. */
class RecordedBootTest {

    private static final String PACKAGE = RunRecorded.class.getPackageName();

    @TempDir
    Path directory;

    @Test
    void theContextBelongsToTheBootSetAndNotToTheTestsThatShareIt() throws Exception {
        Map<String, Object> shard = record(List.of(), "FirstRecorded", "SecondRecorded");

        assertEquals(new TreeMap<>(Map.of(
                "RecordedApp", List.of("<init>()V", "orders(LWarmer;)LOrders;", "warmer()LWarmer;"),
                "Orders", List.of("<init>()V", "warmUp()V"),
                "Warmer", List.of("<init>()V", "load()V"))), members(shard, "boot"));
        assertEquals(new TreeMap<>(Map.of(
                "FirstRecorded", List.of("FirstRecorded", "Orders"),
                "SecondRecorded", List.of("Orders", "SecondRecorded"))), members(shard, "tests"));
        assertEquals(List.of("FirstRecorded", "SecondRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void evictionsAndRebootsAreReported() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.maxSize=1"),
                "FirstRecorded", "OtherContextRecorded", "SecondRecorded");

        assertEquals(List.of("Orders", "SecondRecorded"), members(shard, "tests").get("SecondRecorded"));
        assertStatistics(shard, 3, 1, 2);
    }

    /** The context stops and starts again. That needs a boot window, but it is no boot. */
    @Test
    void aRestartIsNoBoot() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.pause=always"),
                "FirstRecorded", "SecondRecorded");

        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void aLoadInAConstructorWithoutCustomizersIsABoot() throws Exception {
        Map<String, Object> shard = record(List.of(), "EarlyLoad");

        assertEquals(List.of("<init>()V", "load()V"), members(shard, "boot").get("Warmer"));
        assertEquals(List.of("<init>()V", "warmUp()V"), members(shard, "boot").get("Orders"));
        assertEquals(List.of("EarlyLoad", "Orders"), members(shard, "tests").get("EarlyLoad"));
        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void theTestBodyStaysOutOfTheBootSetWithOwnListeners() throws Exception {
        Map<String, Object> shard = record(List.of(), "CustomLoad");

        assertEquals(List.of("<init>()V", "warmUp()V"), members(shard, "boot").get("Orders"));
        assertEquals(List.of("CustomLoad", "Orders"), members(shard, "tests").get("CustomLoad"));
    }

    @Test
    void aHierarchyWithOwnListenersIsAContextTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "Primed", "Hierarchy");

        assertStatistics(shard, 2, 0, 0);
        assertEquals(List.of("Hierarchy", "Orders"), members(shard, "tests").get("Hierarchy"));
        assertEquals(List.of("Hierarchy", "Primed"), strings(shard.get("contextTests")));
    }

    @Test
    void closingADirtyContextBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "DirtyRecorded");

        assertEquals(List.of("<init>()V", "open()V"), members(shard, "boot").get("Connection"));
        assertEquals(List.of("Connection", "DirtyRecorded"), members(shard, "tests").get("DirtyRecorded"));
        assertStatistics(shard, 2, 1, 0);
    }

    @Test
    void aDelegateDefinedWithoutANameIsObserved() throws Exception {
        Map<String, Object> shard = record(List.of(), "UnnamedDelegateRecorded");

        assertTrue(members(shard, "boot").getOrDefault("OtherDelegate", List.of())
                .contains("startup()Ljava/lang/String;"), shard::toString);
    }

    /** Whether a load is a hit is a question to Spring. The delegate of an application is not asked: its loads are boots. */
    @Test
    void theRecorderCallsNoMethodOfADelegateOfTheProject() throws Exception {
        Map<String, Object> shard = record(List.of(), "UnnamedDelegateRecorded");

        assertEquals(List.of(), Stream.of("boot", "tests").flatMap(part -> members(shard, part).entrySet().stream())
                .filter(entry -> (entry.getKey() + entry.getValue()).contains("Asked")).toList(), shard::toString);
    }

    /** That Spring's own delegate was seen says nothing about the one that this test uses. */
    @Test
    void aDelegateThatWasNotObservedIsUncertain() throws Exception {
        Map<String, Object> shard = recordAny(List.of(), "FirstRecorded", "HiddenDelegateRecorded");

        List<String> uncertain = strings(shard.get("uncertain"));
        assertEquals(1, uncertain.size(), shard::toString);
        assertTrue(uncertain.get(0).contains("OtherDelegate"), uncertain::toString);
    }

    @Test
    void aFailedBootIsInTheBootSetAndEndsItsWindow() throws Exception {
        Map<String, Object> shard = record(List.of(), "FailedBootRecorded");

        assertEquals(new TreeMap<>(Map.of("FailingConfiguration", List.of("<init>()V", "failing()Ljava/lang/Object;"))),
                members(shard, "boot"));
        assertEquals(List.of("Connection", "FailedBootRecorded"), members(shard, "tests").get("FailedBootRecorded"));
        assertEquals(List.of("FailedBootRecorded"), strings(shard.get("contextTests")));
    }

    /**
     * A lazy bean and the object of a factory bean are created in the first test that asks for them. The later tests get
     * them from the shared context and enter no method of the project for that.
     */
    @Test
    void whatASharedContextCreatesLateBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LateFirstRecorded", "LateSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "early()Ljava/lang/StringBuffer;", "joiner()LJoinerFactory;",
                "late()Ljava/lang/StringBuilder;"), boot.get("LateConfiguration"));
        assertTrue(boot.get("JoinerFactory").contains("getObject()Ljava/util/StringJoiner;"), shard::toString);
        assertEquals(List.of("early()Ljava/lang/String;", "late()Ljava/lang/String;", "made()Ljava/lang/String;"),
                boot.get("Words"));
        List<String> second = members(shard, "tests").get("LateSecondRecorded");
        assertTrue(second.contains("LateSecondRecorded") && !second.contains("LateConfiguration")
                && !second.contains("Words"), shard::toString);
        assertEquals(List.of("LateFirstRecorded", "LateSecondRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void aContextThatATestMakesItselfBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "OwnContextRecorded");

        assertEquals(Map.of(), members(shard, "boot"));
        assertEquals(List.of("JoinerFactory", "LateConfiguration", "OwnContextRecorded", "Words"),
                members(shard, "tests").get("OwnContextRecorded"));
        assertEquals(List.of(), strings(shard.get("contextTests")));
    }

    /** The creation begins on another thread while another context boots, and goes on after that boot. */
    @Test
    void aCreationThatOutlivesTheBootOfAnotherContextBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(NEVER_PAUSE, "SlowFirstRecorded", "SlowSecondRecorded");

        assertMade(shard, "slow");
        assertStatistics(shard, 2, 0, 0);
    }

    /** Spring starts the creation on its executor during the boot and does not wait for it. */
    @Test
    void aCreationInTheBackgroundOfABootBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "BackgroundFirstRecorded", "BackgroundSecondRecorded");

        assertMade(shard, "background");
        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void aContextThatClosesWhileItCreatesABeanIsNoProblem() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.maxSize=1"),
                "SlowBootRecorded", "EvictingRecorded");

        assertMade(shard, "slow");
        assertStatistics(shard, 2, 0, 1);
    }

    /** The recorder asks a factory bean nothing: the answer may be all the work. */
    @Test
    void aFactoryBeanThatWorksWhenItIsAskedBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "AskedFirstRecorded", "AskedSecondRecorded");

        assertMade(shard, "asked");
    }

    /** To match types, the bean factory asks a factory bean what it makes, and creates one that it does not have yet. */
    @Test
    void whatAFactoryBeanDoesForAQuestionAboutTypesBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "TypedFirstRecorded", "TypedSecondRecorded");

        assertMade(shard, "typed", "single", "early");
    }

    @Test
    void aContextThatABeanStartsOnAnotherThreadKeepsWhatItCreatesToo() throws Exception {
        Map<String, Object> shard = record(List.of(), "ChildFirstRecorded", "ChildSecondRecorded");

        assertMade(shard, "child");
        assertStatistics(shard, 1, 0, 0);
    }

    @Test
    void aBeanFromASupplierBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "SuppliedFirstRecorded", "SuppliedSecondRecorded");

        assertMade(shard, "supplied");
    }

    /** Nothing ties the second test class to what the first one started, so it has to be in the boot set. */
    @Test
    void aContextThatTestsKeepForEachOtherBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "SharedFirstRecorded", "SharedSecondRecorded");

        assertMade(shard, "processed", "shared");
        assertEquals(List.of("<init>()V", "lambda$processor$0(Lorg/springframework/beans/factory/config/"
                + "ConfigurableListableBeanFactory;)V", "processor()Lorg/springframework/beans/factory/config/"
                + "BeanFactoryPostProcessor;", "shared()Ljava/lang/StringBuilder;"),
                members(shard, "boot").get("SharedConfiguration"));
        assertEquals(List.of("SharedFirstRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 0, 0, 0);
    }

    /** Spring Boot runs more than the refresh: runners and listeners, before and after it. */
    @Test
    void anApplicationThatTestsKeepForEachOtherBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "RunFirstRecorded", "RunSecondRecorded");

        assertMade(shard, "ran");
        assertEquals(List.of("RunFirstRecorded"), strings(shard.get("contextTests")));
    }

    @Test
    void anApplicationThatATestStartsAndClosesBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "RunOwnRecorded");

        assertEquals(Map.of(), members(shard, "boot"));
        assertTrue(members(shard, "tests").get("RunOwnRecorded").containsAll(List.of("Made", "RunnerConfiguration")),
                shard::toString);
        assertEquals(List.of(), strings(shard.get("contextTests")));
    }

    /** A subclass of a subclass names no type of Spring, and its {@code pause} still runs in the hit of another test. */
    @Test
    void anOverriddenPauseBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.pause=on_context_switch"),
                "FirstRecorded", "PausedRecorded", "SecondRecorded");

        assertMade(shard, "paused");
        assertStatistics(shard, 2, 0, 0);
    }

    /** The next load counts the contexts that it closes. It asks only Spring for that. */
    @Test
    void theRecorderCallsNoMethodOfAContextOfTheProject() throws Exception {
        Map<String, Object> shard = record(NEVER_PAUSE, "WatchedRecorded", "FirstRecorded");

        assertEquals(null, members(shard, "boot").get("Watched"), shard::toString);
        assertEquals(List.of(), members(shard, "tests").values().stream().filter(used -> used.contains("Watched")).toList(),
                shard::toString);
        assertStatistics(shard, 2, 0, 0);
    }

    @Test
    void aMethodWithTheNameOfAnObservedOneIsNoProblem() throws Exception {
        record(List.of(), "NamedRecorded");
    }

    @Test
    void anObjectThatAFactoryBeanMakesForEveryCallerBelongsToItsTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "PieceRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        // Spring asks the factory bean what it is before it knows that it will not keep the object.
        assertEquals(List.of("<init>()V", "getObjectType()Ljava/lang/Class;", "isSingleton()Z"), boot.get("EachFactory"),
                shard::toString);
        assertEquals(null, boot.get("PieceFactory"), shard::toString);
        assertEquals(null, boot.get("Made"), shard::toString);
        assertTrue(members(shard, "tests").get("PieceRecorded").containsAll(List.of("EachFactory", "Made", "PieceFactory")),
                shard::toString);
    }

    /** Prototypes, scoped proxies, what follows a failed creation, and the threads of a test: all of it stays scoped. */
    @Test
    void whatASharedContextMakesForOneTestBelongsToThatTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "OrdinaryRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        // The holder keeps its prototype, and the context keeps the holder.
        assertEquals(List.of("held()Ljava/lang/String;", "plain()Ljava/lang/String;", "smart()Ljava/lang/String;"),
                boot.get("Made"), shard::toString);
        assertEquals(List.of("<init>()V", "broken()Ljava/lang/Object;", "holder(Lorg/springframework/beans/factory/"
                + "ObjectProvider;)LHolder;", "left()LLeft;", "plain()LPlain;", "right()LRight;", "smart()LSmartFactory;"),
                boot.get("OrdinaryConfiguration"), shard::toString);
        assertEquals(null, boot.get("Session"), shard::toString);
        assertTrue(members(shard, "tests").get("OrdinaryRecorded").containsAll(List.of("Made", "Session", "Plain")),
                shard::toString);
    }

    private static final List<String> NEVER_PAUSE = List.of("-Dspring.test.context.cache.pause=never");

    private static void assertMade(Map<String, Object> shard, String... methods) {
        List<String> made = members(shard, "boot").getOrDefault("Made", List.of());
        for (String method : methods) {
            assertTrue(made.contains(method + "()Ljava/lang/String;"), () -> method + " is not in the boot set: " + shard);
        }
    }

    private Map<String, Object> record(List<String> options, String... classes) throws Exception {
        Map<String, Object> shard = recordAny(options, classes);
        assertEquals(List.of(), shard.get("uncertain"));
        return shard;
    }

    private Map<String, Object> recordAny(List<String> options, String... classes) throws Exception {
        Path agent = Path.of(TestGateRecorder.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path fixtures = Path.of(RunRecorded.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path list = Files.writeString(directory.resolve("classes.txt"), fixtures + "\n");
        Path shards = directory.resolve("shards");
        Path log = directory.resolve("output.txt");
        // The class path is too long for a command line on Windows.
        Path arguments = Files.writeString(directory.resolve("arguments"),
                "-cp \"" + System.getProperty("java.class.path").replace("\\", "\\\\") + "\"");

        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + arguments,
                "-javaagent:" + agent, "-Dtestgate.record=true", "-Dtestgate.task=:test",
                "-Dtestgate.shards=" + shards, "-Dtestgate.classes=" + list));
        command.addAll(options);
        command.add(RunRecorded.class.getName());
        command.addAll(List.of(classes));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "The recorded JVM did not finish");
        String output = Files.readString(log);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("all passed"), output);

        List<Path> files;
        try (Stream<Path> entries = Files.list(shards)) {
            files = entries.toList();
        }
        assertEquals(1, files.size(), files.toString());
        // Core, with its own parser, is not on this class path.
        Map<String, Object> shard = new BasicJsonParser().parseMap(Files.readString(files.get(0)));
        assertEquals("true", shard.get("complete").toString());
        return shard;
    }

    private static void assertStatistics(Map<String, Object> shard, int boots, int reboots, int evictions) {
        Map<?, ?> stats = (Map<?, ?>) shard.get("stats");
        assertEquals(List.of(boots + " boots", reboots + " reboots", evictions + " evictions"),
                List.of(stats.get("boots") + " boots", stats.get("reboots") + " reboots",
                        stats.get("evictions") + " evictions"));
    }

    /** Without the main class, which runs outside of all test classes. */
    private static Map<String, List<String>> members(Map<String, Object> shard, String name) {
        Map<String, List<String>> result = new TreeMap<>();
        ((Map<?, ?>) shard.get(name)).forEach((key, value) -> result.put(simple(key.toString()),
                strings(value).stream().filter(item -> !item.equals("RunRecorded")).toList()));
        result.remove("RunRecorded");
        return result;
    }

    private static List<String> strings(Object value) {
        return ((List<?>) value).stream().map(item -> simple(item.toString())).toList();
    }

    private static String simple(String text) {
        return text.replace(PACKAGE.replace('.', '/') + "/", "").replace(PACKAGE + ".", "");
    }
}
