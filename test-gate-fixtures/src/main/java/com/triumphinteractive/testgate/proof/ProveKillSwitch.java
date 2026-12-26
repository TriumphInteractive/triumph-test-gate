package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Drill for the kill-switch with the published plugins. A test reads the source text of a class, which the gate cannot
 * know, and then a comment in that file changes. The drill checks that only a real miss trips the switch, that the
 * switch forces full runs, and that nothing but a reason clears it.
 */
public final class ProveKillSwitch {

    private static final String APP = "spring-boot-app";
    private static final String HIDDEN_TEST = "com.example.teashop.HiddenReadTest";
    private static final String READ_FILE = "src/main/java/com/example/teashop/order/OrderNumbers.java";
    private static final String CONFIGURATION = "src/main/resources/application.yml";
    private static final String KILL_SWITCH = ".test-gate/killswitch.json";
    private static final String AUDIT_LOG = ".test-gate/killswitch-audit.log";
    private static final String REASON = "Drill: the test reads a source file";
    private static final String SHADOW = "-PdrillMode=shadow";

    private static final String TEST_SOURCE = """
            package com.example.teashop;

            import static org.junit.jupiter.api.Assertions.assertFalse;

            import java.nio.file.Files;
            import java.nio.file.Path;
            import org.junit.jupiter.api.Test;

            class HiddenReadTest {

                @Test
                void sourceHasNoOpenTask() throws Exception {
                    assertFalse(Files.readString(Path.of("%s")).contains("OPEN TASK"));
                }
            }
            """.formatted(READ_FILE);

    private static final String BUILD_SCRIPT = """

            testGate {
                mode = providers.gradleProperty('drillMode').orElse('authoritative')
                shadow {
                    infrastructureFailures = providers.gradleProperty('drillInfrastructure').map { [it] }.orElse([])
                }
            }
            """;

    private final Path logs;
    private final Workspace workspace;
    private final List<Map<String, Object>> checks = new ArrayList<>();
    private String step;
    private int failed;

    private ProveKillSwitch(Path logs, Workspace workspace) {
        this.logs = logs;
        this.workspace = workspace;
    }

    /** @param args root of the repository, plugin version, lane, output directory */
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path work = Path.of(args[3]);
        Revision revision = Revision.of(root);
        System.out.println("Kill-switch drill on " + args[2] + " at " + revision);
        Workspace.delete(work);
        Files.createDirectories(work.resolve("logs"));
        SortedMap<String, String> versions = Lanes.versions(root, args[2], APP);
        Workspace workspace = Workspace.fromFixture(root, APP, work.resolve("workspace"), versions, args[1]);
        ProveKillSwitch drill = new ProveKillSwitch(work.resolve("logs"), workspace);
        drill.run();

