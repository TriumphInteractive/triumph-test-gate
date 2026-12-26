package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Measures what a recording costs, compared with a plain test run and with one JVM for each test class, and how long the
 * gate takes for a small change. All builds of one measurement use one daemon of their own, which has run each kind of
 * build once before the clock starts. Each round runs the kinds in another order.
 */
public final class MeasureRecording {

    private static final String PLAIN = "plain";
    private static final String RECORDING = "recording";
    private static final String FORK_EVERY_CLASS = "fork-every-class";
    private static final String CHANGE = "change";
    private static final List<String> VARIANTS = List.of(PLAIN, RECORDING, FORK_EVERY_CLASS, CHANGE);
    /** With fewer rounds there is no useful median. */
    private static final int MINIMUM_ROUNDS = 3;

    /** A small change of one method that breaks no test. */
    private static final Map<String, Mutant.Edit> CHANGES = Map.of(
            "spring-boot-app", new Mutant.Edit("src/main/java/com/example/teashop/order/OrderService.java",
                    "tea.stock() < request.quantity()", "request.quantity() > tea.stock()"),
            "grails-app", new Mutant.Edit("src/main/groovy/com/example/store/BulkPricingPolicy.groovy",
                    "quantity >= 10", "quantity > 9"));

    /** Test tasks run one after the other, so that their times do not overlap. */
    private static final String BUILD_SCRIPT = """

            abstract class TaskTimes implements
                    org.gradle.api.services.BuildService<org.gradle.api.services.BuildServiceParameters.None>,
                    org.gradle.tooling.events.OperationCompletionListener {

                void onFinish(org.gradle.tooling.events.FinishEvent event) {
                    println "TASK_TIME ${event.descriptor.taskPath} ${event.result.endTime - event.result.startTime} " +
                            ProcessHandle.current().pid()
                }
            }

            interface BuildEvents {

                @javax.inject.Inject
                org.gradle.build.event.BuildEventsListenerRegistry getRegistry()
            }

            def taskTimes = gradle.sharedServices.registerIfAbsent('taskTimes', TaskTimes) { maxParallelUsages = 1 }
            objects.newInstance(BuildEvents).registry.onTaskCompletion(taskTimes)

            tasks.withType(Test).configureEach {
                usesService(taskTimes)
                outputs.upToDateWhen { false }
                if (providers.gradleProperty('measureForkEveryClass').present) {
                    forkEvery = 1
                }
            }
            // Two names, because the configuration cache keeps one entry for the same requested tasks.
            ['measureTests', 'measureForkedTests'].each { name ->
                tasks.register(name) {
                    dependsOn tasks.withType(Test)
                }
            }
            tasks.register('measureEnvironment') {
                dependsOn 'testClasses'
                def test = javaToolchains.launcherFor(java.toolchain).map { it.metadata.javaRuntimeVersion }
                def version = gradle.gradleVersion
                doLast {
                    println "TEST_JAVA ${test.get()}"
                    println "GRADLE_JAVA ${System.getProperty('java.runtime.version')}"
                    println "GRADLE ${version}"
                }
            }
            """;

    private static final Pattern TASK_TIME = Pattern.compile("(?m)TASK_TIME (\\S+) (\\d+) (\\d+)\\s*$");

    private final String app;
    private final int rounds;
    private final List<String> variants;
    private final Path logs;
    private final Workspace workspace;
    /** Variant to metric to one time in milliseconds for each round. */
    private final SortedMap<String, SortedMap<String, List<Long>>> samples = new TreeMap<>();
    private final SortedSet<String> daemons = new TreeSet<>();
    private final List<String> configured = new ArrayList<>();
    private final List<List<String>> order = new ArrayList<>();
    private final SortedMap<String, Object> change = new TreeMap<>();
    private Integer testClasses;

    private MeasureRecording(String app, int rounds, List<String> variants, Path logs, Workspace workspace) {
        this.app = app;
        this.rounds = rounds;
        this.variants = variants;
        this.logs = logs;
        this.workspace = workspace;
    }

