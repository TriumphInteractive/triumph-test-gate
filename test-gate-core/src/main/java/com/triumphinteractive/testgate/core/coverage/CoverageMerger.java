package com.triumphinteractive.testgate.core.coverage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.FileTrees;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;

/** Combines the shards of all test JVMs with the JUnit XML reports into a baseline. */
public final class CoverageMerger {

    private static final Set<String> MEMBERS = Set.of("schemaVersion", "task", "complete", "uncertain", "classes",
            "boot", "initialized", "tests", "contextTests", "stats");

    private final ProjectLayout layout;
    private final DependencyGraph graph;
    private final SortedMap<String, TestTaskSetup> testTasks;
    private final Set<String> finished;
    private final RuntimePages pages;
    /** Test task to its test owners file, or {@code null} for a caller that has none. */
    private final Map<String, Path> testOwners;
    private final String recordingId;
    /** What this part of a split recording was given, or {@code null} for a complete recording. */
    private final Assignment part;
    private final List<Path> classDirs = new ArrayList<>();
    private final Map<String, Map<Path, String>> fileDigests = new HashMap<>();
    private final Map<Recording, String> recordedDigests = new HashMap<>();
    private final SortedSet<String> problems = new TreeSet<>();

    private final SortedMap<String, SortedMap<String, SortedSet<String>>> boot = new TreeMap<>();
    private final SortedSet<String> initialized = new TreeSet<>();
    private final SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
    private final SortedSet<String> contextTests = new TreeSet<>();
    private final Map<String, Set<String>> recordedTests = new HashMap<>();

    private record Recording(String task, String name) {
    }

    private CoverageMerger(ProjectLayout layout, SortedMap<String, TestTaskSetup> testTasks, Set<String> finished,
            DependencyGraph graph, Map<String, Path> testOwners, String recordingId, Assignment part) {
        this.layout = layout;
        this.graph = graph;
        this.testTasks = testTasks;
        this.finished = finished;
        this.pages = new RuntimePages(graph, layout.repoRoot().toString());
        this.testOwners = testOwners;
        this.recordingId = recordingId;
        this.part = part;
        classDirs.addAll(layout.mainClassDirs());
        layout.testClassDirs().values().forEach(classDirs::addAll);
    }

    /**
     * @param graph       graph of the recorded commit, for the names of pages
     * @param shards      directory with the {@code worker-*.json} files of one run
     * @param junitXml    test task path to the directory with its reports
     * @param testOwners  test task path to its test owners file, for every task of {@code junitXml}
     * @param recordingId id of this recording, which the test owners must name
     * @param testTasks   test task path to its setup in this recording
     * @param finished    test tasks that ran to their end in this recording
     * @throws CoverageException if the recording is incomplete, uncertain, not green, or does not belong to the class
     *                           files of the project
     */
    public static CoverageBaseline merge(ProjectLayout layout, DependencyGraph graph, Path shards,
            Map<String, Path> junitXml, Map<String, Path> testOwners, String recordingId,
            SortedMap<String, TestTaskSetup> testTasks, Set<String> finished, String commitSha,
            SortedMap<String, String> toolchain) throws IOException {
        return merge(layout, graph, shards, junitXml, testOwners, recordingId, testTasks, finished, commitSha,
                toolchain, null);
    }

    /**
     * The same for one part of a split recording: every check, for the tests that the part was given.
     *
     * @param part what the part was given, or {@code null} for a complete recording. The result has every task, and
     *             nothing of a task that the part was not given
     */
    public static CoverageBaseline merge(ProjectLayout layout, DependencyGraph graph, Path shards,
            Map<String, Path> junitXml, Map<String, Path> testOwners, String recordingId,
            SortedMap<String, TestTaskSetup> testTasks, Set<String> finished, String commitSha,
            SortedMap<String, String> toolchain, Assignment part) throws IOException {
        if (!testOwners.keySet().containsAll(junitXml.keySet())) {
            throw new IllegalArgumentException("testOwners must name every test task of junitXml");
        }
        return new CoverageMerger(layout, testTasks, finished, graph,
                testOwners, recordingId, part).merge(shards, junitXml, commitSha, toolchain);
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
        return new CoverageBaseline(commitSha, new TreeMap<>(toolchain), CoverageBaseline.union(boot), initialized,
                coverage, contextTests, inventory, new TreeMap<>(testTasks), new TreeMap<>(), boot);
    }

