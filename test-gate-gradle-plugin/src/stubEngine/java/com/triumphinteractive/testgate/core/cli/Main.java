package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stand-in for the engine. Validates every request against docs/CONTRACTS.md, section 9, keeps a copy of it in
 * {@code build/stub/<command>.json}, and does as much as the plugin tests need. A file {@code stub/plan.json} scripts
 * the plan, a file {@code stub/exit-<command>} the exit code, and {@code stub/stderr-<command>} what it says then.
 * Exit codes as in the contract: 2 with one line {@code <CODE>: <sentence>} per problem, 4 with the one line
 * {@code Configuration error (<option>): <message>}.
 */
public final class Main {

    private static final Pattern ATTRIBUTE = Pattern.compile("<testsuite [^>]*>");
    private static final Set<String> MODES = Set.of("preflight", "shadow", "authoritative");
    private static final String RESERVED = "policy.perCallCallbacks";

    private final Map<String, Object> request;
    private final Path projectDir;

    private Main(Map<String, Object> request, Path projectDir) {
        this.request = request;
        this.projectDir = projectDir;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !args[1].equals("--request")) {
            throw new IllegalArgumentException("Usage: <command> --request <file>");
        }
        String command = args[0];
        Map<String, Object> request = CanonicalJson.readFile(Path.of(args[2]));
        validate(command, request);
        Path projectDir = command.equals("clear-killswitch")
                ? Path.of(string(request, "auditLog")).getParent().getParent()
                : Path.of(string(object(request, "project"), "projectDir"));
        CanonicalJson.writeFile(projectDir.resolve("build/stub/" + command + ".json"), request);
        Path exit = projectDir.resolve("stub/exit-" + command);
        if (Files.exists(exit)) {
            Path message = projectDir.resolve("stub/stderr-" + command);
            System.err.println(Files.exists(message) ? Files.readString(message).strip() : "scripted failure");
            System.exit(Integer.parseInt(Files.readString(exit).strip()));
        }
        Main main = new Main(request, projectDir);
        switch (command) {
            case "graph" -> CanonicalJson.writeFile(main.file("output"), Map.of("stub", true));
            case "plan" -> main.plan();
            case "verify" -> main.verify();
            case "merge" -> main.merge();
            case "explain" -> System.out.println("explained " + request.get("file") + " and " + request.get("test"));
            case "clear-killswitch" -> main.clear();
            case "check-receipt" -> main.checkReceipt();
            default -> throw new IllegalArgumentException(command);
        }
    }

    private void plan() throws Exception {
        Path script = projectDir.resolve("stub/plan.json");
        Map<String, Object> tasks = new TreeMap<>();
        object(request, "testTasks").keySet().forEach(task -> tasks.put(task, List.of()));
        Map<String, Object> selection = Files.exists(script) ? CanonicalJson.readFile(script)
                : new TreeMap<>(Map.of("decision", "FULL", "selectedTests", tasks));
        selection.put("planId", UUID.randomUUID().toString());
        selection.put("headGraphSha256", sha256(file("headGraph")));
        CanonicalJson.writeFile(file("output"), selection);
        writeSummary("stub plan: " + selection.get("decision") + "\n");
        System.out.println("stub plan: " + selection.get("decision"));
    }

    private void writeSummary(String text) throws IOException {
        if (request.get("summary") instanceof String path) {
            Path file = Path.of(path);
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, text);
        }
    }

    private void verify() throws Exception {
        Map<String, Object> selection = CanonicalJson.readFile(file("selection"));
        List<String> problems = new ArrayList<>();
        if (!sha256(file("headGraph")).equals(selection.get("headGraphSha256"))) {
            problems.add("graph changed since the plan");
        }
        Map<String, Object> reports = object(request, "junitXml");
        Map<String, Object> selected = object(selection, "selectedTests");
        List<String> executed = new ArrayList<>();
        for (Map.Entry<String, Object> report : reports.entrySet()) {
            Map<String, Boolean> results = results(Path.of((String) report.getValue()));
            Path marker = Path.of(string(object(request, "executions"), report.getKey()));
            boolean ran = Files.exists(marker) && Files.readString(marker).equals(selection.get("planId"));
            if (!results.isEmpty() && !ran) {
                problems.add("reports without an execution of " + report.getKey());
            }
            if (ran) {
                problems.addAll(ownersProblems(report.getKey(), string(selection, "planId")));
            }
            results.forEach((test, green) -> {
                executed.add(report.getKey() + " " + test);
                if (!green) {
                    problems.add("failed: " + test);
                }
            });
            for (Object test : CanonicalJson.array(selected.getOrDefault(report.getKey(), List.of()), "tests")) {
                if (!ran || !results.containsKey((String) test)) {
                    problems.add("not executed: " + test);
                }
            }
        }
        if (!problems.isEmpty()) {
            CanonicalJson.writeFile(file("output"), Map.of("type", "RUN", "outcome", "FAILED", "problems", problems));
            writeSummary("stub verify: FAILED\n");
            problems.forEach(System.err::println);
            System.exit(2);
        }
        CanonicalJson.writeFile(file("output"), Map.of("type", "RUN", "outcome", "PASSED", "executed", executed,
                "sealKey", System.getenv("TEST_GATE_SEAL_KEY") != null));
        writeSummary("stub verify: PASSED\n");
    }

    private void merge() throws Exception {
        Map<String, Object> shards = new TreeMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(file("shards"))) {
            for (Path file : files) {
                shards.put(file.getFileName().toString(), CanonicalJson.readFile(file));
            }
        }
        Set<String> recorded = new TreeSet<>();
        for (Object shard : shards.values()) {
            for (Object test : CanonicalJson.array(object(shard).get("tests"), "tests")) {
                recorded.add(object(shard).get("task") + " " + test);
            }
        }
        Set<String> executed = new TreeSet<>();
        for (Map.Entry<String, Object> report : object(request, "junitXml").entrySet()) {
            for (String test : results(Path.of((String) report.getValue())).keySet()) {
                executed.add(report.getKey() + " " + test);
            }
        }
        for (Map.Entry<String, Object> marker : object(request, "executions").entrySet()) {
            Path file = Path.of((String) marker.getValue());
            if (!Files.exists(file) || !Files.readString(file).equals(string(request, "recordingId"))) {
                System.err.println(marker.getKey() + " did not finish");
                System.exit(2);
            }
            List<String> owners = ownersProblems(marker.getKey(), string(request, "recordingId"));
            if (!owners.isEmpty()) {
                owners.forEach(System.err::println);
                System.exit(2);
            }
        }
        if (executed.isEmpty() || !recorded.equals(executed)) {
            System.err.println("recorded " + recorded + ", but executed " + executed);
            System.exit(2);
        }
        CanonicalJson.writeFile(file("outputCoverage"), Map.of("shards", shards));
        CanonicalJson.writeFile(file("outputGraph"), CanonicalJson.readFile(file("headGraph")));
        CanonicalJson.writeFile(file("outputReceipt"), Map.of("type", "BASELINE"));
    }

    /**
     * A task that ran its tests has written its test owners: one file, canonical, for this task and this run, also if
     * it has no result. The tests of the plugin compare the results with the reports themselves.
     */
    private List<String> ownersProblems(String task, String run) throws IOException {
        Path file = Path.of(string(object(request, "testOwners"), task));
        if (!Files.isRegularFile(file)) {
            return List.of("no test owners of " + task + ": " + file);
        }
        String text = Files.readString(file);
        Map<String, Object> owners = CanonicalJson.parseObject(text);
        List<String> problems = new ArrayList<>();
        if (!CanonicalJson.write(owners).equals(text)) {
            problems.add("test owners of " + task + " are not canonical");
        }
        if (!owners.keySet().equals(Set.of("schemaVersion", "task", "run", "results", "testJvms"))) {
            problems.add("test owners of " + task + " have the members " + owners.keySet());
        }
        if (CanonicalJson.number(owners.get("schemaVersion"), "schemaVersion") != 3) {
            problems.add("test owners need schemaVersion 3");
        }
        if (!task.equals(owners.get("task")) || !run.equals(owners.get("run"))) {
            problems.add("test owners of " + task + " and " + run + " are those of " + owners.get("task") + " and "
                    + owners.get("run"));
        }
        if (CanonicalJson.number(owners.get("testJvms"), "testJvms") == 0
                && !CanonicalJson.array(owners.get("results"), "results").isEmpty()) {
            problems.add("test owners of " + task + " have results and no test JVM");
        }
        for (Object entry : CanonicalJson.array(owners.get("results"), "results")) {
            if (!object(entry).keySet().equals(Set.of("classes", "method", "executed", "skipped", "failed", "childless"))) {
                problems.add("test owners of " + task + " have an entry with the members " + object(entry).keySet());
            }
        }
        return problems;
    }

    /** Accepts a receipt of a run that passed in one of the modes. */
    private void checkReceipt() throws IOException {
        Map<String, Object> receipt = CanonicalJson.readFile(file("receipt"));
        CanonicalJson.readFile(file("selection"));
        Files.write(projectDir.resolve("build/stub/checked-plan.json"), Files.readAllBytes(file("selection")));
        if (!"PASSED".equals(receipt.get("outcome"))) {
            System.err.println("RECEIPT_NOT_PASSED: The run did not pass: its outcome is " + receipt.get("outcome") + ".");
            System.exit(2);
        }
        System.out.println("stub check: accepted");
    }

    private void clear() throws IOException {
        Files.deleteIfExists(file("killSwitch"));
        Files.writeString(file("auditLog"), string(request, "reason") + "\n");
    }

    /** Test class to whether it is green. */
    private static Map<String, Boolean> results(Path directory) throws IOException {
        Map<String, Boolean> results = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return results;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "TEST-*.xml")) {
            for (Path file : files) {
                Matcher suite = ATTRIBUTE.matcher(Files.readString(file));
                if (!suite.find()) {
                    throw new IOException("Not a report: " + file);
                }
                String tag = suite.group();
                String name = file.getFileName().toString().replaceAll("^TEST-|\\.xml$", "").replaceAll("\\$.*", "");
                boolean green = tag.contains(" failures=\"0\"") && tag.contains(" errors=\"0\"")
                        && tag.contains(" skipped=\"0\"");
                results.merge(name, green, Boolean::logicalAnd);
            }
        }
        return results;
    }

    private static void validate(String command, Map<String, Object> request) {
        Set<String> members = switch (command) {
            case "graph" -> Set.of("gateFiles", "output");
            case "plan" -> Set.of("mode", "forceFull", "baseRef", "headGraph", "baseline", "toolchain", "testTasks",
                    "candidates", "testClasspath", "policy", "killSwitch", "auditLog", "otherGateFiles", "output");
            case "merge" -> Set.of("headGraph", "gateFiles", "shards", "junitXml", "testOwners", "recordingId",
                    "executions", "testTasks", "candidates", "toolchain", "outputCoverage", "outputGraph",
                    "outputReceipt");
            case "verify" -> Set.of("selection", "headGraph", "baselineCoverage", "baselineGraph",
                    "junitXml", "testOwners",
                    "executions", "toolchain", "killSwitch", "auditLog", "otherGateFiles", "tripOnMissedFailure",
                    "infrastructureFailures", "output");
            case "explain" -> Set.of("headGraph", "baseline", "file", "test");
            case "clear-killswitch" -> Set.of("killSwitch", "reason", "auditLog");
            case "check-receipt" -> Set.of("receipt", "selection", "requireSealed", "head", "allowDirty", "modes");
            default -> throw new IllegalArgumentException("Unknown command " + command);
        };
        Set<String> all = new TreeSet<>(members);
        all.add("schemaVersion");
        if (!command.equals("clear-killswitch")) {
            all.add("project");
        }
        Map<String, Object> present = new TreeMap<>(request);
        if ((command.equals("merge") || command.equals("verify")) && present.containsKey("policy")) {
            Map<String, Object> policy = object(present.remove("policy"));
            keys(policy, Set.of("perCallCallbacks"));
            CanonicalJson.strings(policy.get("perCallCallbacks"), "perCallCallbacks");
        }
        if (command.equals("check-receipt")) {
            // These two may be absent or null: then the commit is HEAD, and a dirty working tree is not accepted.
            present.putIfAbsent("head", null);
            present.putIfAbsent("allowDirty", null);
        }
        if (command.equals("plan")) {
            optionalDirectories(present, "unrelatedSourceDirs");
            optionalDirectories(present, "notFollowedDirs");
            optionalDirectories(present, "dependencySourceDirs");
        }
        if (command.equals("plan") || command.equals("verify")) {
            if (present.containsKey("summary")) {
                Object summary = present.remove("summary");
                if (summary != null) {
                    absolute(summary);
                }
            }
            if (present.containsKey("appendStepSummary")) {
                CanonicalJson.bool(present.remove("appendStepSummary"), "appendStepSummary");
            }
        }
        keys(present, all);
        require(CanonicalJson.number(request.get("schemaVersion"), "schemaVersion") == 1, "schemaVersion");
        if (command.equals("plan")) {
            Map<String, Object> policy = new TreeMap<>(object(request, "policy"));
            policy.putIfAbsent("perCallCallbacks", List.of());
            present.put("policy", policy);
        }
        present.forEach(Main::validateMember);
        if (command.equals("plan")) {
            require(object(request, "testClasspath").keySet().equals(object(request, "testTasks").keySet()),
                    "testClasspath of " + object(request, "testClasspath").keySet());
        }
        // The engine deletes this file first. It must not be something that the command reads.
        if (request.get("output") instanceof String output) {
            require(Path.of(output).isAbsolute(), "output is not absolute: " + output);
            require(Path.of(output).normalize().equals(Path.of(output)), "output is not normalized: " + output);
            require(occurrences(request, output) == 1, "output is also an input: " + output);
        }
    }

    private static int occurrences(Object value, String text) {
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().mapToInt(item -> occurrences(item, text)).sum();
        }
        if (value instanceof Collection<?> list) {
            return list.stream().mapToInt(item -> occurrences(item, text)).sum();
        }
        return text.equals(value) ? 1 : 0;
    }

    private static void validateMember(String name, Object value) {
        switch (name) {
            case "schemaVersion" -> { }
            case "project" -> {
                Map<String, Object> project = new TreeMap<>(object(value));
                optionalDirectories(project, "dependencyClassDirs");
                keys(project, Set.of("repoRoot", "projectDir", "mainClassDirs", "testClassDirs", "mainSourceDirs",
                        "testSourceDirs", "mainResourceDirs", "testResourceDirs", "adapters"));
                absolute(project.get("repoRoot"));
                absolute(project.get("projectDir"));
                for (String list : List.of("mainClassDirs", "mainSourceDirs", "testSourceDirs", "mainResourceDirs",
                        "testResourceDirs")) {
                    CanonicalJson.strings(project.get(list), list).forEach(Main::absolute);
                }
                object(project.get("testClassDirs")).forEach((task, directories) -> {
                    require(task.startsWith(":"), "task path " + task);
                    CanonicalJson.strings(directories, task).forEach(Main::absolute);
                });
                require(Set.of("spring-boot", "grails").containsAll(
                        CanonicalJson.strings(project.get("adapters"), "adapters")), "adapters");
            }
            case "baseline" -> {
                Map<String, Object> baseline = object(value);
                keys(baseline, Set.of("coverage", "graph", "receipt", "requireSealed"));
                CanonicalJson.bool(baseline.get("requireSealed"), "requireSealed");
                for (String file : List.of("coverage", "graph", "receipt")) {
                    if (baseline.get(file) != null) {
                        absolute(baseline.get(file));
                    }
                }
            }
            case "policy" -> {
                Map<String, Object> policy = object(value);
                keys(policy, Set.of("alwaysFullRun", "disabledRules", "ignored", "escalateOnBootSetTouch",
                        "bodyChanges", "enforceAppendOnlyTestEdits", "canaries", "sourceReadingTests", "perCallCallbacks"));
                for (String list : List.of("alwaysFullRun", "disabledRules", "ignored", "canaries", "perCallCallbacks")) {
                    CanonicalJson.strings(policy.get(list), list);
                }
                CanonicalJson.bool(policy.get("escalateOnBootSetTouch"), name);
                require(Set.of("recorded", "graph").contains(policy.get("bodyChanges")), "bodyChanges");
                CanonicalJson.bool(policy.get("enforceAppendOnlyTestEdits"), name);
                object(policy.get("sourceReadingTests")).forEach((test, globs) -> CanonicalJson.strings(globs, test));
            }
            case "mode" -> require(MODES.contains(value), "mode");
            case "modes" -> require(MODES.containsAll(CanonicalJson.strings(value, name)), "modes");
            case "forceFull", "tripOnMissedFailure", "requireSealed" -> CanonicalJson.bool(value, name);
            case "allowDirty" -> require(value == null || value instanceof Boolean, name);
            case "toolchain" -> {
                Map<String, Object> toolchain = object(value);
                toolchain.forEach((key, item) -> CanonicalJson.string(item, key));
                // The engine adds this key itself, from the entries of the policy. A build never sends it.
                require(!toolchain.containsKey(RESERVED), "toolchain has the key " + RESERVED + " of the engine");
            }
            case "junitXml", "executions", "testOwners" -> object(value).forEach((task, path) -> absolute(path));
            case "testClasspath" -> object(value).forEach((task, files) ->
                    CanonicalJson.strings(files, task).forEach(Main::absolute));
            case "gateFiles", "otherGateFiles" -> CanonicalJson.strings(value, name).forEach(Main::absolute);
            case "infrastructureFailures" -> CanonicalJson.strings(value, name);
            case "reason", "recordingId" -> CanonicalJson.string(value, name);
            case "testTasks" -> object(value).forEach((task, item) -> {
                Map<String, Object> setup = object(item);
                keys(setup, Set.of("discovery", "excluded", "classpath"));
                object(setup.get("discovery")).forEach((key, text) -> CanonicalJson.string(text, key));
                CanonicalJson.strings(setup.get("excluded"), "excluded");
                CanonicalJson.strings(setup.get("classpath"), "classpath");
            });
            case "candidates" -> object(value).forEach((task, files) -> CanonicalJson.strings(files, task));
            case "file", "test", "baseRef" -> require(value == null || value instanceof String, name);
            // The receipt has the full id, so nothing shorter can be equal to it.
            case "head" -> require(value == null
                    || value instanceof String id && id.matches("[0-9a-f]{40}|[0-9a-f]{64}"), "head " + value);
            case "baselineCoverage", "baselineGraph" -> {
                if (value != null) {
                    absolute(value);
                }
            }
            default -> absolute(value);
        }
    }

    /** Only a build with several projects sends such a member. */
    private static void optionalDirectories(Map<String, Object> members, String name) {
        if (members.containsKey(name)) {
            List<String> paths = CanonicalJson.strings(members.remove(name), name);
            require(!paths.isEmpty(), name + " is empty");
            paths.forEach(Main::absolute);
        }
    }

    private static void keys(Map<String, Object> map, Set<String> expected) {
        require(map.keySet().equals(expected), "members " + map.keySet() + ", expected " + new TreeSet<>(expected));
    }

    private static void absolute(Object value) {
        String path = CanonicalJson.string(value, "path");
        require(Path.of(path).isAbsolute() && !path.contains("\\"), "path " + path);
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalArgumentException("Bad request: " + what);
        }
    }

    private Path file(String member) {
        return Path.of(string(request, member));
    }

    private static String string(Map<String, Object> map, String name) {
        return CanonicalJson.string(map.get(name), name);
    }

    private static Map<String, Object> object(Map<String, Object> map, String name) {
        return CanonicalJson.object(map.get(name), name);
    }

    private static Map<String, Object> object(Object value) {
        return CanonicalJson.object(value, "object");
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