        SortedMap<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("app", APP);
        document.put("lane", args[2]);
        document.put("versions", versions);
        revision.addTo(document);
        document.put("checks", drill.checks);
        CanonicalJson.writeFile(work.resolve("result.json"), document);
        System.out.printf("%d of %d checks passed. Results: %s%n", drill.checks.size() - drill.failed,
                drill.checks.size(), work.resolve("result.json"));
        System.exit(drill.failed == 0 ? 0 : 1);
    }

    private void run() throws IOException, InterruptedException {
        Files.writeString(workspace.file("src/test/java/com/example/teashop/HiddenReadTest.java"), TEST_SOURCE);
        Path build = workspace.file("build.gradle");
        Files.writeString(build, Files.readString(build) + BUILD_SCRIPT);
        workspace.git("add", "-A");
        workspace.git("commit", "-q", "-m", "Drill");
        if (gradle("baseline", "-PtestGateCollect=true", "testGateMergeCoverage") != 0) {
            throw new IllegalStateException("The recording failed, see " + logs.resolve("baseline.log"));
        }
        Map<String, Object> coverage = read(".test-gate/baseline/coverage.json");
        SortedSet<String> all = classes(coverage.get("inventory"));

        new Mutant.Edit(READ_FILE, "public final class OrderNumbers {", "// OPEN TASK\npublic final class OrderNumbers {")
                .apply(workspace.file("."));

        int exit = gradle("invisible-dependency", "testGateVerify");
        check("the gate passes, because it cannot see what the test reads", exit == 0);
        check("the decision is SCOPED", "SCOPED".equals(selection("decision")));
        check("the test is not selected", !classes(selection("wouldSelect")).contains(HIDDEN_TEST));

        exit = gradle("infrastructure-failure", SHADOW, "-PdrillInfrastructure=" + HIDDEN_TEST, "testGateVerify");
        checkOnlyTheHiddenTestFailed(exit, all);
        check("naturalDecision is SCOPED", "SCOPED".equals(selection("naturalDecision")));
        check("a listed infrastructure failure does not trip the switch", !exists(KILL_SWITCH));

        Path configuration = workspace.file(CONFIGURATION);
        byte[] original = Files.readAllBytes(configuration);
        Files.writeString(configuration, Files.readString(configuration) + "\n# drill\n");
        exit = gradle("natural-full", SHADOW, "testGateVerify");
        checkOnlyTheHiddenTestFailed(exit, all);
        check("naturalDecision is FULL", "FULL".equals(selection("naturalDecision")));
        check("a failure in a run that was FULL anyway does not trip the switch", !exists(KILL_SWITCH));
        Files.write(configuration, original);

        exit = gradle("missed-failure", SHADOW, "testGateVerify");
        checkOnlyTheHiddenTestFailed(exit, all);
        check("naturalDecision is SCOPED", "SCOPED".equals(selection("naturalDecision")));
        check("the receipt names the miss", codes("receipt.json", "problems").contains("MISSED_FAILURE"));
        check("the switch has tripped", exists(KILL_SWITCH));
        if (!exists(KILL_SWITCH)) {
            throw new IllegalStateException("The switch did not trip, see " + logs.resolve("missed-failure.log"));
        }
        check("the switch names the missed test",
                classes(read(KILL_SWITCH).get("missedFailures")).equals(new TreeSet<>(List.of(HIDDEN_TEST))));
        byte[] tripped = Files.readAllBytes(workspace.file(KILL_SWITCH));

        exit = gradle("forced-full", "testGateVerify");
        checkForcedFull(all);
        checkOnlyTheHiddenTestFailed(exit, all);

        exit = gradle("clean", "clean");
        check("clean succeeds", exit == 0);
        check("clean removes the build directory", !exists("build/test-gate"));
        check("clean keeps the switch", sameSwitch(tripped));
        exit = gradle("after-clean", "testGatePlan");
        check("the plan succeeds", exit == 0);
        checkForcedFull(all);

        exit = gradle("clear-without-reason", "testGateClearKillSwitch");
        check("the task fails", exit != 0);
        check("the message asks for a reason",
                Files.readString(logs.resolve("clear-without-reason.log")).contains("needs --reason"));
        check("the switch is unchanged", sameSwitch(tripped));
        check("the audit log has no entry", !exists(AUDIT_LOG));

        exit = gradle("clear-with-reason", "testGateClearKillSwitch", "--reason", REASON);
        check("the task succeeds", exit == 0);
        check("the switch is gone", !exists(KILL_SWITCH));
        List<String> firstLog = auditLog();
        check("the audit log has the reason and the digest of the switch",
                firstLog.size() == 1 && isEntry(firstLog.getFirst(), REASON, tripped));

        exit = gradle("scoped-again", "testGateVerify");
        check("the gate passes", exit == 0);
        check("the decision is SCOPED", "SCOPED".equals(selection("decision")));

        // The same switch again, put back by hand, because only the audit log matters here.
        Files.write(workspace.file(KILL_SWITCH), tripped);
        exit = gradle("second-clear", "testGateClearKillSwitch", "--reason", "Drill: second time");
        List<String> secondLog = auditLog();
        check("the task succeeds", exit == 0);
        check("the entry is appended", secondLog.size() == 2 && firstLog.equals(secondLog.subList(0, 1))
                && isEntry(secondLog.getLast(), "Drill: second time", tripped));
    }

    private void checkOnlyTheHiddenTestFailed(int exit, SortedSet<String> all) throws IOException {
        check("the gate fails", exit != 0);
        check("the decision is FULL", "FULL".equals(selection("decision")));
        SortedSet<String> executed = new TreeSet<>();
        SortedSet<String> red = new TreeSet<>();
        CanonicalJson.object(read("build/test-gate/receipt.json").get("executedInventory"), "executedInventory")
                .forEach((task, tests) -> CanonicalJson.object(tests, task).forEach((test, counts) -> {
                    executed.add(test);
                    if (CanonicalJson.number(CanonicalJson.object(counts, test).get("failed"), "failed") > 0) {
                        red.add(test);
                    }
                }));
        check("every test of the baseline ran", executed.equals(all));
        check("only the test with the invisible dependency failed", red.equals(new TreeSet<>(List.of(HIDDEN_TEST))));
        if ("SCOPED".equals(selection("naturalDecision"))) {
            check("the selection would not have had it", !classes(selection("wouldSelect")).contains(HIDDEN_TEST));
        }
    }

    private void checkForcedFull(SortedSet<String> all) throws IOException {
        check("the plan is authoritative and FULL", "authoritative".equals(selection("mode"))
                && "FULL".equals(selection("decision")) && classes(selection("selectedTests")).equals(all));
        check("KILLSWITCH_ACTIVE is the only reason",
                codes("selection.json", "escalations").equals(new TreeSet<>(List.of("KILLSWITCH_ACTIVE"))));
    }

    private int gradle(String name, String... arguments) throws IOException, InterruptedException {
        step = name;
        System.out.println(name + ": " + String.join(" ", arguments));
        // Results of the previous step must never be mistaken for those of this one.
        Files.deleteIfExists(workspace.file("build/test-gate/selection.json"));
        Files.deleteIfExists(workspace.file("build/test-gate/receipt.json"));
        return workspace.gradle(logs.resolve(name + ".log"), arguments);
    }

    private void check(String expectation, boolean met) {
        if (!met) {
            failed++;
        }
        checks.add(new TreeMap<>(Map.of("step", step, "expectation", expectation, "met", met)));
        System.out.println((met ? "  ok   " : "  FAIL ") + expectation);
    }

    private boolean exists(String path) {
        return Files.exists(workspace.file(path));
    }

    private boolean sameSwitch(byte[] expected) throws IOException {
        return exists(KILL_SWITCH) && Arrays.equals(expected, Files.readAllBytes(workspace.file(KILL_SWITCH)));
    }

    private Map<String, Object> read(String path) throws IOException {
        if (!exists(path)) {
            throw new IllegalStateException("No " + path + ", see " + logs.resolve(step + ".log"));
        }
        return CanonicalJson.readFile(workspace.file(path));
    }

    private Object selection(String member) throws IOException {
        return read("build/test-gate/selection.json").get(member);
    }

    private SortedSet<String> codes(String file, String member) throws IOException {
        SortedSet<String> codes = new TreeSet<>();
        for (Object reason : CanonicalJson.array(read("build/test-gate/" + file).get(member), member)) {
            codes.add(CanonicalJson.string(CanonicalJson.object(reason, member).get("code"), "code"));
        }
        return codes;
    }

    /** Test classes of all tasks, from a list or from an object with one member for each class. */
    private static SortedSet<String> classes(Object byTask) {
        SortedSet<String> result = new TreeSet<>();
        CanonicalJson.object(byTask, "tests").forEach((task, tests) -> result.addAll(tests instanceof Map
                ? CanonicalJson.object(tests, task).keySet() : CanonicalJson.strings(tests, task)));
        return result;
    }

    private List<String> auditLog() throws IOException {
        return exists(AUDIT_LOG) ? Files.readAllLines(workspace.file(AUDIT_LOG)) : List.of();
    }

    private static boolean isEntry(String line, String reason, byte[] killSwitch) {
        Map<String, Object> entry = CanonicalJson.parseObject(line);
        return reason.equals(entry.get("reason")) && Digests.sha256(killSwitch).equals(entry.get("killSwitchSha256"));
    }
}
