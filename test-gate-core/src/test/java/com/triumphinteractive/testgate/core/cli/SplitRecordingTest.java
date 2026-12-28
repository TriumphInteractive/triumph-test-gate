package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.graph.Links;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.receipt.Seal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Recordings that are split over several builds: what a part is given, what it leaves, and when the parts are one
 * recording. Both tasks have a test class p.AdderTest.
 */
class SplitRecordingTest {

    private static final String UNIT = ":test";
    private static final String FLOW = ":it";
    private static final String ID = "the recording";
    private static final List<String> BASELINE = List.of("coverage.json", "graph.json", "receipt.json");

    private static Path template;

    @TempDir
    Path temp;

    /** Makes the list and the baseline. The parts are recorded in copies of it. */
    private EngineProject project;
    private EngineProject one;
    private EngineProject two;
    private int attempts;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        EngineProject project = new EngineProject(template);
        project.secondTask = FLOW;
        project.repo.write(".gitignore", "build/\n");
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        project.repo.write("src/test/java/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.write("src/test/java/p/UpperTest.java",
                EngineProject.test("Upper", "one", "new Upper().of(\"x\");"));
        // No test in them, and no list has them, but each task looks at one.
        project.repo.write("src/test/java/p/Helper.java", "package p;\nclass Helper { }\n");
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/Steps.java", "package p;\nclass Steps { }\n");
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/FlowTest.java",
                EngineProject.test("Flow", "one", "new Upper().of(\"y\");"));
        project.repo.commit();
        project.graph();
    }

    private EngineProject copy(String name) throws Exception {
        Path root = temp.toRealPath().resolve(name);
        Files.createDirectories(root.getParent());
        EngineProject copy = EngineProject.copyOf(template, root);
        copy.secondTask = FLOW;
        return copy;
    }

    @BeforeEach
    void copyTemplate() throws Exception {
        project = copy("repo");
        one = copy("one");
        two = copy("another/two");
        writeList(ID);
    }

    /** The list with an id that the parts of a test know. */
    private void writeList(String id) throws Exception {
        project.expect(0, "list-tests", split(project, Map.of("output", project.path("build/tests.json"))));
        Map<String, Object> list = new TreeMap<>(project.json("build/tests.json"));
        list.put("recordingId", id);
        CanonicalJson.writeFile(project.root.resolve("build/tests.json"), list);
    }

    private static Map<String, Object> split(EngineProject in, Map<String, Object> members) throws IOException {
        Map<String, Object> request = in.with("headGraph", in.path("build/graph.json"));
        request.put("gateFiles", in.gateFiles);
        request.put("testTasks", in.mergeRequest().get("testTasks"));
        request.putAll(members);
        return request;
    }

    /** Empties what the tests of an earlier recording left, as the start of a recording does. */
    private static void clear(EngineProject in) throws IOException {
        for (String directory : List.of("build/results", "build/itresults", "build/shards")) {
            if (Files.exists(in.root.resolve(directory))) {
                try (Stream<Path> files = Files.list(in.root.resolve(directory))) {
                    for (Path file : files.toList()) {
                        Files.delete(file);
                    }
                }
            }
        }
        Files.deleteIfExists(in.root.resolve("build/recorded"));
        Files.deleteIfExists(in.root.resolve("build/itrecorded"));
        Files.createDirectories(in.root.resolve("build/shards"));
    }

    /**
     * What the test JVM of a task leaves: a report, a marker, and a shard. AdderTest ran Adder, the others ran Upper.
     * Only FlowTest starts a context, in which Upper has a startup method, and only UpperTest initializes a class.
     */
    private static void ran(EngineProject in, String task, String attempt, String... tests) throws IOException {
        boolean unit = task.equals(UNIT);
        // Gradle makes the directory of the reports before it looks for tests.
        Files.createDirectories(in.root.resolve(unit ? "build/results" : "build/itresults"));
        Map<String, Object> classes = new TreeMap<>();
        Map<String, Object> covered = new TreeMap<>();
        for (String test : tests) {
            String subject = test.equals("AdderTest") ? "p/Adder" : "p/Upper";
            classes.put(subject, Digests.sha256(in.root.resolve("build/classes/main/" + subject + ".class")));
            covered.put("p." + test, List.of(subject));
            if (unit) {
                in.report(test, "one()");
            } else {
                in.reportSecond(test, "one()");
            }
        }
        boolean flow = List.of(tests).contains("FlowTest");
        Map<String, Object> shard = new TreeMap<>(Map.of("schemaVersion", 2, "task", task, "complete", true,
                "uncertain", List.of(), "classes", classes, "boot",
                flow ? Map.of("p/Upper", List.of("<init>()V")) : Map.of(),
                "initialized", List.of(tests).contains("UpperTest") ? List.of("p/Upper") : List.of(),
                "tests", covered, "contextTests", flow ? List.of("p.FlowTest") : List.of()));
        shard.put("compilingTests", List.of());
        shard.put("stats", Map.of());
        CanonicalJson.writeFile(in.root.resolve("build/shards/worker-" + (unit ? 1 : 2) + "-1.json"), shard);
        in.repo.write(unit ? "build/recorded" : "build/itrecorded", attempt);
    }

    /** The same in a build that records a part, whose id says so. */
    private static void ranPart(EngineProject in, String task, String attempt, String... tests) throws IOException {
        ran(in, task, "part-" + attempt, tests);
    }

    private static Map<String, Object> partRequest(EngineProject in, String recording, String attempt,
            Map<String, Object> tests) throws IOException {
        Map<String, Object> request = in.mergeRequest();
        request.put("recordingId", "part-" + attempt);
        request.put("part", Map.of("recordingId", recording, "tests", tests, "output",
                in.path("build/part/part.json")));
        request.put("outputCoverage", in.path("build/part/coverage.json"));
        request.remove("outputGraph");
        request.remove("outputReceipt");
        return request;
    }

    private void keep(EngineProject in, String name) throws IOException {
        Path target = Files.createDirectories(project.root.resolve("build/parts/" + name));
        for (String file : List.of("coverage.json", "part.json")) {
            Files.copy(in.root.resolve("build/part/" + file), target.resolve(file));
        }
    }

    /** The first task without UpperTest. */
    private void firstPart(EngineProject in) throws Exception {
        String attempt = "attempt " + ++attempts;
        clear(in);
        ranPart(in, UNIT, attempt, "AdderTest");
        in.expect(0, "merge", partRequest(in, ID, attempt, Map.of(UNIT, List.of("p.AdderTest"))));
        keep(in, "a");
    }

    /** UpperTest and the whole second task. */
    private void secondPart(EngineProject in) throws Exception {
        String attempt = "attempt " + ++attempts;
        clear(in);
        ranPart(in, UNIT, attempt, "UpperTest");
        ranPart(in, FLOW, attempt, "AdderTest", "FlowTest");
        in.expect(0, "merge", partRequest(in, ID, attempt, Map.of(UNIT, List.of("p.UpperTest"), FLOW, "*")));
        keep(in, "b");
    }

    private void bothParts() throws Exception {
        firstPart(one);
        secondPart(two);
    }

    private Map<String, Object> mergeRequest() throws IOException {
        Map<String, Object> request = split(project, Map.of("tests", project.path("build/tests.json"), "parts",
                project.path("build/parts"), "candidates", project.candidates(), "failWithoutTests",
                Map.of(UNIT, "failOnNoDiscoveredTests", FLOW, "filter.failOnNoMatchingTests"), "toolchain",
                project.toolchain));
        for (String file : BASELINE) {
            request.put("output" + Character.toUpperCase(file.charAt(0)) + file.substring(1, file.indexOf('.')),
                    project.path(".test-gate/baseline/" + file));
        }
        return request;
    }

    private void refused(String... reasons) throws Exception {
        project.expect(2, "merge-parts", mergeRequest());
        for (String reason : reasons) {
            assertTrue(project.errors.contains(reason), project.errors);
        }
        assertFalse(Files.exists(project.root.resolve(".test-gate")));
    }

    /** Changes the receipt of a part and seals it again, for what no recording writes. */
    private void rewrite(String part, Consumer<Map<String, Object>> edit) throws IOException {
        Path file = project.root.resolve("build/parts/" + part + "/part.json");
        Map<String, Object> json = new TreeMap<>(CanonicalJson.readFile(file));
        json.remove("seal");
        json.remove("sealAlgorithm");
        edit.accept(json);
        CanonicalJson.writeFile(file, Seal.fromEnvironment(Map.of()).seal(json));
    }

    @Test
    void theListHasTheTestsOfEveryTaskAndANewIdEachTime() throws Exception {
        Map<String, Object> request = split(project, Map.of("output", project.path("build/tests.json")));
        project.expect(0, "list-tests", request);
        Map<String, Object> list = project.json("build/tests.json");
        assertEquals(Map.of(UNIT, List.of("p.AdderTest", "p.UpperTest"), FLOW, List.of("p.AdderTest", "p.FlowTest")),
                list.get("tests"));
        assertEquals(project.repo.git("rev-parse", "HEAD").strip(), list.get("commitSha"));
        project.expect(0, "list-tests", request);
        assertNotEquals(list.get("recordingId"), project.json("build/tests.json").get("recordingId"));

        // A pattern of the build script leaves this class out of both tasks.
        project.excluded.add("p.AdderTest");
        project.expect(0, "list-tests", split(project, Map.of("output", project.path("build/tests.json"))));
        assertEquals(Map.of(UNIT, List.of("p.UpperTest"), FLOW, List.of("p.FlowTest")),
                project.json("build/tests.json").get("tests"));

        project.repo.write("README.md", "not committed\n");
        project.graph();
        project.expect(2, "list-tests", request);
        assertTrue(project.errors.contains("The list of the tests needs a clean working tree"), project.errors);
        assertFalse(Files.exists(project.root.resolve("build/tests.json")));
    }

    private Map<String, Object> startRequest(String partFile) throws IOException {
        project.repo.write("build/mine.json", partFile);
        return split(project, Map.of("part", project.path("build/mine.json"), "output",
                project.path("build/given.json")));
    }

    @Test
    void thePartFileSaysWhatEachTaskGets() throws Exception {
        project.expect(0, "start-part", startRequest("""
                {"schemaVersion": 1, "recordingId": "r", "tests": {":test": ["p.UpperTest"], ":it": "*"}}
                """));
        assertEquals(Map.of("recordingId", "r", "tests", Map.of(
                UNIT, Map.of("all", false, "given", List.of("p.UpperTest"), "others", List.of("p.AdderTest")),
                FLOW, Map.of("all", true, "given", List.of(), "others", List.of()))),
                project.json("build/given.json"));
        project.expect(0, "start-part", startRequest("""
                {"schemaVersion": 1, "recordingId": "r", "tests": {":it": ["p.FlowTest"]}}
                """));
        assertEquals(Map.of("all", false, "given", List.of(), "others", List.of("p.AdderTest", "p.UpperTest")),
                CanonicalJson.object(project.json("build/given.json").get("tests"), "tests").get(UNIT));
    }

    @Test
    void aPartFileThatIsNotExactIsRefused() throws Exception {
        String tests = "{\"schemaVersion\": 1, \"recordingId\": \"r\", \"tests\": %s}";
        Map<String, String> cases = new TreeMap<>();
        cases.put(tests.formatted("{\":test\": [\"p.UpperTest\", \"p.UpperTest\"]}"), "':test' has p.UpperTest twice");
        cases.put(tests.formatted("{\":test\": [\"p.UpperTest\"], \":test\": \"*\"}"), "Duplicate key ':test'");
        cases.put(tests.formatted("{\":other\": \"*\"}"), ":other is not one of the test tasks that take part");
        cases.put(tests.formatted("{\":test\": [\"p.UpperTest\", \"p.Gone\"]}"),
                "The list of this checkout does not have p.Gone of :test");
        // A class of the other task, and one that is in no list because it has no test.
        cases.put(tests.formatted("{\":test\": [\"p.FlowTest\"]}"), "does not have p.FlowTest of :test");
        cases.put(tests.formatted("{\":test\": [\"p.Helper\"]}"), "does not have p.Helper of :test");
        cases.put(tests.formatted("{\":test\": [\"*\"]}"), "does not have * of :test");
        cases.put(tests.formatted("{\":test\": []}"), "The list of :test is empty");
        cases.put(tests.formatted("{\":test\": \"p.UpperTest\"}"), "Expected an array for ':test'");
        cases.put(tests.formatted("{}"), "names no test task");
        cases.put("{\"schemaVersion\": 1, \"recordingId\": \"r\", \"tests\": {\":test\": \"*\"}, \"more\": 1}",
                "Unknown members in 'the part file': more");
        cases.put("{\"schemaVersion\": 1, \"tests\": {\":test\": \"*\"}}", "Missing member 'recordingId'");
        cases.put("{\"schemaVersion\": 2, \"recordingId\": \"r\", \"tests\": {\":test\": \"*\"}}",
                "Unsupported schemaVersion 2");
        cases.put("{", "cannot be used");
        for (Map.Entry<String, String> wrong : cases.entrySet()) {
            project.repo.write("build/given.json", "of an earlier part");
            project.expect(4, "start-part", startRequest(wrong.getKey()));
            assertTrue(project.errors.startsWith("Configuration error (testGatePart): "), project.errors);
            assertTrue(project.errors.contains(wrong.getValue()), wrong.getKey() + "\n" + project.errors);
            assertFalse(Files.exists(project.root.resolve("build/given.json")));
        }
        Map<String, Object> missing = startRequest("");
        missing.put("part", project.path("build/none.json"));
        project.expect(4, "start-part", missing);
    }

    /** Three parts from two copies of the checkout, against a recording of the same tests in one build. */
    @Test
    void thePartsAreTheRecordingOfOneBuild() throws Exception {
        one.graph();
        two.graph();
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        ranPart(one, FLOW, "1", "FlowTest");
        one.expect(0, "merge", partRequest(one, ID, "1",
                Map.of(UNIT, List.of("p.AdderTest"), FLOW, List.of("p.FlowTest"))));
        assertFalse(Files.exists(one.root.resolve(".test-gate")));
        keep(one, "a");
        clear(two);
        ranPart(two, UNIT, "2", "UpperTest");
        two.expect(0, "merge", partRequest(two, ID, "2", Map.of(UNIT, List.of("p.UpperTest"))));
        keep(two, "b");
        clear(one);
        ranPart(one, FLOW, "3", "AdderTest");
        one.expect(0, "merge", partRequest(one, ID, "3", Map.of(FLOW, List.of("p.AdderTest"))));
        keep(one, "c");
        project.expect(0, "merge-parts", mergeRequest());

        clear(two);
        ran(two, UNIT, "recording", "AdderTest", "UpperTest");
        ran(two, FLOW, "recording", "AdderTest", "FlowTest");
        two.expect(0, "merge", two.mergeRequest());
        for (String file : BASELINE) {
            assertEquals(Files.readString(two.root.resolve(".test-gate/baseline/" + file)),
                    Files.readString(project.root.resolve(".test-gate/baseline/" + file)), file);
        }

        assertEquals(Map.of(UNIT, List.of(), FLOW, List.of()), project.plan().get("selectedTests"));
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.graph();
        assertEquals(Map.of(UNIT, List.of("p.AdderTest"), FLOW, List.of("p.AdderTest")),
                project.plan().get("selectedTests"));
    }

    /**
     * Two parts have different methods of one class at startup, a second task has one more, and each part has a class
     * initializer and a context of its own. A union that keeps what it finds first loses one of them.
     */
    @Test
    void theUnionKeepsWhatEachPartHasOfTheSameClass() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        shard(one, 1, Map.of("p/Upper", List.of("<init>()V")), "p/Adder", "p.AdderTest");
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest"))));
        keep(one, "a");
        clear(two);
        ranPart(two, UNIT, "2", "UpperTest");
        shard(two, 1, Map.of("p/Upper", List.of("of(Ljava/lang/String;)Ljava/lang/String;"), "p/Adder",
                List.of("<init>()V")), "p/Upper", "p.UpperTest");
        ranPart(two, FLOW, "2", "AdderTest", "FlowTest");
        shard(two, 2, Map.of("p/Adder", List.of("add(II)I")), "p/Upper", "p.FlowTest");
        two.expect(0, "merge", partRequest(two, ID, "2", Map.of(UNIT, List.of("p.UpperTest"), FLOW, "*")));
        keep(two, "b");
        project.expect(0, "merge-parts", mergeRequest());

        Map<String, Object> coverage = project.json(".test-gate/baseline/coverage.json");
        assertEquals(Map.of(
                UNIT, Map.of("p/Adder", List.of("<init>()V"),
                        "p/Upper", List.of("<init>()V", "of(Ljava/lang/String;)Ljava/lang/String;")),
                FLOW, Map.of("p/Adder", List.of("add(II)I"))), coverage.get("bootMethods"));
        assertEquals(List.of("p/Adder", "p/Upper"), coverage.get("initialized"));
        assertEquals(List.of("p.AdderTest", "p.FlowTest", "p.UpperTest"), coverage.get("contextTests"));
        assertEquals(List.of("p.AdderTest", "p.FlowTest"), coverage.get("compilingTests"));
        // Both tasks have AdderTest, and only the second one entered Upper in it.
        assertEquals(List.of("p/Adder", "p/Upper"),
                CanonicalJson.object(coverage.get("testCoverage"), "testCoverage").get("p.AdderTest"));
        assertEquals(Map.of(UNIT, Set.of("p.AdderTest", "p.UpperTest"), FLOW, Set.of("p.AdderTest", "p.FlowTest")),
                CanonicalJson.object(coverage.get("inventory"), "inventory").entrySet().stream().collect(
                        Collectors.toMap(Map.Entry::getKey, task -> ((Map<?, ?>) task.getValue()).keySet())));
    }

    /** Changes what the test JVM of a task says that it did. In the second task every test also ran Upper. */
    private static void shard(EngineProject in, int worker, Map<String, Object> boot, String initialized,
            String contextTest) throws IOException {
        Path file = in.root.resolve("build/shards/worker-" + worker + "-1.json");
        Map<String, Object> shard = new TreeMap<>(CanonicalJson.readFile(file));
        Map<String, Object> classes = new TreeMap<>();
        for (String name : List.of("p/Adder", "p/Upper")) {
            classes.put(name, Digests.sha256(in.root.resolve("build/classes/main/" + name + ".class")));
        }
        shard.put("classes", classes);
        shard.put("boot", boot);
        shard.put("initialized", List.of(initialized));
        shard.put("contextTests", List.of(contextTest));
        shard.put("compilingTests", contextTest.equals("p.UpperTest") ? List.of() : List.of(contextTest));
        if (worker == 2) {
            Map<String, Object> tests = new TreeMap<>(CanonicalJson.object(shard.get("tests"), "tests"));
            tests.replaceAll((test, covered) -> List.of("p/Upper"));
            shard.put("tests", tests);
        }
        CanonicalJson.writeFile(file, shard);
    }

    /** What only the last step can see: a class that nobody recorded, or that two parts have. */
    @Test
    void everyClassHasExactlyOnePart() throws Exception {
        firstPart(one);
        refused("No part has these test classes of :test: p.UpperTest.",
                "No part has these test classes of :it: p.AdderTest, p.FlowTest.");
        secondPart(two);
        clear(one);
        ranPart(one, UNIT, "again", "UpperTest");
        one.expect(0, "merge", partRequest(one, ID, "again", Map.of(UNIT, List.of("p.UpperTest"))));
        keep(one, "c");
        refused("p.UpperTest of :test is in more than one part: b, c.");
        clear(one);
        ranPart(one, FLOW, "more", "FlowTest");
        one.expect(0, "merge", partRequest(one, ID, "more", Map.of(FLOW, List.of("p.FlowTest"))));
        delete("c");
        keep(one, "c");
        refused("p.FlowTest of :it is in c, and b has all of the task.");
        delete("c");
        project.expect(0, "merge-parts", mergeRequest());
    }

    private void delete(String part) throws IOException {
        for (String file : List.of("coverage.json", "part.json")) {
            Files.delete(project.root.resolve("build/parts/" + part + "/" + file));
        }
        Files.delete(project.root.resolve("build/parts/" + part));
    }

    /** The gate knows no test in these classes, so only a complete run of the task can say that there is none. */
    @Test
    void aTaskWithoutAnyListedTestIsGivenAsAWhole() throws Exception {
        for (EngineProject each : List.of(project, one)) {
            each.excluded.addAll(List.of("p.AdderTest", "p.FlowTest"));
        }
        writeList(ID);
        clear(one);
        ranPart(one, UNIT, "1", "UpperTest");
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(UNIT, List.of("p.UpperTest"))));
        keep(one, "a");
        refused("No part has :it. The gate knows no test in its classes");
    }

    /** Gradle would fail such a task in one build. A part cannot, because its own classes may have no tests. */
    @Test
    void aTaskInWhichNoPartFindsATestIsRefusedIfGradleWouldFailIt() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        ranPart(one, FLOW, "1", "AdderTest", "FlowTest");
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest"), FLOW, "*")));
        keep(one, "a");
        // Its class has no test that the tags let through.
        clear(two);
        ranPart(two, UNIT, "2");
        two.expect(0, "merge", partRequest(two, ID, "2", Map.of(UNIT, List.of("p.UpperTest"))));
        assertTrue(two.output.contains("No tests ran in 1 test class"), two.output);
        keep(two, "b");
        project.expect(0, "merge-parts", mergeRequest());
        assertTrue(project.output.contains("p.UpperTest"), project.output);

        delete("a");
        clear(one);
        ranPart(one, UNIT, "3");
        ranPart(one, FLOW, "3", "AdderTest", "FlowTest");
        one.expect(0, "merge", partRequest(one, ID, "3", Map.of(UNIT, List.of("p.AdderTest"), FLOW, "*")));
        keep(one, "a");
        project.expect(2, "merge-parts", mergeRequest());
        assertTrue(project.errors.contains("No part found a test in :test."), project.errors);
        assertTrue(project.errors.contains("set failOnNoDiscoveredTests = false on the task"), project.errors);
        Map<String, Object> request = mergeRequest();
        request.put("failWithoutTests", Map.of(UNIT, "filter.failOnNoMatchingTests"));
        project.expect(2, "merge-parts", request);
        assertTrue(project.errors.contains("set filter.failOnNoMatchingTests = false on the task"), project.errors);
        request.put("failWithoutTests", Map.of(FLOW, "filter.failOnNoMatchingTests"));
        project.expect(0, "merge-parts", request);
    }

    /** Gradle counts a factory that made no test as discovered, and not as a test that a filter matches. */
    @Test
    void aFactoryWithoutTestsIsNoTestThatAFilterMatches() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest", "UpperTest");
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(UNIT, "*")));
        keep(one, "a");
        Map<String, Object> request = mergeRequest();
        for (boolean skippedTest : List.of(false, true)) {
            clear(two);
            ranPart(two, FLOW, "2", "FlowTest");
            Files.delete(two.root.resolve("build/itresults/TEST-p.FlowTest.xml"));
            two.report("build/itresults", List.of(new EngineProject.Ran(List.of("p.FlowTest"), "one()",
                    skippedTest ? null : "one()", skippedTest, false)), true);
            two.expect(0, "merge", partRequest(two, ID, "2", Map.of(FLOW, "*")));
            if (skippedTest) {
                delete("b");
            }
            keep(two, "b");
            request.put("failWithoutTests", Map.of(FLOW, "failOnNoDiscoveredTests"));
            project.expect(0, "merge-parts", request);
            request.put("failWithoutTests", Map.of(FLOW, "filter.failOnNoMatchingTests"));
            project.expect(skippedTest ? 0 : 2, "merge-parts", request);
            assertEquals(!skippedTest, project.errors.contains("No part found a test in :it."), project.errors);
        }
        request.put("failWithoutTests", Map.of(FLOW, "failOnNothing"));
        project.expect(3, "merge-parts", request);
        assertTrue(project.errors.contains("'failWithoutTests' has [failOnNothing]"), project.errors);
    }

    /** No test ran, so no result asks for a shard. The lost one could have said that something is uncertain. */
    @Test
    void aLostShardIsMissedAlsoIfEveryTestWasSkipped() throws Exception {
        String lost = "%s started 1 test JVMs, and only 0 of them left a usable shard.";
        for (boolean directory : List.of(true, false)) {
            clear(one);
            ranPart(one, UNIT, "1");
            one.report("AdderTest", "?one()");
            Map<String, Object> part = partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest")));
            one.expect(0, "merge", part);
            deleteTree(one.root.resolve("build/shards"));
            if (directory) {
                Files.createDirectories(one.root.resolve("build/shards"));
            }
            one.expect(2, "merge", part);
            assertTrue(one.errors.contains(lost.formatted(UNIT)), one.errors);

            clear(one);
            ran(one, UNIT, "recording");
            ran(one, FLOW, "recording");
            one.report("AdderTest", "?one()");
            Map<String, Object> complete = one.mergeRequest();
            one.expect(0, "merge", complete);
            deleteTree(one.root.resolve("build/shards"));
            if (directory) {
                Files.createDirectories(one.root.resolve("build/shards"));
            }
            one.expect(2, "merge", complete);
            assertTrue(one.errors.contains(lost.formatted(UNIT)), one.errors);
            assertTrue(one.errors.contains(lost.formatted(FLOW)), one.errors);
        }
    }

    /** The second task has a test and did not run. A request that leaves it out must not hide that. */
    @Test
    void aRequestThatLeavesOutATaskIsRefused() throws Exception {
        clear(one);
        ran(one, UNIT, "recording", "AdderTest", "UpperTest");
        Map<String, Object> complete = one.mergeRequest();
        one.expect(2, "merge", complete);
        assertTrue(one.errors.contains(":it did not run in this recording"), one.errors);
        String keys = " has [:test], but the project has [:it, :test]";
        refusesWithoutFlow(complete, "'junitXml'" + keys, "junitXml", "testOwners");
        refusesWithoutFlow(complete, "'junitXml'" + keys, "junitXml", "testOwners", "executions");
        refusesWithoutFlow(complete, "'executions'" + keys, "executions");
        refusesWithoutFlow(complete, "'candidates'" + keys, "candidates");
        refusesWithoutFlow(complete, "testTasks", "testTasks");

        String empty = "'candidates' has no class file of :it, but the graph has p.AdderTest, p.FlowTest there";
        Map<String, Object> candidates = new TreeMap<>(one.candidates());
        candidates.put(FLOW, List.of());
        complete.put("candidates", candidates);
        one.expect(3, "merge", complete);
        assertTrue(one.errors.contains(empty), one.errors);
        clear(one);
        Map<String, Object> part = partRequest(one, ID, "1", Map.of(FLOW, "*"));
        part.put("candidates", candidates);
        one.expect(3, "merge", part);
        assertTrue(one.errors.contains(empty), one.errors);
        Map<String, Object> parts = mergeRequest();
        parts.put("candidates", candidates);
        project.expect(3, "merge-parts", parts);
        assertTrue(project.errors.contains(empty), project.errors);
    }

    private void refusesWithoutFlow(Map<String, Object> request, String reason, String... members) throws Exception {
        Map<String, Object> less = new TreeMap<>(request);
        for (String member : members) {
            Map<String, Object> tasks = new TreeMap<>(CanonicalJson.object(less.get(member), member));
            tasks.remove(FLOW);
            less.put(member, tasks);
        }
        one.expect(3, "merge", less);
        assertTrue(one.errors.contains(reason), one.errors);
        assertFalse(Files.exists(one.root.resolve(".test-gate")));
    }

    /** Both markers are there, and only one of them belongs to the part. */
    @Test
    void aPartTakesNoMarkerOfACompleteRecording() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        one.repo.write("build/itrecorded", "recording");
        failsAsAPart(Map.of(UNIT, List.of("p.AdderTest")), "The recording recording is a complete one, and no part.");
        Files.delete(one.root.resolve("build/itrecorded"));
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest"))));
    }

    /** The checks of a recording in one build, where only the part can make them. Nothing is left of a bad part. */
    @Test
    void aPartIsCheckedWhereItRan() throws Exception {
        firstPart(one);
        Map<String, Object> given = Map.of(UNIT, List.of("p.AdderTest"));
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        one.report("AdderTest", "!one()");
        failsAsAPart(given, "Test class p.AdderTest of :test failed");

        Path shard = one.root.resolve("build/shards/worker-1-1.json");
        ranPart(one, UNIT, "1", "AdderTest");
        Map<String, Object> killed = new TreeMap<>(CanonicalJson.readFile(shard));
        killed.put("complete", false);
        CanonicalJson.writeFile(shard, killed);
        failsAsAPart(given, "worker-1-1.json is incomplete: the test JVM of :test did not finish its tests");

        ranPart(one, UNIT, "of an earlier attempt", "AdderTest");
        failsAsAPart(given, ":test did not run in this recording");

        ranPart(one, UNIT, "1", "AdderTest", "UpperTest");
        failsAsAPart(given, "Test class p.UpperTest of :test ran, but it was not given to this part.");

        ranPart(one, UNIT, "1", "AdderTest");
        ranPart(one, FLOW, "1", "FlowTest");
        failsAsAPart(given, ":it ran, but this part has no test of it",
                "worker-2-1.json belongs to :it, of which this part has no test");
        Files.delete(one.root.resolve("build/itrecorded"));
        Files.delete(one.root.resolve("build/shards/worker-2-1.json"));
        failsAsAPart(given, ":it ran, but this part has no test of it");

        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        one.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        one.graph();
        failsAsAPart(given, "A part needs a clean working tree at one commit.");
    }

    /** The class files are gone after the tests should have run, so the task looks like one that never had any. */
    @Test
    void aTaskThatDidNotFinishIsNotOneWithoutClasses() throws Exception {
        clear(one);
        Map<String, Object> part = partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest")));
        Map<String, Object> complete = one.mergeRequest();
        ran(one, UNIT, "recording", "AdderTest", "UpperTest");
        Map<String, Object> flowMissing = one.mergeRequest();
        for (String set : List.of("test", "it")) {
            deleteTree(one.root.resolve("build/classes/" + set));
        }
        one.expect(2, "merge", flowMissing);
        assertTrue(one.errors.contains(":it did not run in this recording"), one.errors);
        clear(one);
        one.expect(2, "merge", part);
        assertTrue(one.errors.contains(":test did not run in this recording"), one.errors);
        one.expect(2, "merge", complete);
        assertTrue(one.errors.contains(":test did not run in this recording"), one.errors);
        assertFalse(Files.exists(one.root.resolve("build/part/part.json")));
        assertFalse(Files.exists(one.root.resolve(".test-gate/baseline/receipt.json")));
    }

    private static void deleteTree(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** All tests of the project ran, so nothing but the id tells that this is a part. */
    @Test
    void theEvidenceOfAPartMakesNoCompleteRecording() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest", "UpperTest");
        ranPart(one, FLOW, "1", "AdderTest", "FlowTest");
        Map<String, Object> request = one.mergeRequest();
        for (String id : List.of("part-1", "recording")) {
            request.put("recordingId", id);
            one.expect(2, "merge", request);
            assertTrue(one.errors.contains("The recording part-1 is one part of a split recording, and no baseline."),
                    one.errors);
            assertFalse(Files.exists(one.root.resolve(".test-gate")));
        }
        // And the other way around.
        ran(one, UNIT, "recording", "AdderTest", "UpperTest");
        ran(one, FLOW, "recording", "AdderTest", "FlowTest");
        Map<String, Object> part = partRequest(one, ID, "1", Map.of(UNIT, "*", FLOW, "*"));
        part.put("recordingId", "recording");
        one.expect(2, "merge", part);
        assertTrue(one.errors.contains("The recording recording is a complete one, and no part."), one.errors);
        assertFalse(Files.exists(one.root.resolve("build/part/part.json")));
        one.expect(0, "merge", one.mergeRequest());

        bothParts();
        rewrite("a", json -> json.put("attemptId", "recording"));
        refused("Part a cannot be used: it cannot be read: Its attemptId recording is not one of a part.");
    }

    /** A request that cannot be used leaves no receipt of an earlier part behind, and no baseline for a null part. */
    @Test
    void aWrongRequestForAPartLeavesNoReceipt() throws Exception {
        clear(one);
        ranPart(one, UNIT, "1", "AdderTest");
        Map<String, Object> good = partRequest(one, ID, "1", Map.of(UNIT, List.of("p.AdderTest")));
        Path receipt = one.root.resolve("build/part/part.json");
        for (String member : List.of("schemaVersion", "headGraph", "candidates", "toolchain", "outputCoverage")) {
            one.expect(0, "merge", good);
            assertTrue(Files.exists(receipt));
            Map<String, Object> wrong = new TreeMap<>(good);
            wrong.remove(member);
            one.expect(3, "merge", wrong);
            assertFalse(Files.exists(receipt), member);
        }
        one.expect(0, "merge", good);
        Map<String, Object> same = new TreeMap<>(good);
        same.put("outputCoverage", one.path("build/part/part.json"));
        one.expect(3, "merge", same);
        assertTrue(one.errors.contains("Nothing was deleted."), one.errors);
        assertTrue(Files.exists(receipt));

        clear(one);
        ran(one, UNIT, "recording", "AdderTest", "UpperTest");
        ran(one, FLOW, "recording", "AdderTest", "FlowTest");
        Map<String, Object> complete = one.mergeRequest();
        complete.put("part", null);
        one.expect(3, "merge", complete);
        assertTrue(one.errors.contains("'part'"), one.errors);
        assertFalse(Files.exists(one.root.resolve(".test-gate")));
        complete.remove("part");
        one.expect(0, "merge", complete);
    }

    /** No test JVM ran, so nothing has made the directory of the shards. */
    @Test
    void aPartWithOnlyATaskWithoutClassesNeedsNoShards() throws Exception {
        for (EngineProject each : List.of(project, one, two)) {
            each.excluded.addAll(List.of("p.AdderTest", "p.FlowTest", "p.Steps"));
        }
        writeList(ID);
        clear(one);
        Files.delete(one.root.resolve("build/shards"));
        one.expect(0, "merge", partRequest(one, ID, "1", Map.of(FLOW, "*")));
        keep(one, "a");
        clear(two);
        ranPart(two, UNIT, "2", "UpperTest");
        two.expect(0, "merge", partRequest(two, ID, "2", Map.of(UNIT, List.of("p.UpperTest"))));
        keep(two, "b");
        project.expect(0, "merge-parts", mergeRequest());

        // Without the shards there is no coverage of a test that ran.
        deleteTree(two.root.resolve("build/shards"));
        two.expect(2, "merge", partRequest(two, ID, "2", Map.of(UNIT, List.of("p.UpperTest"))));
        assertTrue(two.errors.contains("Test class p.UpperTest of :test ran but is in no shard"), two.errors);
    }

    private void failsAsAPart(Map<String, Object> given, String... reasons) throws Exception {
        one.repo.write("build/part/part.json", "of an earlier part");
        one.expect(2, "merge", partRequest(one, ID, "1", given));
        for (String reason : reasons) {
            assertTrue(one.errors.contains(reason), one.errors);
        }
        assertFalse(Files.exists(one.root.resolve("build/part/part.json")));
    }

    @Test
    void aPartFromAnotherEnvironmentIsRefusedWithTheDifference() throws Exception {
        secondPart(two);
        one.toolchain.put("java", "25");
        firstPart(one);
        refused("Part a cannot be used: it was recorded with another toolchain: java was 25 and is 21.");
        one.toolchain.put("java", "21");

        delete("a");
        one.classpath.set(1, "library.jar 3");
        firstPart(one);
        refused("Part a cannot be used: the setup of :test was another one there: other on the class path: library.jar.");
        one.classpath.set(1, "library.jar 2");

        delete("a");
        one.discovery.put("java", "25 vendor");
        firstPart(one);
        refused("Part a cannot be used: the setup of :test was another one there: java was 25 vendor and is null.");
        one.discovery.remove("java");

        delete("a");
        firstPart(one);
        rewrite("a", json -> json.put("candidates", Map.of(UNIT, "0", FLOW, "0")));
        refused("Part a cannot be used: :test looked at other class files there.");

        delete("a");
        firstPart(one);
        rewrite("a", json -> json.put("graphSha256", "0"));
        refused("Part a cannot be used: its graph is not the one of this checkout");
    }

    @Test
    void aPartOfOtherSourcesIsRefused() throws Exception {
        secondPart(two);
        // Git ignores the file, so the working tree is clean, and a test can still read it.
        one.repo.write(".git/info/exclude", "*.local\n");
        one.repo.write("src/main/resources/settings.local", "mine\n");
        one.graph();
        firstPart(one);
        refused("Part a cannot be used: these files were others there, or had other line endings: "
                + "src/main/resources/settings.local.");

        delete("a");
        Files.delete(one.root.resolve("src/main/resources/settings.local"));
        one.repo.write("README.md", "Another commit\n");
        one.repo.commit();
        one.graph();
        firstPart(one);
        refused("Part a cannot be used: it is from the commit " + one.repo.git("rev-parse", "HEAD").strip()
                + ", and HEAD is " + project.repo.git("rev-parse", "HEAD").strip());
    }

    @Test
    void thePartsAndTheListBelongToOneRecording() throws Exception {
        bothParts();
        writeList("a later recording of the same commit");
        refused("Part a cannot be used: it belongs to the recording the recording, and the list of the tests to a later "
                + "recording of the same commit.");
        writeList(ID);
        keepTwice();
        refused("Part c cannot be used: it is the same one as a.");
        delete("c");

        Path file = project.root.resolve("build/tests.json");
        String list = Files.readString(file);
        Files.writeString(file, list.replace("\"p.UpperTest\"", "\"p.OtherTest\""));
        refused("The list of the tests is not the one of this checkout for :test. Not here: p.OtherTest. "
                + "Only here: p.UpperTest.");
        Files.writeString(file, list.replace("\":it\"", "\":more\""));
        refused("The list of the tests does not have :it.",
                "The list of the tests has :more, which does not take part here.");
        Files.writeString(file, list.replace("\"p.UpperTest\"", "\"p.UpperTest\", \"p.UpperTest\""));
        refused("':test' has p.UpperTest twice");
        Files.writeString(file, list.replaceFirst("\"commitSha\": \"[0-9a-f]+", "\"commitSha\": \"0"));
        refused("The list of the tests is for the commit 0, and HEAD is ");
        Files.delete(file);
        refused("cannot be used: ");
        Files.writeString(file, list);

        project.repo.write("README.md", "not committed\n");
        project.graph();
        refused("A baseline needs a clean working tree at one commit.");
        Files.delete(project.root.resolve("README.md"));
        project.graph();
        project.expect(0, "merge-parts", mergeRequest());
    }

    private void keepTwice() throws IOException {
        Path target = Files.createDirectories(project.root.resolve("build/parts/c"));
        for (String file : List.of("coverage.json", "part.json")) {
            Files.copy(project.root.resolve("build/parts/a/" + file), target.resolve(file));
        }
    }

    @Test
    void theDirectoryHasThePartsAndNothingElse() throws Exception {
        refused("There is no directory ");
        Path parts = Files.createDirectories(project.root.resolve("build/parts"));
        refused("has no part");
        bothParts();
        Path coverage = parts.resolve("a/coverage.json");
        String text = Files.readString(coverage);
        Files.writeString(coverage, text.replace("\"p.AdderTest\"", "\"p.EveryTest\""));
        refused("Part a cannot be used: coverage.json is not the one that part.json describes.");
        Files.delete(coverage);
        refused("Part a cannot be used: it has the files [part.json] and not exactly coverage.json and part.json.");
        Files.createDirectories(coverage);
        refused("Part a cannot be used: coverage.json is not a file.");
        Files.delete(coverage);
        Files.writeString(coverage, text);

        Path receipt = parts.resolve("a/part.json");
        String sealed = Files.readString(receipt);
        Files.writeString(receipt, sealed.replace("\"p.AdderTest\"", "\"p.UpperTest\""));
        refused("Part a cannot be used: part.json is not acceptable: its content does not match its seal.");
        Files.writeString(receipt, sealed.replace("\"seal\"", "\"other\""));
        refused("Part a cannot be used: part.json is not acceptable: it has no seal.");
        Files.writeString(receipt, "{");
        refused("Part a cannot be used: it cannot be read: ");
        // The receipt of a baseline is sealed as well, and is no part.
        Files.writeString(receipt, sealed);
        rewrite("a", json -> json.put("type", "BASELINE"));
        refused("Part a cannot be used: it cannot be read: It has the type BASELINE.");
        Files.writeString(receipt, sealed);

        Path more = Files.writeString(parts.resolve("a/notes.txt"), "");
        refused("Part a cannot be used: it has the files [coverage.json, notes.txt, part.json] and not exactly ");
        Files.delete(more);
        more = Files.writeString(parts.resolve("notes.txt"), "");
        refused("Part notes.txt cannot be used: it is not a directory.");
        Files.delete(more);
        more = Files.createDirectories(parts.resolve("empty"));
        refused("Part empty cannot be used: it has the files [] and not exactly ");
        Files.delete(more);

        project.expect(0, "merge-parts", mergeRequest());
    }

    /** What lies behind a link can change after it was looked at, and is not what the directory has. */
    @Test
    void noLinkIsFollowed() throws Exception {
        bothParts();
        Path parts = project.root.resolve("build/parts");
        Path elsewhere = temp.toRealPath().resolve("elsewhere");
        Files.move(parts.resolve("a"), elsewhere);
        assertTrue(Links.createAny(parts.resolve("a"), elsewhere));
        refused("Part a cannot be used: it is not a directory.");
        Files.delete(parts.resolve("a"));
        Files.move(elsewhere, parts.resolve("a"));
        Files.move(parts, elsewhere);
        assertTrue(Links.createAny(parts, elsewhere));
        refused("There is no directory ");
        Files.delete(parts);
    }

    /** Only a symbolic link can lead to a file, and Windows lets only some users create one. */
    @Test
    void noLinkedFileIsRead() throws Exception {
        bothParts();
        Path elsewhere = Files.createDirectories(temp.toRealPath().resolve("elsewhere"));
        for (String name : List.of("coverage.json", "part.json")) {
            Path file = project.root.resolve("build/parts/a/" + name);
            Path moved = Files.move(file, elsewhere.resolve(name));
            assumeTrue(Links.SYMBOLIC.create(file, moved), "This user cannot create symbolic links");
            refused("Part a cannot be used: " + name + " is not a file.");
            Files.delete(file);
            Files.move(moved, file);
        }
        project.expect(0, "merge-parts", mergeRequest());
    }

    @Test
    void theKeyOfTheSealHasToMatch() throws Exception {
        bothParts();
        project.environment.put(Seal.KEY_VARIABLE, "secret");
        refused("Part a cannot be used: part.json is not acceptable: it is not sealed with a key, although");
        delete("a");
        delete("b");
        one.environment.put(Seal.KEY_VARIABLE, "other");
        two.environment.put(Seal.KEY_VARIABLE, "secret");
        bothParts();
        refused("Part a cannot be used: part.json is not acceptable: its content does not match its seal.");
        assertFalse(project.errors.contains("Part b"), project.errors);
        project.environment.clear();
        refused("Part a cannot be used: part.json is not acceptable: it is sealed with a key, and");
        project.environment.put(Seal.KEY_VARIABLE, "secret");
        one.environment.put(Seal.KEY_VARIABLE, "secret");
        delete("a");
        firstPart(one);
        project.expect(0, "merge-parts", mergeRequest());
    }

    /** A part that claims less than it has: no recording writes one, and the results would come from nowhere. */
    @Test
    void aResultThatThePartWasNotGivenIsRefused() throws Exception {
        bothParts();
        rewrite("a", json -> json.put("tests", Map.of(UNIT, List.of("p.UpperTest"))));
        rewrite("b", json -> json.put("tests", Map.of(UNIT, List.of("p.AdderTest"), FLOW, "*")));
        refused("Part a cannot be used: it has a result of p.AdderTest of :test, which it was not given.",
                "Part b cannot be used: it has a result of p.UpperTest of :test, which it was not given.");
        rewrite("b", json -> json.put("tests", Map.of(UNIT, List.of("p.AdderTest", "p.UpperTest"))));
        refused("Part b cannot be used: it has a test JVM of :it, of which it was given nothing.");
        rewrite("b", json -> json.put("tests", Map.of(UNIT, List.of("p.None"), FLOW, "*")));
        refused("Part b cannot be used: The list of this checkout does not have p.None of :test.");
    }

    @Test
    void aTestWithoutAResultThatAPartNamesIsRefused() throws Exception {
        bothParts();
        Path file = project.root.resolve("build/parts/a/coverage.json");
        Map<String, Object> coverage = new TreeMap<>(CanonicalJson.readFile(file));
        coverage.put("compilingTests", List.of("p.UpperTest"));
        CanonicalJson.writeFile(file, coverage);
        String digest = Digests.sha256(file);
        rewrite("a", json -> json.put("coverageSha256", digest));
        refused("Part a cannot be used: it says what p.UpperTest ran, and has no result of it");
    }

    @Test
    void aRefusalKeepsTheOldBaseline() throws Exception {
        bothParts();
        project.expect(0, "merge-parts", mergeRequest());
        String old = Files.readString(project.root.resolve(".test-gate/baseline/receipt.json"));
        delete("a");
        project.expect(2, "merge-parts", mergeRequest());
        assertEquals(old, Files.readString(project.root.resolve(".test-gate/baseline/receipt.json")));
        assertEquals(List.of(), EngineProject.codes(project.plan()));
        try (Stream<Path> left = Files.list(project.root.resolve("build"))) {
            assertEquals(List.of(), left.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith("new-")).toList());
        }
    }
}
