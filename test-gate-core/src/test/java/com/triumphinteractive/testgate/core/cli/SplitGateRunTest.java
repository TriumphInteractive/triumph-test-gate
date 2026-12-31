package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.graph.Links;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.receipt.Seal;
import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Gate runs that are split over several builds. The commit under test changes Adder, so the selector chooses
 * p.AdderTest, which is in both tasks, and leaves out p.UpperTest and p.FlowTest.
 */
class SplitGateRunTest {

    private static final String UNIT = ":test";
    private static final String FLOW = ":it";
    private static final List<String> ADDER = List.of("p.AdderTest");
    private static final Map<String, Object> FIRST = Map.of(UNIT, ADDER);
    private static final Map<String, Object> SECOND = Map.of(UNIT, List.of("p.UpperTest"), FLOW, "*");
    /** What passes in the second part. */
    private static final String[] SECOND_GREEN = {":test UpperTest one()", ":it AdderTest one()", ":it FlowTest one()"};

    private static Path template;

    @TempDir
    Path temp;

    /** Makes the plan and gives the verdict. The parts run in the two copies of it. */
    private EngineProject project;
    private EngineProject one;
    private EngineProject two;
    private Path run;
    private String mode = "shadow";
    private boolean forceFull;
    private String runId;
    private final List<String> unfinished = new ArrayList<>();
    private int attempts;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        EngineProject project = new EngineProject(template);
        project.secondTask = FLOW;
        project.repo.write(".gitignore", "build/\nsrc/main/resources/local.properties\n");
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        project.repo.write("src/main/resources/names.txt", "one\ntwo\n");
        project.repo.write("src/test/java/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.write("src/test/java/p/UpperTest.java",
                EngineProject.test("Upper", "one", "new Upper().of(\"x\");"));
        project.repo.write("src/test/java/p/Helper.java", "package p;\nclass Helper { }\n");
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/FlowTest.java",
                EngineProject.test("Flow", "one", "new Upper().of(\"y\");"));
        project.repo.commit();
        project.graph();
        project.shards(List.of(ran("AdderTest"), ran("UpperTest")), List.of(ran("AdderTest"), ran("FlowTest")));
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.reportSecond("AdderTest", "one()");
        project.reportSecond("FlowTest", "one()");
        project.expect(0, "merge", project.mergeRequest());
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.repo.commit();
        project.graph();
        clear(project);
    }

    private static EngineProject.Ran ran(String test) {
        return new EngineProject.Ran(List.of("p." + test), "one()", null, false, false);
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
        run = temp.toRealPath().resolve("run");
    }

    private static void clear(EngineProject in) throws IOException {
        for (String directory : List.of("build/results", "build/itresults", "build/shards")) {
            delete(in.root.resolve(directory));
        }
        Files.deleteIfExists(in.root.resolve("build/marker"));
        Files.deleteIfExists(in.root.resolve("build/itmarker"));
    }

    private static void delete(Path directory) throws IOException {
        if (Files.exists(directory)) {
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
    }

    // The three steps.

    private Map<String, Object> planRequest() throws IOException {
        Map<String, Object> request = project.planRequest();
        request.put("mode", mode);
        request.put("forceFull", forceFull);
        return request;
    }

    private Map<String, Object> startRequest() throws IOException {
        Map<String, Object> request = planRequest();
        request.put("startRun", Map.of("directory", run.toString()));
        return request;
    }

    /** Plans, and returns the plan that the parts share. */
    private Map<String, Object> start() throws Exception {
        project.expect(0, "plan", startRequest());
        Map<String, Object> plan = CanonicalJson.readFile(run.resolve("plan.json"));
        runId = (String) plan.get("recordingId");
        return plan;
    }

    private Map<String, Object> startPartRequest(EngineProject in, String attempt, Map<String, Object> tests)
            throws IOException {
        CanonicalJson.writeFile(in.root.resolve("build/mine.json"),
                Map.of("schemaVersion", 1, "recordingId", runId, "tests", tests));
        Map<String, Object> request = in.with("headGraph", in.path("build/graph.json"));
        request.put("gateFiles", in.gateFiles);
        request.put("testTasks", in.planRequest().get("testTasks"));
        request.put("part", in.path("build/mine.json"));
        request.put("output", in.path("build/given.json"));
        Map<String, Object> ofRun = new TreeMap<>(Map.of("directory", run.toString(), "attemptId", attempt,
                "candidates", in.candidates(), "toolchain", in.toolchain));
        ofRun.putAll(ownFiles(in));
        request.put("run", ofRun);
        return request;
    }

    private static Map<String, Object> ownFiles(EngineProject in) {
        return Map.of("killSwitch", in.path(".test-gate/killswitch.json"), "auditLog",
                in.path(".test-gate/killswitch-audit.log"), "otherGateFiles", in.otherGateFiles);
    }

    private String startPart(EngineProject in, Map<String, Object> tests) throws Exception {
        clear(in);
        String attempt = "part-" + ++attempts;
        in.expect(0, "start-part", startPartRequest(in, attempt, tests));
        return attempt;
    }

    /**
     * What the tests of a build leave.
     *
     * @param results {@code <task> <class> <methods>}, where {@code !} is before a failed method and {@code ?} before a
     *                skipped one, or {@code <task>} alone for a task that found no test
     */
    private static void run(EngineProject in, String id, String... results) throws IOException {
        for (String result : results) {
            String[] words = result.split(" ");
            boolean unit = words[0].equals(UNIT);
            in.repo.write(unit ? "build/marker" : "build/itmarker", id);
            if (words.length > 1) {
                String[] methods = List.of(words).subList(2, words.length).toArray(String[]::new);
                if (unit) {
                    in.report(words[1], methods);
                } else {
                    in.reportSecond(words[1], methods);
                }
            }
        }
    }

    private Map<String, Object> finishRequest(EngineProject in, String attempt, Map<String, Object> tests)
            throws IOException {
        Map<String, Object> verify = in.verifyRequest();
        Map<String, Object> request = in.with("headGraph", in.path("build/graph.json"));
        request.put("gateFiles", in.gateFiles);
        request.putAll(ownFiles(in));
        for (String member : List.of("toolchain", "junitXml", "testOwners", "executions")) {
            request.put(member, verify.get(member));
        }
        request.put("directory", run.toString());
        request.put("attemptId", attempt);
        request.put("tests", tests);
        return request;
    }

    /** One try of a part from its start to its end. */
    private String part(EngineProject in, Map<String, Object> tests, String... results) throws Exception {
        String attempt = startPart(in, tests);
        run(in, attempt, results);
        boolean failed = String.join(" ", results).contains("!");
        in.expect(failed ? 2 : 0, "finish-part", finishRequest(in, attempt,
                CanonicalJson.object(file(attempt).get("tests"), "tests")));
        assertEquals("FINISHED", file(attempt).get("state"));
        return attempt;
    }

    private Map<String, Object> file(String attempt) throws IOException {
        return CanonicalJson.readFile(run.resolve(attempt + ".json"));
    }

    private Map<String, Object> verifyPartsRequest() throws IOException {
        Map<String, Object> request = project.verifyRequest();
        List.of("junitXml", "testOwners", "executions").forEach(request::remove);
        request.put("testTasks", project.planRequest().get("testTasks"));
        request.put("candidates", project.candidates());
        request.put("run", Map.of("directory", run.toString(), "id", runId, "unfinished", unfinished));
        return request;
    }

    /** The last step: plans again and gives the verdict. */
    private void verify(int exitCode) throws Exception {
        Map<String, Object> again = planRequest();
        again.put("repeatRun", run.toString());
        project.expect(0, "plan", again);
        project.expect(exitCode, "verify-parts", verifyPartsRequest());
    }

    private void refused(String... reasons) throws Exception {
        verify(2);
        for (String reason : reasons) {
            assertTrue(project.errors.contains(reason), project.errors);
        }
        assertFalse(Files.exists(project.root.resolve("build/receipt.json")));
    }

    private void failed(String... reasons) throws Exception {
        verify(2);
        for (String reason : reasons) {
            assertTrue(project.errors.contains(reason), project.errors);
        }
        assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
    }

    private void passed() throws Exception {
        verify(0);
        assertEquals("PASSED", project.json("build/receipt.json").get("outcome"));
        Map<String, Object> check = project.checkReceiptRequest();
        check.put("modes", List.of(mode));
        project.expect(0, "check-receipt", check);
    }

    private boolean tripped() {
        return Files.exists(project.root.resolve(".test-gate/killswitch.json"));
    }

    private void bothGreen() throws Exception {
        part(one, FIRST, ":test AdderTest one()");
        part(two, SECOND, SECOND_GREEN);
    }

    /** Changes a file of the run and seals it again, for what no build writes. */
    private void rewrite(String name, Consumer<Map<String, Object>> edit) throws IOException {
        Path file = run.resolve(name);
        Map<String, Object> json = new TreeMap<>(CanonicalJson.readFile(file));
        json.remove("seal");
        json.remove("sealAlgorithm");
        edit.accept(json);
        CanonicalJson.writeFile(file, Seal.fromEnvironment(Map.of()).seal(json));
    }

    private String planSha256() {
        try {
            return Digests.sha256(Files.readString(run.resolve("plan.json")));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    // The plan.

    @Test
    void thePlanSaysWhatThePartsShare() throws Exception {
        Map<String, Object> plan = start();
        assertEquals(Map.of(UNIT, List.of("p.AdderTest", "p.UpperTest"), FLOW, List.of("p.AdderTest", "p.FlowTest")),
                plan.get("tests"));
        assertEquals(project.repo.git("rev-parse", "HEAD").strip(), plan.get("commitSha"));
        assertEquals(project.json("build/selection.json"), plan.get("selection"));
        assertEquals(plan.get("recordingId"), project.json("build/selection.json").get("planId"));

        // A directory with a run in it is not the place for another one.
        project.expect(4, "plan", startRequest());
        assertTrue(project.errors.contains("must be missing or an empty directory"), project.errors);

        delete(run);
        mode = "authoritative";
        assertEquals(Map.of(UNIT, ADDER, FLOW, ADDER), start().get("tests"));
    }

    @Test
    void thePlanLeavesOutWhatNoPartCouldRun() throws Exception {
        // A pattern of the build script leaves this class out. The parts could only fail to run it.
        project.excluded.add("p.UpperTest");
        assertEquals(List.of("p.AdderTest"), CanonicalJson.object(start().get("tests"), "tests").get(UNIT));
        assertTrue(String.valueOf(CanonicalJson.object(project.json("build/selection.json").get("selectedTests"),
                "selectedTests").get(UNIT)).contains("p.UpperTest"));
    }

    @Test
    void aRunNeedsACleanTreeAndATest() throws Exception {
        project.repo.write("README.md", "not committed\n");
        project.expect(2, "plan", startRequest());
        assertTrue(project.errors.contains("A run in parts needs a clean working tree"), project.errors);
        assertFalse(Files.exists(run));
        assertFalse(Files.exists(project.root.resolve("build/selection.json")));

        mode = "authoritative";
        Files.delete(project.root.resolve("README.md"));
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        project.repo.commit();
        project.graph();
        project.expect(0, "plan", startRequest());
        assertEquals("SCOPED", project.json("build/selection.json").get("decision"));
        assertFalse(Files.exists(run.resolve("plan.json")));
    }

    // The verdict.

    /** Every kind of result, in one build and in three parts of two checkouts. */
    @Test
    void thePartsGetTheVerdictOfOneBuild() throws Exception {
        String unitAdder = ":test AdderTest one()";
        String unitUpper = ":test UpperTest one()";
        String flowAdder = ":it AdderTest one()";
        String flowFlow = ":it FlowTest one()";
        List<List<String>> full = List.of(
                List.of(unitAdder, unitUpper, flowAdder, flowFlow),
                // Failures: chosen, not chosen, and both.
                List.of(":test AdderTest !one()", unitUpper, flowAdder, flowFlow),
                List.of(unitAdder, ":test UpperTest !one()", flowAdder, flowFlow),
                List.of(":test AdderTest !one()", unitUpper, flowAdder, ":it FlowTest !one() two()"),
                // Without a result, skipped, with other tests, and with more of them.
                List.of(unitAdder, UNIT, flowAdder, flowFlow),
                List.of(unitAdder, ":test UpperTest ?one()", flowAdder, flowFlow),
                List.of(unitAdder, ":test UpperTest two()", flowAdder, flowFlow),
                List.of(unitAdder, ":test UpperTest one() two()", flowAdder, flowFlow));
        for (List<String> results : full) {
            compare(results, List.of(Map.of(UNIT, ADDER, FLOW, List.of("p.FlowTest")),
                    Map.of(UNIT, List.of("p.UpperTest")), Map.of(FLOW, ADDER)));
        }
        mode = "authoritative";
        for (List<String> results : List.of(List.of(unitAdder, flowAdder), List.of(":test AdderTest !one()", flowAdder),
                List.of(unitAdder, FLOW), List.of(unitAdder, ":it AdderTest ?one()"))) {
            compare(results, List.of(Map.of(UNIT, ADDER), Map.of(FLOW, ADDER)));
        }
    }

    private void compare(List<String> results, List<Map<String, Object>> parts) throws Exception {
        String killSwitch = ".test-gate/killswitch.json";
        project.expect(0, "plan", planRequest());
        clear(project);
        run(project, (String) project.json("build/selection.json").get("planId"), results.toArray(String[]::new));
        project.run("verify", "--request", request(project.verifyRequest()));
        Map<String, Object> expected = project.json("build/receipt.json");
        Object switched = tripped() ? project.json(killSwitch).get("missedFailures") : null;
        Files.deleteIfExists(project.root.resolve(killSwitch));
        clear(project);

        start();
        EngineProject in = one;
        for (Map<String, Object> tests : parts) {
            List<String> ofPart = new ArrayList<>();
            tests.forEach((task, classes) -> CanonicalJson.strings(classes, task).forEach(test -> results.stream()
                    .filter(result -> result.startsWith(task + " " + test.substring(2) + " "))
                    .findFirst().ifPresentOrElse(ofPart::add, () -> ofPart.add(task))));
            part(in, tests, ofPart.toArray(String[]::new));
            in = in == one ? two : one;
        }
        verify("PASSED".equals(expected.get("outcome")) ? 0 : 2);
        Map<String, Object> actual = project.json("build/receipt.json");
        for (String member : List.of("outcome", "problems", "missedFailures", "executedInventory", "decision",
                "naturalDecision", "commitSha", "headGraphSha256", "baselineCoverageSha256", "sourceFilesSha256")) {
            assertEquals(expected.get(member), actual.get(member), member + " of " + results);
        }
        assertEquals(runId, actual.get("planId"));
        assertEquals(parts.size(), CanonicalJson.array(actual.get("parts"), "parts").size());
        assertEquals(switched, tripped() ? project.json(killSwitch).get("missedFailures") : null);
        Files.deleteIfExists(project.root.resolve(killSwitch));
        delete(run);
    }

    private String request(Map<String, Object> request) throws IOException {
        CanonicalJson.writeFile(project.root.resolve("build/request.json"), request);
        return project.path("build/request.json");
    }

    @Test
    void theReceiptIsOneOfARunAndNamesTheParts() throws Exception {
        start();
        bothGreen();
        passed();
        assertTrue(project.output.contains(", in 2 parts, seal"), project.output);
        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals("RUN", receipt.get("type"));
        assertEquals(List.of(
                Map.of("attemptId", "part-1", "state", "FINISHED", "counted", true, "tests", FIRST, "failed", Map.of()),
                Map.of("attemptId", "part-2", "state", "FINISHED", "counted", true, "tests", SECOND, "failed",
                        Map.of())), receipt.get("parts"));
        // The plan that the parts followed, and not the one that the last step made to compare.
        assertEquals(runId, project.json("build/selection.json").get("planId"));
    }

    // Every checkout is the one of the plan.

    @Test
    void aPartStartsOnlyInTheCheckoutOfThePlan() throws Exception {
        start();
        Map<String, Consumer<EngineProject>> changes = new TreeMap<>();
        changes.put("The working tree is not clean: README.md", in -> write(in, "README.md", "new\n"));
        changes.put("The plan is for the commit", in -> {
            write(in, "README.md", "new\n");
            quietly(in.repo::commit);
        });
        changes.put("These files are not in the commit, and not the same as where the plan was made: "
                + "src/main/resources/local.properties",
                in -> write(in, "src/main/resources/local.properties", "x=1\n"));
        changes.put("have other bytes than where the plan was made", in -> {
            // Git converts the line endings on their way into the commit, so it sees no difference.
            quietly(() -> in.repo.git("config", "core.autocrlf", "true"));
            write(in, "src/main/resources/names.txt", "one\r\ntwo\r\n");
        });
        changes.put("The graph is not the one of the plan", in -> write(in, "build/graph.json", "{}\n"));
        changes.put("other on the class path: library.jar", in -> in.classpath.set(1, "library.jar 3"));
        changes.put("includeTags was null and is [slow]", in -> in.discovery.put("includeTags", "[slow]"));
        changes.put("other classes are left out: p.Helper", in -> in.excluded.add("p.Helper"));
        changes.put(":it looks at other class files", in -> write(in, "build/classes/it/p/Other.class", "x"));
        changes.put("The toolchain is not the one of the plan: java was 21 and is 25",
                in -> in.toolchain.put("java", "25"));
        changes.put("it is not sealed with a key", in -> in.environment.put(Seal.KEY_VARIABLE, "secret"));
        int number = 0;
        for (Map.Entry<String, Consumer<EngineProject>> change : changes.entrySet()) {
            EngineProject other = copy("other" + ++number);
            change.getValue().accept(other);
            other.expect(2, "start-part", startPartRequest(other, "part-x", FIRST));
            assertTrue(other.errors.contains(change.getKey()), change.getKey() + "\n" + other.errors);
            assertFalse(Files.exists(run.resolve("part-x.json")), change.getKey());
            assertFalse(Files.exists(other.root.resolve("build/given.json")), change.getKey());
        }
        Map<String, Object> request = startPartRequest(one, "part-x", FIRST);
        Map<String, Object> project = new TreeMap<>(CanonicalJson.object(request.get("project"), "project"));
        project.put("projectDir", one.path("src"));
        request.put("project", project);
        one.expect(2, "start-part", request);
        assertTrue(one.errors.contains("The plan is for the project in the root directory of the repository, and this "
                + "build is for the project in src."), one.errors);
        assertFalse(Files.exists(run.resolve("part-x.json")));
    }

    private interface Step {
        void run() throws Exception;
    }

    private static void quietly(Step step) {
        try {
            step.run();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static void write(EngineProject in, String file, String content) {
        quietly(() -> in.repo.write(file, content));
    }

    /** Neither the baseline nor its commit is there, and a kill-switch of this clone has no say. */
    @Test
    void theCloneOfAPartNeedsOnlyTheCommit() throws Exception {
        start();
        Path root = temp.toRealPath().resolve("shallow");
        project.repo.git("-c", "core.autocrlf=false", "clone", "-q", "--depth", "1", "-c", "core.autocrlf=false",
                project.root.toUri().toString(), root.toString());
        try (Stream<Path> files = Files.walk(project.root.resolve("build"))) {
            for (Path file : files.toList()) {
                Files.copy(file, root.resolve(project.root.relativize(file).toString()));
            }
        }
        EngineProject shallow = new EngineProject(root);
        shallow.secondTask = FLOW;
        assertEquals("1", shallow.repo.git("rev-list", "--count", "HEAD").strip());
        shallow.repo.write(".test-gate/killswitch.json", "{}\n");
        part(shallow, FIRST, ":test AdderTest one()");
        part(shallow, SECOND, SECOND_GREEN);
        passed();
    }

    @Test
    void aPartFileMustBeForThisRun() throws Exception {
        start();
        Map<String, Object> request = startPartRequest(one, "part-x", Map.of(UNIT, List.of("p.Helper")));
        one.expect(4, "start-part", request);
        assertTrue(one.errors.contains("Configuration error (testGatePart): The plan does not have p.Helper of :test"),
                one.errors);
        request = startPartRequest(one, "part-x", FIRST);
        one.repo.write("build/mine.json",
                "{\"schemaVersion\": 1, \"recordingId\": \"of a recording\", \"tests\": {\":test\": \"*\"}}");
        one.expect(4, "start-part", request);
        assertTrue(one.errors.contains("The part file is for of a recording, and the run in"), one.errors);
        assertFalse(Files.exists(run.resolve("part-x.json")));
    }

    @Test
    void inAScopedRunAllOfATaskIsItsSelectedClasses() throws Exception {
        mode = "authoritative";
        start();
        one.expect(0, "start-part", startPartRequest(one, "part-x", Map.of(FLOW, "*")));
        assertEquals(Map.of("recordingId", runId, "exact", true, "tests", Map.of(
                UNIT, Map.of("all", false, "given", List.of(), "others", ADDER),
                FLOW, Map.of("all", false, "given", ADDER, "others", List.of()))), one.json("build/given.json"));
        assertEquals(Map.of(FLOW, ADDER), file("part-x").get("tests"));

        rewrite("part-x.json", part -> part.put("tests", Map.of(FLOW, "*")));
        unfinished.add("part-x");
        refused("it has all of :it, and the plan only selected classes");
    }

    // A part keeps only what is right.

    @Test
    void whatChangesDuringTheTestsLeavesTheTryUnfinished() throws Exception {
        start();
        Map<String, Consumer<EngineProject>> changes = new TreeMap<>();
        changes.put("The working tree is not clean: src/main/java/p/Adder.java",
                in -> write(in, "src/main/java/p/Adder.java", EngineProject.adder("a - b")));
        changes.put("The plan is for the commit", in -> {
            write(in, "README.md", "new\n");
            quietly(in.repo::commit);
        });
        changes.put("src/main/resources/local.properties",
                in -> write(in, "src/main/resources/local.properties", "x=1\n"));
        changes.put("STALE_EXECUTION: The results of :test belong to another run",
                in -> write(in, "build/marker", "part-other"));
        changes.put("it has a result of p.UpperTest of :test, which it was not given",
                in -> quietly(() -> in.report("UpperTest", "one()")));
        changes.put("The plan does not know this class. Give all of :test to one part (\"*\")",
                in -> quietly(() -> in.report("Helper", "one()")));
        changes.put("it ran :it, of which it was given nothing", in -> write(in, "build/itmarker", "part-x"));
        changes.put("TEST_OWNERS: :test has test reports", in -> quietly(
                () -> Files.delete(in.root.resolve("build/marker"))));
        int number = 0;
        for (Map.Entry<String, Consumer<EngineProject>> change : changes.entrySet()) {
            EngineProject other = copy("other" + ++number);
            clear(other);
            Files.deleteIfExists(run.resolve("part-x.json"));
            Files.deleteIfExists(run.resolve("staging/part-x.json.reserved"));
            other.expect(0, "start-part", startPartRequest(other, "part-x", FIRST));
            run(other, "part-x", ":test AdderTest one()");
            change.getValue().accept(other);
            other.expect(2, "finish-part", finishRequest(other, "part-x", FIRST));
            assertTrue(other.errors.contains(change.getKey()), change.getKey() + "\n" + other.errors);
            assertEquals("STARTED", file("part-x").get("state"), change.getKey());
        }
    }

    @Test
    void aTryEndsOnceAndWithWhatItWasGiven() throws Exception {
        start();
        String attempt = startPart(one, FIRST);
        run(one, attempt, ":test AdderTest one()");
        one.expect(2, "finish-part", finishRequest(one, attempt, SECOND));
        assertTrue(one.errors.contains("is not the file that this build started"), one.errors);
        one.expect(0, "finish-part", finishRequest(one, attempt, FIRST));
        one.expect(2, "finish-part", finishRequest(one, attempt, FIRST));
        assertTrue(one.errors.contains("is not the file that this build started"), one.errors);
    }

    @Test
    void aTryNeverReplacesAnother() throws Exception {
        start();
        String red = part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        String content = Files.readString(run.resolve(red + ".json"));
        for (boolean copied : List.of(false, true)) {
            if (copied) {
                // Another machine gets the files of the run, and has no use for this directory.
                delete(run.resolve("staging"));
            }
            two.expect(2, "start-part", startPartRequest(two, red, SECOND));
            assertTrue(two.errors.contains(red + ".json is the file of a try that has already started"), two.errors);
            assertEquals(content, Files.readString(run.resolve(red + ".json")));
            assertFalse(Files.exists(two.root.resolve("build/given.json")));
        }
        // A build that has the name and has not written the file yet.
        Files.writeString(run.resolve("staging/part-y.json.reserved"), "");
        one.expect(2, "start-part", startPartRequest(one, "part-y", FIRST));
        assertTrue(one.errors.contains("part-y.json is the file of a try that has already started"), one.errors);
        assertFalse(Files.exists(run.resolve("part-y.json")));
    }

    // Nothing gets lost.

    @Test
    void everyClassNeedsExactlyOnePart() throws Exception {
        start();
        refused("No part has finished.", "No part has these test classes of :test: p.AdderTest, p.UpperTest.");
        part(one, FIRST, ":test AdderTest one()");
        refused("No part has these test classes of :test: p.UpperTest.",
                "No part has these test classes of :it: p.AdderTest, p.FlowTest.");
        part(two, SECOND, SECOND_GREEN);
        part(one, Map.of(UNIT, List.of("p.AdderTest", "p.UpperTest")), ":test AdderTest one()",
                ":test UpperTest one()");
        refused("p.AdderTest of :test is in more than one part", "p.UpperTest of :test is in more than one part");
    }

    @Test
    void aTaskThatDidNotRunIsNotExecuted() throws Exception {
        start();
        part(one, FIRST, ":test AdderTest one()");
        // The patterns left no class file for the task of this part, so Gradle did not run it.
        part(two, Map.of(UNIT, List.of("p.UpperTest")));
        part(two, Map.of(FLOW, "*"), ":it AdderTest one()", ":it FlowTest one()");
        failed("TASK_NOT_EXECUTED: :test did not run, or did not finish.");
    }

    /** In a full run, only one part with the whole task can find what the graph does not know. */
    @Test
    void aTaskWithoutAKnownTestNeedsAPartInAFullRun() throws Exception {
        for (EngineProject in : List.of(project, one, two)) {
            in.excluded.addAll(List.of("p.FlowTest", "p.AdderTest", "p.UpperTest"));
            in.repo.write("build/classes/it/p/Script.class", "x");
        }
        forceFull = true;
        start();
        assertEquals(Map.of(UNIT, List.of(), FLOW, List.of()), CanonicalJson.readFile(run.resolve("plan.json"))
                .get("tests"));
        part(one, Map.of(UNIT, "*"), UNIT);
        refused("No part has :it. The gate knows no test in its classes");

        // It was given, and it left no marker: an action of the task ended it before its tests, for example. So
        // nobody knows whether it has a test after all.
        part(two, Map.of(FLOW, "*"));
        failed("TASK_NOT_EXECUTED: :it did not run, or did not finish.");
        assertFalse(project.errors.contains("TASK_NOT_EXECUTED: :test"), project.errors);
        part(two, Map.of(FLOW, "*"), FLOW);
        verify(2);
        assertFalse(project.errors.contains("TASK_NOT_EXECUTED"), project.errors);
    }

    /** Both tasks have the new class in their class directories, and only one of them looks at it. */
    @Test
    void aTaskWhosePatternsLeaveOutAllOfItsTestsHasNothingToFinish() throws Exception {
        mode = "authoritative";
        project = new EngineProject(temp.toRealPath().resolve("shared"));
        project.secondTask = FLOW;
        project.splitByTag = true;
        project.repo.write(".gitignore", "build/\n");
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        project.repo.write("src/test/java/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.commit();
        project.graph();
        project.shards(List.of(ran("AdderTest")), List.of(ran("AdderTest")));
        project.report("AdderTest", "one()");
        project.reportSecond("AdderTest", "one()");
        project.expect(0, "merge", project.mergeRequest());
        project.repo.write("src/test/java/p/NewTest.java",
                EngineProject.test("New", "one", "new Adder().add(1, 2);"));
        project.repo.commit();
        project.graph();
        clear(project);
        project.excludedFromSecond.add("p.NewTest");
        assertEquals(Map.of(UNIT, List.of("p.NewTest"), FLOW, List.of()), start().get("tests"));
        assertEquals(Map.of(UNIT, List.of("p.NewTest"), FLOW, List.of("p.NewTest")),
                project.json("build/selection.json").get("selectedTests"));
        part(project, Map.of(UNIT, "*"), ":test NewTest one()");
        passed();
    }

    // A try that did not finish.

    @Test
    void anUnfinishedTryStopsTheVerdictUntilTheUserNamesIt() throws Exception {
        start();
        String broken = startPart(one, FIRST);
        bothGreen();
        refused(broken + ".json is not finished. Its build may still run", "-PtestGateUnfinished=" + broken);

        unfinished.add("part-2");
        refused("-PtestGateUnfinished names part-2, which is no unfinished try of this run");
        unfinished.set(0, "part-unknown");
        refused("-PtestGateUnfinished names part-unknown");

        unfinished.set(0, broken);
        passed();
        assertTrue(project.output.contains("Note: " + broken + " did not finish"), project.output);
        assertEquals(Map.of("attemptId", broken, "state", "STARTED", "counted", false, "tests", FIRST, "failed",
                Map.of()), CanonicalJson.array(project.json("build/receipt.json").get("parts"), "parts").getFirst());
    }

    // A part that ran again.

    @Test
    void aRepeatThatRanTheSameTestsMakesAChosenTestGreen() throws Exception {
        start();
        String red = part(one, FIRST, ":test AdderTest !one()");
        part(two, SECOND, SECOND_GREEN);
        failed("TEST_FAILED: p.AdderTest failed in :test.");
        String green = part(two, FIRST, ":test AdderTest one()");
        passed();
        assertFalse(tripped());
        assertTrue(project.output.contains("Note: p.AdderTest of :test failed in " + red
                + " and passed when the part was repeated."), project.output);
        List<Object> counted = CanonicalJson.array(project.json("build/receipt.json").get("parts"), "parts").stream()
                .filter(part -> Boolean.TRUE.equals(CanonicalJson.object(part, "part").get("counted")))
                .map(part -> CanonicalJson.object(part, "part").get("attemptId")).toList();
        assertEquals(List.of("part-2", green), counted);
    }

    /** For example because an assumption of the test does not hold the second time. */
    @Test
    void aRepeatThatDidNotRunTheFailedTestSaysNothing() throws Exception {
        start();
        part(two, SECOND, SECOND_GREEN);
        String red = part(one, FIRST, ":test AdderTest one() !added() added()");
        for (String repeat : List.of(":test AdderTest one() ?added()", ":test AdderTest one()", UNIT,
                ":test AdderTest one() added()")) {
            String green = part(one, FIRST, repeat);
            failed("TEST_FAILED: p.AdderTest failed in :test.");
            assertTrue(project.output.contains(green + " has no failure and does not make up for " + red
                    + ": p.AdderTest ran 'added()' 2 times in :test"), project.output);
        }
        part(one, FIRST, ":test AdderTest one() added() added()");
        passed();
    }

    @Test
    void aFailureOutsideOfATestStays() throws Exception {
        start();
        part(two, SECOND, SECOND_GREEN);
        String red = startPart(one, FIRST);
        run(one, red, UNIT);
        one.repo.write("build/results/TEST-p.AdderTest.xml", "<testsuite name=\"p.AdderTest\" failures=\"1\">"
                + "<testcase name=\"one()\" classname=\"p.AdderTest\"/></testsuite>\n");
        one.expect(2, "finish-part", finishRequest(one, red, FIRST));
        assertEquals(Map.of(UNIT, ADDER), file(red).get("failedOutsideTests"));
        part(one, FIRST, ":test AdderTest one()");
        failed("TEST_FAILED: p.AdderTest failed in :test.");
        assertTrue(project.output.contains("p.AdderTest of :test failed outside of its tests"), project.output);

        // The same if nothing but the failure is there.
        rewrite(red + ".json", part -> {
            part.put("failedOutsideTests", Map.of());
            Map<String, Object> counts = new TreeMap<>(Map.of("tests", 0, "skipped", 0, "failed", 1,
                    "methods", Map.of(), "skippedMethods", Map.of()));
            part.put("results", Map.of(UNIT, Map.of("p.AdderTest", counts)));
        });
        failed("TEST_FAILED: p.AdderTest failed in :test.");
    }

    /** Without this, a try in which a test was skipped could never be made good, because its name comes first. */
    @Test
    void ofSeveralGreenTriesTheOneWithTheMostTestsCounts() throws Exception {
        start();
        part(one, FIRST, ":test AdderTest ?one()");
        part(two, SECOND, SECOND_GREEN);
        verify(2);
        part(one, FIRST, ":test AdderTest one()");
        passed();
    }

    // What the selector would have missed.

    @Test
    void aMissedFailureCountsAlsoIfARepeatPassed() throws Exception {
        start();
        part(one, FIRST, ":test AdderTest one()");
        part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        part(two, SECOND, SECOND_GREEN);
        failed("MISSED_FAILURE: p.UpperTest failed in :test, but the selector would not have chosen it.");
        assertFalse(project.errors.contains("TEST_FAILED"), project.errors);
        assertTrue(project.output.contains("It would have MISSED the 1 test class that failed."), project.output);
        assertEquals(Map.of(UNIT, List.of("p.UpperTest")), project.json(".test-gate/killswitch.json")
                .get("missedFailures"));

        mode = "authoritative";
        project.expect(0, "plan", planRequest());
        assertEquals(List.of("KILLSWITCH_ACTIVE"), EngineProject.codes(project.json("build/selection.json")));
    }

    @Test
    void aMissedFailureTripsTheSwitchAlsoIfTheRunIsRefused() throws Exception {
        start();
        String broken = startPart(one, FIRST);
        part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        Files.writeString(run.resolve("part-damaged.json"), "{");
        refused("MISSED_FAILURE: p.UpperTest failed in :test", broken + ".json is not finished",
                "part-damaged.json cannot be used", "No part has these test classes of :test: p.AdderTest.");
        assertTrue(tripped());
    }

    @Test
    void aFileThatCannotBeReadHidesNoMissedFailure() throws Exception {
        start();
        // Before and after the other one in the order of the names.
        String first = part(one, FIRST, ":test AdderTest one()");
        part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        Closeable locked = unreadable(run.resolve(first + ".json"));
        try {
            refused("MISSED_FAILURE: p.UpperTest failed in :test", first + ".json cannot be used: it cannot be read: ",
                    "No part has these test classes of :test: p.AdderTest.");
        } finally {
            locked.close();
        }
        assertTrue(tripped());
    }

    /** Windows refuses to read a part of a file that somebody locked, and elsewhere the permissions decide. */
    private static Closeable unreadable(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Set<PosixFilePermission> before = Files.getPosixFilePermissions(file);
            Files.setPosixFilePermissions(file, Set.of());
            assumeFalse(Files.isReadable(file), "This user can read every file");
            return () -> Files.setPosixFilePermissions(file, before);
        }
        FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
        channel.lock();
        return channel;
    }

    /** Both ways to a verdict look at the switch after everything else that they read. */
    @Test
    void aSwitchThatTripsDuringTheVerificationCounts() throws Exception {
        mode = "authoritative";
        start();
        part(one, FIRST, ":test AdderTest one()");
        part(two, Map.of(FLOW, "*"), ":it AdderTest one()");
        Map<String, Object> again = planRequest();
        again.put("repeatRun", run.toString());
        project.expect(0, "plan", again);
        tripWhenGitReadsTheTree();
        project.expect(2, "verify-parts", verifyPartsRequest());
        assertTrue(project.errors.contains("KILLSWITCH_ACTIVE: The kill-switch was tripped after"), project.errors);
    }

    @Test
    void aSwitchThatTripsDuringTheVerificationOfOneBuildCounts() throws Exception {
        mode = "authoritative";
        project.expect(0, "plan", planRequest());
        run(project, (String) project.json("build/selection.json").get("planId"), ":test AdderTest one()",
                ":it AdderTest one()");
        project.expect(0, "verify", project.verifyRequest());
        tripWhenGitReadsTheTree();
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("KILLSWITCH_ACTIVE: The kill-switch was tripped after"), project.errors);
    }

    /**
     * Another build does it at that moment. Here a filter does, which Git runs when it compares the file. It writes
     * the file once: Git runs it for each look at the tree, and a look at a file that is just being written again
     * differs from the one before.
     */
    private void tripWhenGitReadsTheTree() throws Exception {
        assertFalse(tripped());
        project.repo.git("config", "filter.trip.clean", "test -s .test-gate/killswitch.json || echo {} > .test-gate/killswitch.json; cat");
        project.repo.write(".git/info/attributes", "src/main/resources/names.txt filter=trip\n");
    }

    @Test
    void onlyTheResultsOfThisRunTripTheSwitch() throws Exception {
        start();
        String red = part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        String own = runId;
        // The user keeps the id apart from the directory, so an old directory is noticed.
        runId = "another run";
        Map<String, Object> again = planRequest();
        again.put("repeatRun", run.toString());
        project.expect(0, "plan", again);
        project.expect(4, "verify-parts", verifyPartsRequest());
        assertTrue(project.errors.contains("Configuration error (testGateRunId): The run in " + run + " is " + own
                + ", and not another run"), project.errors);
        assertFalse(tripped());

        runId = own;
        rewrite(red + ".json", part -> part.put("recordingId", "another run"));
        refused("it belongs to the run another run");
        rewrite(red + ".json", part -> {
            part.put("recordingId", own);
            part.put("planSha256", "0");
        });
        refused("it was made with another file of the plan");
        rewrite(red + ".json", part -> {
            part.put("planSha256", planSha256());
            part.put("executed", List.of());
        });
        refused("it has results of :test, which did not finish there");
        rewrite(red + ".json", part -> part.put("tests", Map.of(FLOW, "*")));
        assertFalse(tripped());
    }

    @Test
    void theUserCanSwitchTheTripOffAndNameInfrastructure() throws Exception {
        start();
        part(one, FIRST, ":test AdderTest one()");
        part(two, SECOND, ":test UpperTest !one()", ":it AdderTest one()", ":it FlowTest one()");
        Map<String, Object> again = planRequest();
        again.put("repeatRun", run.toString());
        project.expect(0, "plan", again);
        Map<String, Object> request = verifyPartsRequest();
        request.put("tripOnMissedFailure", false);
        project.expect(2, "verify-parts", request);
        assertTrue(project.errors.contains("MISSED_FAILURE"), project.errors);
        project.expect(0, "plan", again);
        request = verifyPartsRequest();
        request.put("infrastructureFailures", List.of("p.UpperTest"));
        project.expect(2, "verify-parts", request);
        assertFalse(project.errors.contains("MISSED_FAILURE"), project.errors);
        assertFalse(tripped());
    }

    // Only the evidence of this run, and all of it.

    @Test
    void aTryThatIsMissingIsNoticedByLaterOnes() throws Exception {
        start();
        String red = part(one, FIRST, ":test AdderTest !one()");
        part(two, SECOND, SECOND_GREEN);
        Path kept = temp.resolve("kept.json");
        Files.move(run.resolve(red + ".json"), kept);
        // Nobody saw the first try after it was gone, but the second part did.
        part(one, FIRST, ":test AdderTest one()");
        refused(red + ".json is missing. It was there when part-2.json started");
        Files.move(kept, run.resolve(red + ".json"));
        passed();
    }

    /** The named limit of the contract: a file that goes before any other part starts leaves no trace. */
    @Test
    void aTryThatNobodySawIsNotMissed() throws Exception {
        start();
        String red = part(one, FIRST, ":test AdderTest !one()");
        Files.delete(run.resolve(red + ".json"));
        bothGreen();
        passed();
    }

    @Test
    void theDirectoryHasOnlyItsOwnFiles() throws Exception {
        start();
        bothGreen();
        Files.copy(run.resolve("part-1.json"), run.resolve("part-copy.json"));
        refused("part-copy.json cannot be used: it is a copy of part-1.json");
        Files.delete(run.resolve("part-copy.json"));

        Files.writeString(run.resolve("notes.txt"), "x");
        refused("notes.txt does not belong into");
        two.expect(2, "start-part", startPartRequest(two, "part-x", FIRST));
        assertTrue(two.errors.contains("notes.txt does not belong into"), two.errors);
        Files.delete(run.resolve("notes.txt"));

        String content = Files.readString(run.resolve("part-1.json"));
        Files.writeString(run.resolve("part-1.json"), content.replace("\"counted\"", "").replace("one()", "two()"));
        refused("part-1.json cannot be used: its content does not match its seal");
        Files.writeString(run.resolve("part-1.json"), content);

        // What a build that was killed while it wrote leaves is no file of the run.
        Files.writeString(run.resolve("staging/part-3.json123.tmp"), "{");
        passed();
    }

    /** On Windows a junction, which every user can create. */
    @Test
    void aLinkIsNoDirectoryOfTheRun() throws Exception {
        start();
        bothGreen();
        Path moved = temp.toRealPath().resolve("moved");
        Files.move(run.resolve("staging"), moved);
        assumeTrue(Links.createAny(run.resolve("staging"), moved));
        refused("staging does not belong into");
        Files.delete(run.resolve("staging"));

        Path real = temp.toRealPath().resolve("real");
        Files.move(run, real);
        assumeTrue(Links.createAny(run, real));
        one.expect(4, "start-part", startPartRequest(one, "part-x", FIRST));
        assertTrue(one.errors.contains("A link is not followed."), one.errors);
        project.expect(4, "verify-parts", verifyPartsRequest());
        assertTrue(project.errors.contains("A link is not followed."), project.errors);
        Files.delete(run);
        Files.move(real, run);
        passed();
    }

    @Test
    void aLinkIsNoFileOfTheRun() throws Exception {
        start();
        bothGreen();
        Path outside = temp.toRealPath().resolve("outside.json");
        Files.move(run.resolve("part-1.json"), outside);
        assumeTrue(Links.SYMBOLIC.create(run.resolve("part-1.json"), outside));
        refused("part-1.json does not belong into");
    }

    @Test
    void aDamagedPlanIsNoPlan() throws Exception {
        start();
        Path file = run.resolve("plan.json");
        String content = Files.readString(file);
        Files.writeString(file, content.replace("p.UpperTest", "p.LowerTest"));
        String damaged = "plan.json cannot be used: its content does not match its seal.";
        one.expect(2, "start-part", startPartRequest(one, "part-x", FIRST));
        assertTrue(one.errors.contains(damaged), one.errors);
        project.expect(2, "verify-parts", verifyPartsRequest());
        assertTrue(project.errors.contains(damaged), project.errors);
        Files.writeString(file, content);
        bothGreen();
        passed();
    }

    /** Also without a key, because the last step makes the plan again. */
    @Test
    void nobodyTakesATestOutOfThePlan() throws Exception {
        start();
        rewrite("plan.json", plan -> {
            Map<String, Object> selection = new TreeMap<>(CanonicalJson.object(plan.get("selection"), "selection"));
            selection.put("selectedTests", Map.of(UNIT, ADDER, FLOW, List.of()));
            selection.remove("selectionSha256");
            selection.put("selectionSha256",
                    Digests.sha256(CanonicalJson.write(selection)));
            plan.put("selection", selection);
            plan.put("tests", selection.get("selectedTests"));
        });
        part(one, FIRST, ":test AdderTest one()");
        refused("The plan of the run is not the one that this checkout makes now: selectedTests");

        rewrite("plan.json", plan -> plan.put("tests", Map.of(UNIT, List.of(), FLOW, List.of())));
        project.expect(2, "verify-parts", verifyPartsRequest());
        assertTrue(project.errors.contains("Its members do not agree with the selection in it"), project.errors);
    }

    @Test
    void theLastStepNeedsThePropertiesAndTheCheckoutOfTheFirst() throws Exception {
        start();
        bothGreen();
        mode = "authoritative";
        refused("decision was FULL and is SCOPED", "mode was shadow and is authoritative");
        mode = "shadow";
        forceFull = true;
        refused("is not the one that this checkout makes now: escalations");
        forceFull = false;
        project.classpath.set(1, "library.jar 3");
        refused("The setup of :test is not the one of the plan: other on the class path: library.jar");
        project.classpath.set(1, "library.jar 2");
        project.toolchain.put("java", "25");
        refused("toolchain");
        project.toolchain.put("java", "21");
        project.repo.write("README.md", "new\n");
        refused("dirty was false and is true");
        project.repo.commit();
        project.graph();
        refused("headCommit was");
        project.repo.git("reset", "-q", "--hard", "HEAD~1");
        project.graph();
        passed();
    }

    @Test
    void theKillSwitchIsTheOneOfThePlan() throws Exception {
        String killSwitch = ".test-gate/killswitch.json";
        mode = "authoritative";
        // Active when the run was planned, and cleared since then.
        project.repo.write(killSwitch, "{\"headCommit\": \"x\", \"missedFailures\": {}}\n");
        assertEquals(List.of("KILLSWITCH_ACTIVE"), EngineProject.codes(CanonicalJson.object(start().get("selection"),
                "selection")));
        bothGreen();
        passed();
        Files.delete(project.root.resolve(killSwitch));
        passed();

        // Not active then, and active now: a scoped run is not good enough any more.
        delete(run);
        assertEquals(Map.of(UNIT, ADDER, FLOW, ADDER), start().get("tests"));
        part(one, Map.of(UNIT, "*", FLOW, "*"), ":test AdderTest one()", ":it AdderTest one()");
        passed();
        project.repo.write(killSwitch, "{}\n");
        failed("KILLSWITCH_ACTIVE: The kill-switch was tripped after the tests were selected.");
        Files.delete(project.root.resolve(killSwitch));

        // A full run is.
        delete(run);
        mode = "shadow";
        start();
        bothGreen();
        project.repo.write(killSwitch, "{}\n");
        passed();
    }

    @Test
    void aPartIsNoRunOfItsOwn() throws Exception {
        start();
        String attempt = part(project, FIRST, ":test AdderTest one()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("STALE_EXECUTION: The results of :test belong to another plan"),
                project.errors);
        assertEquals("GATE_PART", file(attempt).get("type"));
        Map<String, Object> check = project.checkReceiptRequest();
        check.put("receipt", run.resolve(attempt + ".json").toString());
        check.put("modes", List.of("shadow"));
        project.expect(2, "check-receipt", check);
        assertTrue(project.errors.contains("RECEIPT_TYPE"), project.errors);
    }

    @Test
    void withAKeyEveryStepNeedsIt() throws Exception {
        for (EngineProject in : List.of(project, one, two)) {
            in.environment.put(Seal.KEY_VARIABLE, "secret");
        }
        // The baseline has a plain seal, so this plan runs everything.
        start();
        bothGreen();
        verify(0);
        assertEquals("hmac-sha256", project.json("build/receipt.json").get("sealAlgorithm"));
        rewrite("part-1.json", part -> { });
        refused("part-1.json cannot be used: it is not sealed with a key");
        rewrite("plan.json", plan -> { });
        one.expect(2, "start-part", startPartRequest(one, "part-x", FIRST));
        assertTrue(one.errors.contains("plan.json cannot be used: it is not sealed with a key"), one.errors);
    }
}