    /** @param args root of the repository, plugin version, application, lane, rounds, variants, output directory */
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        String app = args[2];
        String lane = args[3];
        int rounds = Integer.parseInt(args[4]);
        List<String> variants = args[5].isEmpty() ? VARIANTS : List.of(args[5].split(","));
        Path work = Path.of(args[6]);
        if (!CHANGES.containsKey(app)) {
            throw new IllegalArgumentException("-Papp must be one of " + new TreeSet<>(CHANGES.keySet()));
        }
        if (rounds < 1) {
            throw new IllegalArgumentException("-Prounds must be at least 1");
        }
        if (!VARIANTS.containsAll(variants) || new TreeSet<>(variants).size() != variants.size()) {
            throw new IllegalArgumentException("-Pvariants must be different ones of " + VARIANTS);
        }

        String revision = git(root, "rev-parse", "HEAD");
        boolean dirty = !git(root, "status", "--porcelain").isEmpty();
        Workspace.delete(work);
        Files.createDirectories(work.resolve("logs"));
        SortedMap<String, String> versions = Lanes.versions(root, lane, app);
        Workspace workspace = Workspace.fromFixture(root, app, work.resolve("workspace"), versions, args[1]);
        MeasureRecording measurement =
                new MeasureRecording(app, rounds, variants, work.resolve("logs"), workspace);
        String started = Instant.now().toString();
        SortedMap<String, Object> environment = measurement.prepare();
        environment.putAll(versions);
        measurement.measure();

