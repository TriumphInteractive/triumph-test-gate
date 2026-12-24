package com.triumphinteractive.testgate.core.coverage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;

/** Combines the shards of all test JVMs with the JUnit XML reports into a baseline. */
public final class CoverageMerger {

    private static final Set<String> MEMBERS = Set.of("schemaVersion", "task", "complete", "uncertain", "classes",
            "boot", "initialized", "tests", "contextTests", "stats");

    private final List<Path> classDirs = new ArrayList<>();
    private final Map<String, Set<String>> fileDigests = new HashMap<>();
    private final Map<String, String> recordedDigests = new HashMap<>();
    private final SortedSet<String> problems = new TreeSet<>();

    private final SortedMap<String, SortedSet<String>> boot = new TreeMap<>();
    private final SortedSet<String> initialized = new TreeSet<>();
    private final SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
    private final SortedSet<String> contextTests = new TreeSet<>();
    private final Map<String, Set<String>> recordedTests = new HashMap<>();

    private CoverageMerger(ProjectLayout layout) {
        classDirs.addAll(layout.mainClassDirs());
        layout.testClassDirs().values().forEach(classDirs::addAll);
    }

    /**
     * @param shards   directory with the {@code worker-*.json} files of one run
     * @param junitXml test task path to the directory with its reports
     * @throws CoverageException if the recording is incomplete, uncertain, not green, or does not belong to the class
     *                           files of the project
     */
    public static CoverageBaseline merge(ProjectLayout layout, Path shards, Map<String, Path> junitXml,
            String commitSha, SortedMap<String, String> toolchain) throws IOException {
        return new CoverageMerger(layout).merge(shards, junitXml, commitSha, toolchain);
    }

    private CoverageBaseline merge(Path shards, Map<String, Path> junitXml, String commitSha,
            SortedMap<String, String> toolchain) throws IOException {
        List<Path> files;
        try (Stream<Path> entries = Files.list(shards)) {
            files = entries.filter(file -> {
                String name = file.getFileName().toString();
                return name.startsWith("worker-") && name.endsWith(".json");
            }).sorted().toList();
        }
        for (Path file : files) {
            try {
                add(file.getFileName().toString(), CanonicalJson.readFile(file), junitXml.keySet());
            } catch (JsonException e) {
                problems.add(file.getFileName() + " is not a valid shard: " + e.getMessage());
            }
        }
        SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
        for (Map.Entry<String, Path> entry : junitXml.entrySet()) {
            inventory.put(entry.getKey(), inventory(entry.getKey(), entry.getValue()));
        }
        for (String test : contextTests) {
            if (!coverage.containsKey(test)) {
                problems.add("Context test " + test + " is not a recorded test class");
            }
        }
        if (!problems.isEmpty()) {
            throw new CoverageException(List.copyOf(problems));
        }
        return new CoverageBaseline(commitSha, new TreeMap<>(toolchain), boot, initialized, coverage, contextTests,
                inventory);
    }

    private void add(String file, Map<String, Object> shard, Set<String> tasks) throws IOException {
        CoverageJson.requireMembers(shard, MEMBERS, "shard");
        if (CanonicalJson.number(shard.get("schemaVersion"), "schemaVersion") != 1) {
            throw new JsonException("Unsupported schemaVersion");
        }
        String task = CanonicalJson.string(shard.get("task"), "task");
        if (!tasks.contains(task)) {
            problems.add(file + " belongs to the unknown test task '" + task + "'");
        }
        if (!CanonicalJson.bool(shard.get("complete"), "complete")) {
            problems.add(file + " is incomplete: the test JVM of " + task + " did not finish its tests");
        }
        for (String reason : CanonicalJson.strings(shard.get("uncertain"), "uncertain")) {
            problems.add(task + ": " + reason);
        }
        SortedMap<String, String> classes = CoverageJson.map(shard.get("classes"), "classes", CanonicalJson::string);
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            checkDigest(entry.getKey(), entry.getValue());
        }
        Set<String> used = new HashSet<>();
        CoverageJson.map(shard.get("boot"), "boot", CoverageJson::set).forEach((name, methods) -> {
            boot.computeIfAbsent(name, key -> new TreeSet<>()).addAll(methods);
            used.add(name);
        });
        SortedSet<String> shardInitialized = CoverageJson.set(shard.get("initialized"), "initialized");
        initialized.addAll(shardInitialized);
        used.addAll(shardInitialized);
        CoverageJson.map(shard.get("tests"), "tests", CoverageJson::set).forEach((test, names) -> {
            coverage.computeIfAbsent(test, key -> new TreeSet<>()).addAll(names);
            recordedTests.computeIfAbsent(task, key -> new HashSet<>()).add(test);
            used.addAll(names);
        });
        contextTests.addAll(CoverageJson.set(shard.get("contextTests"), "contextTests"));
        used.removeAll(classes.keySet());
        if (!used.isEmpty()) {
            throw new JsonException("no digest for " + new TreeSet<>(used));
        }
    }

    private void checkDigest(String className, String digest) throws IOException {
        Set<String> files = fileDigests.get(className);
        if (files == null) {
            files = new HashSet<>();
            for (Path dir : classDirs) {
                Path file = dir.resolve(className + ".class");
                if (Files.isRegularFile(file)) {
                    files.add(Digests.sha256(file));
                }
            }
            fileDigests.put(className, files);
        }
        if (files.isEmpty() && className.startsWith("gsp_", className.lastIndexOf('/') + 1)) {
            // Compiled by the running application; its bytes contain the time of compilation.
            return;
        }
        if (!files.contains(digest)) {
            problems.add("Class " + className + (files.isEmpty() ? " has no class file" : " differs from its class file"));
        }
        String other = recordedDigests.putIfAbsent(className, digest);
        if (other != null && !other.equals(digest)) {
            problems.add("Class " + className + " was recorded with two different contents");
        }
    }

    private SortedMap<String, TestCounts> inventory(String task, Path reports) throws IOException {
        if (!Files.isDirectory(reports)) {
            problems.add("The test reports of " + task + " are missing");
            return new TreeMap<>();
        }
        SortedMap<String, TestCounts> result = JunitXmlReports.read(reports);
        Set<String> recorded = recordedTests.getOrDefault(task, Set.of());
        result.forEach((test, counts) -> {
            if (counts.failed() > 0) {
                problems.add("Test class " + test + " of " + task + " failed");
            }
            if (counts.tests() > counts.skipped() && !recorded.contains(test)) {
                problems.add("Test class " + test + " of " + task + " ran but is in no shard");
            }
        });
        // Without this, a lost report would look like a class without tests.
        for (String test : recorded) {
            if (!result.containsKey(test)) {
                problems.add("Test class " + test + " of " + task + " is in a shard but has no report");
            }
        }
        return result;
    }
}
