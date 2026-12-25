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