        SortedMap<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("app", app);
        document.put("lane", lane);
        document.put("rounds", rounds);
        document.put("startedAt", started);
        document.put("gitRevision", revision);
        document.put("gitDirty", dirty);
        document.put("pluginVersion", args[1]);
        document.put("environment", environment);
        document.put("order", measurement.order);
        document.put("oneDaemon", measurement.daemons.size() == 1);
        document.put("testClasses", measurement.testClasses == null ? 0 : measurement.testClasses);
        document.put("millis", measurement.statistics());
        document.put("change", measurement.change);
        List<String> problems = measurement.problems(dirty);
        document.put("notUsableBecause", problems);
        CanonicalJson.writeFile(work.resolve("result.json"), document);
        String summary = measurement.summary(document, environment, problems);
        Files.writeString(work.resolve("summary.txt"), summary);
        System.out.println(summary);
        System.out.println("Results: " + work.resolve("result.json"));
    }

    /** Compiles, records a baseline, and runs each kind of build once without measuring it. */
    private SortedMap<String, Object> prepare() throws IOException, InterruptedException {
        // No other build has the same JVM arguments, so no other build shares the daemon.
        Path properties = workspace.file("gradle.properties");
        Files.writeString(properties, Files.readString(properties) + "\norg.gradle.jvmargs=-Xmx1g -Dmeasurement="
                + System.nanoTime() + "\norg.gradle.daemon.idletimeout=300000\n");
        Path build = workspace.file("build.gradle");
        Files.writeString(build, Files.readString(build) + BUILD_SCRIPT);
        workspace.commit("Measurement");

        String output = gradle("environment", "measureEnvironment");
        SortedMap<String, Object> environment = new TreeMap<>();
        environment.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("arch", System.getProperty("os.arch"));
        environment.put("processors", Runtime.getRuntime().availableProcessors());
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean system) {
            environment.put("memoryBytes", system.getTotalMemorySize());
        }
        environment.put("testJava", line(output, "TEST_JAVA"));
        environment.put("gradleJava", line(output, "GRADLE_JAVA"));
        environment.put("gradle", line(output, "GRADLE"));
        if (variants.contains(CHANGE) && !variants.contains(RECORDING)) {
            run(RECORDING, "warm-up");
        }
        for (String variant : variants) {
            run(variant, "warm-up");
        }
        daemons.clear();
        configured.clear();
        return environment;
    }

    private void measure() throws IOException, InterruptedException {
        for (int round = 1; round <= rounds; round++) {
            List<String> turn = new ArrayList<>(variants);
            Collections.rotate(turn, 1 - round);
            order.add(turn);
            for (String variant : turn) {
                SortedMap<String, Long> times = run(variant, "round-" + round);
                SortedMap<String, List<Long>> metrics = samples.computeIfAbsent(variant, key -> new TreeMap<>());
                times.forEach((metric, millis) ->
                        metrics.computeIfAbsent(metric, key -> new ArrayList<>()).add(millis));
                System.out.printf(Locale.ROOT, "round %d of %d: %-16s %.1f s%n", round, rounds, variant,
                        times.get("build") / 1000.0);
            }
        }
    }

    /** One build. Its preparation is not part of the time. */
    private SortedMap<String, Long> run(String variant, String round) throws IOException, InterruptedException {
        String name = round + "-" + variant;
        if (variant.equals(CHANGE)) {
            CHANGES.get(app).apply(workspace.file("."));
        }
        List<String> arguments = switch (variant) {
            case PLAIN -> List.of("measureTests");
            case RECORDING -> List.of("-PtestGateCollect=true", "testGateMergeCoverage");
            case FORK_EVERY_CLASS -> List.of("-PmeasureForkEveryClass=true", "measureForkedTests");
            default -> List.of("testGateVerify");
        };
        long start = System.nanoTime();
        String output = gradle(name, arguments.toArray(String[]::new));
        SortedMap<String, Long> times = new TreeMap<>();
        times.put("build", (System.nanoTime() - start) / 1_000_000);
        times.put("testTasks", 0L);
        if (!output.contains("Reusing configuration cache.")) {
            configured.add(name);
        }
        Matcher matcher = TASK_TIME.matcher(output);
        while (matcher.find()) {
            String task = matcher.group(1);
            long millis = Long.parseLong(matcher.group(2));
            daemons.add(matcher.group(3));
            if (task.equals(":test") || task.equals(":integrationTest")) {
                times.merge("testTasks", millis, Long::sum);
            } else if (task.startsWith(":testGate")) {
                times.put(task.substring(1), millis);
            }
        }
        if (times.get("testTasks") == 0) {
            throw new IllegalStateException("No time of a test task, see " + logs.resolve(name + ".log"));
        }
        if (variant.equals(CHANGE)) {
            describeChange();
            // Compiles the original source again, outside of the next measured build.
            workspace.git("reset", "-q", "--hard");
            gradle(name + "-reverted", "measureEnvironment");
        } else {
            requireSameTests(name);
        }
        return times;
    }

    private void describeChange() throws IOException {
        Map<String, Object> selection = CanonicalJson.readFile(workspace.file("build/test-gate/selection.json"));
        if (!"SCOPED".equals(selection.get("decision"))) {
            throw new IllegalStateException("The small change is not SCOPED");
        }
        change.put("file", CHANGES.get(app).path());
        change.put("selectedTestClasses", CanonicalJson.object(selection.get("selectedTests"), "selectedTests").values()
                .stream().mapToInt(tests -> CanonicalJson.strings(tests, "selectedTests").size()).sum());
        Map<String, Object> coverage = CanonicalJson.readFile(workspace.file(".test-gate/baseline/coverage.json"));
        change.put("allTestClasses", CanonicalJson.object(coverage.get("inventory"), "inventory").values().stream()
                .mapToInt(tests -> CanonicalJson.object(tests, "inventory").size()).sum());
    }

    /** Runs with different tests cannot be compared. */
    private void requireSameTests(String name) throws IOException {
        int reports;
        try (Stream<Path> files = Files.walk(workspace.file("build/test-results"))) {
            reports = (int) files.filter(file -> file.getFileName().toString().matches("TEST-.*\\.xml")).count();
        }
        if (testClasses != null && testClasses != reports) {
            throw new IllegalStateException(name + " has " + reports + " test reports, the builds before it "
                    + testClasses);
        }
        testClasses = reports;
    }

    private String gradle(String name, String... arguments) throws IOException, InterruptedException {
        Path log = logs.resolve(name + ".log");
        List<String> all = new ArrayList<>(List.of("--no-build-cache"));
        all.addAll(List.of(arguments));
        if (workspace.gradle(log, all.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("Gradle failed, see " + log);
        }
        return Files.readString(log);
    }

    private static String line(String output, String key) {
        Matcher matcher = Pattern.compile("(?m)^" + key + " (.+?)\\s*$").matcher(output);
        if (!matcher.find()) {
            throw new IllegalStateException("No " + key + " in the output");
        }
        return matcher.group(1);
    }

    private SortedMap<String, Object> statistics() {
        SortedMap<String, Object> result = new TreeMap<>();
        samples.forEach((variant, metrics) -> {
            SortedMap<String, Object> byMetric = new TreeMap<>();
            metrics.forEach((metric, values) -> byMetric.put(metric, new TreeMap<>(Map.of(
                    "median", median(values), "min", Collections.min(values), "max", Collections.max(values),
                    "samples", values))));
            result.put(variant, byMetric);
        });
        return result;
    }

    private static long median(List<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }

    private List<String> problems(boolean dirty) {
        List<String> problems = new ArrayList<>();
        if (rounds < MINIMUM_ROUNDS) {
            problems.add("It has fewer than " + MINIMUM_ROUNDS + " rounds.");
        }
        if (dirty) {
            problems.add("The repository had changes that are not in the revision.");
        }
        if (daemons.size() != 1) {
            problems.add("The builds used " + daemons.size() + " daemons, so not all of them were warm.");
        }
        if (!configured.isEmpty()) {
            problems.add("These builds did not reuse the configuration cache: " + configured + ".");
        }
        return problems;
    }

    private String summary(Map<String, Object> document, Map<String, Object> environment, List<String> problems) {
        StringBuilder text = new StringBuilder();
        text.append(app).append(" on ").append(document.get("lane")).append(", ").append(rounds)
                .append(rounds == 1 ? " round" : " rounds").append(", revision ").append(document.get("gitRevision"))
                .append('\n');
        problems.forEach(problem -> text.append("NOT USABLE AS EVIDENCE: ").append(problem).append('\n'));
        environment.forEach((name, value) -> text.append("  ").append(name).append(": ").append(value).append('\n'));
        text.append(String.format(Locale.ROOT, "%n%-18s %-26s %10s %21s %9s%n", "Variant", "Seconds", "Median", "Range",
                "To plain"));
        Map<String, List<Long>> plain = samples.getOrDefault(PLAIN, new TreeMap<>());
        for (String variant : VARIANTS) {
            samples.getOrDefault(variant, new TreeMap<>()).forEach((metric, values) -> text.append(String.format(
                    Locale.ROOT, "%-18s %-26s %10.1f %10.1f to %7.1f %9s%n", variant, metric, median(values) / 1000.0,
                    Collections.min(values) / 1000.0, Collections.max(values) / 1000.0,
                    plain.containsKey(metric) ? String.format(Locale.ROOT, "%.2f",
                            (double) median(values) / median(plain.get(metric))) : "")));
        }
        if (!change.isEmpty()) {
            text.append("\nThe change edits ").append(change.get("file")).append(" and selects ")
                    .append(change.get("selectedTestClasses")).append(" of ").append(change.get("allTestClasses"))
                    .append(" test classes.\n");
        }
        text.append("""

                build: from the start of the Gradle command to its exit. It includes all tasks and the client.
                testTasks: sum of the test tasks, which run one after the other. testGate*: the task of that name.
                The plugin is applied in every variant. In plain and fork-every-class no gate task runs.
                """);
        return text.toString().replaceAll(" *\\R", "\n");
    }

    /** Reads the state of this checkout, which has the configuration of the user, for example for line endings. */
    private static String git(Path root, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (process.waitFor() != 0) {
            throw new IllegalStateException(String.join(" ", command) + " failed");
        }
        return output;
    }
}