    private void add(String file, Map<String, Object> shard, Set<String> tasks) throws IOException {
        CoverageJson.requireMembers(shard, MEMBERS, "shard");
        if (CanonicalJson.number(shard.get("schemaVersion"), "schemaVersion") != 1) {
            throw new JsonException("Unsupported schemaVersion");
        }
        String task = CanonicalJson.string(shard.get("task"), "task");
        if (!tasks.contains(task)) {
            problems.add(file + " belongs to the unknown test task '" + task + "'");
        } else if (!isGiven(task)) {
            problems.add(file + " belongs to " + task + ", of which this part has no test");
        }
        if (!CanonicalJson.bool(shard.get("complete"), "complete")) {
            problems.add(file + " is incomplete: the test JVM of " + task + " did not finish its tests");
        }
        for (String reason : CanonicalJson.strings(shard.get("uncertain"), "uncertain")) {
            problems.add(task + ": " + reason);
        }
        SortedMap<String, String> classes = CoverageJson.map(shard.get("classes"), "classes", CanonicalJson::string);
        Map<String, String> names = new HashMap<>();
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            names.put(entry.getKey(), check(task, entry.getKey(), entry.getValue()));
        }
        SortedMap<String, SortedSet<String>> bootOfTask = boot.computeIfAbsent(task, key -> new TreeMap<>());
        CoverageJson.map(shard.get("boot"), "boot", CoverageJson::set).forEach((name, methods) -> {
            for (String known : translate(List.of(name), names)) {
                bootOfTask.computeIfAbsent(known, key -> new TreeSet<>()).addAll(methods);
            }
        });
        initialized.addAll(translate(CoverageJson.set(shard.get("initialized"), "initialized"), names));
        CoverageJson.map(shard.get("tests"), "tests", CoverageJson::set).forEach((test, covered) -> {
            coverage.computeIfAbsent(test, key -> new TreeSet<>()).addAll(translate(covered, names));
            recordedTests.computeIfAbsent(task, key -> new HashSet<>()).add(test);
        });
        contextTests.addAll(CoverageJson.set(shard.get("contextTests"), "contextTests"));
    }

    /** Replaces recorded names by names of class files, and leaves out classes that have none and need none. */
    private static List<String> translate(Collection<String> recorded, Map<String, String> names) {
        List<String> result = new ArrayList<>();
        for (String name : recorded) {
            if (!names.containsKey(name)) {
                throw new JsonException("no digest for " + name);
            }
            if (names.get(name) != null) {
                result.add(names.get(name));
            }
        }
        return result;
    }

    /** @return the name for the baseline, or {@code null} if the class does not belong there */
    private String check(String task, String className, String digest) throws IOException {
        Map<Path, String> files = fileDigests.get(className);
        if (files == null) {
            files = new HashMap<>();
            for (Path dir : classDirs) {
                Path file = dir.resolve(className + ".class");
                // Without a difference between large and small letters, this can be the file of another class.
                if (Files.isRegularFile(file) && file.toRealPath(LinkOption.NOFOLLOW_LINKS).toString()
                        .replace('\\', '/').endsWith("/" + className + ".class")) {
                    files.put(dir, Digests.sha256(file));
                }
            }
            fileDigests.put(className, files);
        }
        if (files.isEmpty() && RuntimePages.isPage(className)) {
            // Its bytes contain the time of compilation and the absolute path, so there is no digest to compare.
            if (RuntimePages.isInlineTemplate(className)) {
                return null;
            }
            try {
                return pages.translate(className);
            } catch (IllegalArgumentException e) {
                problems.add(e.getMessage());
                return null;
            }
        }
        ClassInfo info = graph.classes().get(className);
        boolean test = info != null && info.testClass() && info.sourceFile() != null;
        boolean matches = test ? matchesTask(task, className, digest, files) : files.containsValue(digest);
        if (!matches) {
            problems.add("Class " + className + (files.isEmpty() ? " has no class file" : " differs from its class file"));
        }
        String other = recordedDigests.putIfAbsent(new Recording(test ? task : null, className), digest);
        if (other != null && !other.equals(digest)) {
            problems.add("Class " + className + " was recorded with two different contents");
        }
        return className;
    }

    private boolean matchesTask(String task, String name, String digest, Map<Path, String> files) {
        boolean local = false;
        for (Path dir : layout.testClassDirs().getOrDefault(task, List.of())) {
            String found = files.get(dir);
            if (digest.equals(found)) {
                return true;
            }
            local |= found != null;
        }
        // A helper can belong to another source set. Do not let its file hide a stale or missing test output.
        return !local && !files.isEmpty()
                && !graph.tests().getOrDefault(task, Collections.emptySortedSet()).contains(name.replace('/', '.'))
                && files.values().stream().allMatch(digest::equals);
    }

    private boolean isGiven(String task) {
        return part == null || part.has(task);
    }

    /** Gradle does not run a test task without classes to look at. */
    private boolean hasClasses(String task) throws IOException {
        SortedSet<String> excluded = testTasks.get(task).excluded();
        for (Path directory : layout.testClassDirs().getOrDefault(task, List.of())) {
            if (Files.isDirectory(directory) && FileTrees.regularFiles(directory,
                    file -> file.toString().endsWith(".class")).stream()
                    .map(file -> directory.relativize(file).toString().replace('\\', '/'))
                    .map(name -> name.substring(0, name.length() - ".class".length()).replace('/', '.'))
                    .anyMatch(name -> !excluded.contains(name))) {
                return true;
            }
        }
        return false;
    }

    private SortedMap<String, TestCounts> inventory(String task, Path reports) throws IOException {
        if (!isGiven(task)) {
            if (finished.contains(task) || Files.isDirectory(reports) && JunitXmlReports.read(reports).files() > 0) {
                problems.add(task + " ran, but this part has no test of it");
            }
            return new TreeMap<>();
        }
        if (!finished.contains(task)) {
            if (hasClasses(task)) {
                problems.add(task + " did not run in this recording. Take a task that can be skipped out of "
                        + "testGate.testTasks");
            }
            return new TreeMap<>();
        }
        if (!Files.isDirectory(reports)) {
            problems.add("The test reports of " + task + " are missing");
            return new TreeMap<>();
        }
        SortedMap<String, TestCounts> result;
        try {
            result = TestOwners.recorded(task, reports, testOwners.get(task), recordingId);
        } catch (TestOwnersException e) {
            // Without them nothing says which class ran what, so no other problem of these results is one.
            problems.addAll(e.problems());
            return new TreeMap<>();
        }
        Set<String> recorded = recordedTests.getOrDefault(task, Set.of());
        result.forEach((test, counts) -> {
            if (part != null && !part.has(task, test)) {
                problems.add("Test class " + test + " of " + task + " ran, but it was not given to this part. A class "
                        + "that is not in the list of the tests runs in every part of its task, because the gate "
                        + "knows no test in it. Give the whole task to one part (\"" + Assignment.ALL + "\").");
            }
            if (counts.failed() > 0) {
                problems.add("Test class " + test + " of " + task + " failed");
            }
            if (counts.tests() > counts.skipped() && !recorded.contains(test)) {
                List<String> others = counts.methods().keySet().stream()
                        .filter(name -> !TestOwners.topLevel(name).equals(test)).toList();
                problems.add("Test class " + test + " of " + task + " ran but is in no shard"
                        + (others.isEmpty() ? "" : ". It ran tests of " + String.join(", ", others) + "."));
            }
        });
        // Without this, a lost report would look like a class without tests.
        for (String test : recorded) {
            if (!result.containsKey(test)) {
                problems.add("Test class " + test + " of " + task + " is in a shard but has no result: it started, "
                        + "and nothing says what it ran. Give it a test, or leave it out of the task.");
            }
        }
        return result;
    }
}
