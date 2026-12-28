package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.CoverageJson;
import com.triumphinteractive.testgate.core.coverage.TestList;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.receipt.PartReceipt;
import com.triumphinteractive.testgate.core.receipt.Seal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Unites the parts of a split recording. A part was checked where it ran. Here is checked that the parts belong
 * together and to this checkout, and that nothing is missing: only this step knows what had to run.
 */
final class Parts {

    private static final String COVERAGE = "coverage.json";
    private static final String RECEIPT = "part.json";
    /** Gradle looks for a test that it reported. */
    private static final String NO_MATCHING_TESTS = "filter.failOnNoMatchingTests";
    /** Gradle looks for anything that a test engine found, also a factory without tests. */
    private static final String NO_DISCOVERED_TESTS = "failOnNoDiscoveredTests";
    /** For these settings Gradle fails a test task without tests. */
    static final Set<String> SETTINGS = Set.of(NO_MATCHING_TESTS, NO_DISCOVERED_TESTS);

    /**
     * The checkout that makes the baseline.
     *
     * @param graphSha256      digest of the graph as the baseline will have it
     * @param candidates       test task path to a digest of the class files that the task looks at
     * @param sourceFiles      path to the content as the baseline will have it
     * @param tests            test task path to its test classes, as this checkout finds them
     * @param withCandidates   the test tasks that look at any class file
     * @param failWithoutTests test task path to the setting for which Gradle fails the task in a recording in one build
     *                         if no test is found, for the tasks where one does
     */
    record Here(String commitSha, String graphSha256, SortedMap<String, String> toolchain,
            SortedMap<String, TestTaskSetup> testTasks, SortedMap<String, String> candidates,
            SortedMap<String, String> sourceFiles, SortedMap<String, SortedSet<String>> tests,
            SortedSet<String> withCandidates, SortedMap<String, String> failWithoutTests) {
    }

    private record Part(String name, PartReceipt receipt, CoverageBaseline coverage) {
    }

    private final Seal seal;
    private final TestList list;
    private final Here here;
    private final List<String> problems = new ArrayList<>();

    Parts(Seal seal, TestList list, Here here) {
        this.seal = seal;
        this.list = list;
        this.here = here;
    }

    /**
     * @param directory has one directory for each part, and nothing else
     * @throws GateFailedException with everything that is wrong
     */
    CoverageBaseline unite(Path directory) throws IOException {
        checkList();
        // A part cannot be compared with a list of another commit or of other tests.
        failIfWrong();
        List<Part> parts = new ArrayList<>();
        for (Path entry : entries(directory)) {
            Part part = read(entry);
            if (part != null) {
                parts.add(part);
            }
        }
        // Else every class of a damaged part would be missing, too.
        failIfWrong();
        parts.forEach(this::checkOrigin);
        checkAttempts(parts);
        failIfWrong();
        parts.forEach(this::checkContent);
        here.tests().forEach((task, tests) -> checkAssignments(task, tests, parts));
        failIfWrong();
        CoverageBaseline united = CoverageBaseline.unite(parts.stream().map(Part::coverage).toList());
        here.failWithoutTests().forEach((task, setting) -> {
            boolean found = setting.equals(NO_MATCHING_TESTS)
                    ? parts.stream().anyMatch(part -> part.receipt().testsFound().contains(task))
                    : !united.inventory().get(task).isEmpty();
            if (here.withCandidates().contains(task) && !found) {
                problems.add("No part found a test in " + task + ". In a recording in one build, Gradle fails such a "
                        + "task. If it is right, set " + setting + " = false on the task.");
            }
        });
        failIfWrong();
        return united;
    }

    private void failIfWrong() {
        if (!problems.isEmpty()) {
            throw new GateFailedException(problems);
        }
    }

    private void checkList() {
        if (!list.commitSha().equals(here.commitSha())) {
            problems.add("The list of the tests is for the commit " + list.commitSha() + ", and HEAD is "
                    + here.commitSha() + ".");
            return;
        }
        SortedSet<String> tasks = new TreeSet<>(list.tests().keySet());
        tasks.addAll(here.tests().keySet());
        for (String task : tasks) {
            SortedSet<String> listed = list.tests().get(task);
            SortedSet<String> found = here.tests().get(task);
            if (listed == null || found == null) {
                problems.add("The list of the tests " + (listed == null ? "does not have " + task
                        : "has " + task + ", which does not take part here") + ".");
            } else if (!listed.equals(found)) {
                SortedSet<String> gone = new TreeSet<>(listed);
                gone.removeAll(found);
                SortedSet<String> additional = new TreeSet<>(found);
                additional.removeAll(listed);
                problems.add("The list of the tests is not the one of this checkout for " + task + "."
                        + (gone.isEmpty() ? "" : " Not here: " + String.join(", ", gone) + ".")
                        + (additional.isEmpty() ? "" : " Only here: " + String.join(", ", additional) + "."));
            }
        }
    }

    /** No link is followed, so that what is checked is what lies in the directory. */
    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    /** A junction of Windows is a directory for Java, and something else as well. */
    private static boolean isDirectory(Path path) throws IOException {
        BasicFileAttributes attributes = attributes(path);
        return attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    private static List<Path> list(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.sorted().toList();
        }
    }

    private List<Path> entries(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS) || !isDirectory(directory)) {
            throw new GateFailedException(List.of("There is no directory " + directory
                    + " with the parts. A link is not followed."));
        }
        List<Path> entries = list(directory);
        if (entries.isEmpty()) {
            throw new GateFailedException(List.of("The directory " + directory + " has no part."));
        }
        return entries;
    }

    private Part read(Path entry) throws IOException {
        String name = entry.getFileName().toString();
        if (!isDirectory(entry)) {
            wrong(name, "it is not a directory. The directory of the parts has one directory for each part, and "
                    + "nothing else");
            return null;
        }
        SortedSet<String> names = new TreeSet<>();
        for (Path file : list(entry)) {
            names.add(file.getFileName().toString());
            if (!attributes(file).isRegularFile()) {
                wrong(name, file.getFileName() + " is not a file");
                return null;
            }
        }
        if (!names.equals(Set.of(COVERAGE, RECEIPT))) {
            wrong(name, "it has the files " + names + " and not exactly " + COVERAGE + " and " + RECEIPT);
            return null;
        }
        try {
            Map<String, Object> json = Snapshot.read(entry.resolve(RECEIPT)).json();
            Optional<Seal.Problem> problem = seal.check(json);
            if (problem.isPresent()) {
                wrong(name, RECEIPT + " is not acceptable: " + problem.get().message());
                return null;
            }
            PartReceipt receipt = PartReceipt.parse(json);
            // Read once: what is compared with the digest is what is used.
            Snapshot file = Snapshot.read(entry.resolve(COVERAGE));
            if (!file.sha256().equals(receipt.coverageSha256())) {
                wrong(name, COVERAGE + " is not the one that " + RECEIPT + " describes");
                return null;
            }
            return new Part(name, receipt, CoverageJson.parse(file.text(), COVERAGE));
        } catch (JsonException e) {
            wrong(name, "it cannot be read: " + e.getMessage());
            return null;
        }
    }

    private void wrong(String part, String what) {
        problems.add("Part " + part + " cannot be used: " + what + ".");
    }

    /** Whether the part is one of this recording, made with the same code in the same environment. */
    private void checkOrigin(Part part) {
        PartReceipt receipt = part.receipt();
        CoverageBaseline coverage = part.coverage();
        if (!receipt.recordingId().equals(list.recordingId())) {
            wrong(part.name(), "it belongs to the recording " + receipt.recordingId() + ", and the list of the tests to "
                    + list.recordingId());
            return;
        }
        if (!receipt.commitSha().equals(here.commitSha()) || !coverage.commitSha().equals(here.commitSha())) {
            wrong(part.name(), "it is from the commit " + receipt.commitSha() + ", and HEAD is " + here.commitSha());
            return;
        }
        if (!receipt.toolchain().equals(here.toolchain()) || !coverage.toolchain().equals(here.toolchain())) {
            wrong(part.name(), "it was recorded with another toolchain: "
                    + BaselineFiles.differences(receipt.toolchain(), here.toolchain()));
        }
        checkSetups(part);
        SortedSet<String> files = differences(coverage.sourceFiles(), here.sourceFiles());
        if (!files.isEmpty()) {
            wrong(part.name(), "these files were others there, or had other line endings: "
                    + Summary.some(List.copyOf(files)));
        } else if (!receipt.graphSha256().equals(here.graphSha256())) {
            wrong(part.name(), "its graph is not the one of this checkout, although the files of the source directories "
                    + "are the same: the classes or other files of the project were others there");
        }
    }

    private void checkSetups(Part part) {
        SortedMap<String, TestTaskSetup> setups = part.coverage().testTasks();
        if (!setups.keySet().equals(here.testTasks().keySet())) {
            wrong(part.name(), "the test tasks that take part were " + setups.keySet() + " there, and are "
                    + here.testTasks().keySet() + " here");
            return;
        }
        setups.forEach((task, before) -> {
            TestTaskSetup now = here.testTasks().get(task);
            if (!before.equals(now)) {
                SortedSet<String> excluded = new TreeSet<>(before.excluded());
                excluded.addAll(now.excluded());
                List<String> differences = new ArrayList<>(before.discoveryDifferences(now, excluded));
                before.classpathDifferences(now).forEach(name -> differences.add("other on the class path: " + name));
                wrong(part.name(), "the setup of " + task + " was another one there: "
                        + String.join("; ", differences));
            } else if (!Objects.equals(part.receipt().candidates().get(task), here.candidates().get(task))) {
                wrong(part.name(), task + " looked at other class files there");
            }
        });
    }

    private static SortedSet<String> differences(SortedMap<String, String> before, SortedMap<String, String> now) {
        SortedSet<String> names = new TreeSet<>(before.keySet());
        names.addAll(now.keySet());
        names.removeIf(name -> Objects.equals(before.get(name), now.get(name)));
        return names;
    }

    private void checkAttempts(List<Part> parts) {
        Map<String, String> names = new TreeMap<>();
        for (Part part : parts) {
            String other = names.putIfAbsent(part.receipt().attemptId(), part.name());
            if (other != null) {
                wrong(part.name(), "it is the same one as " + other);
            }
        }
    }

    /** Whether the part has results of what it was given, and of nothing else. */
    private void checkContent(Part part) {
        Assignment given = part.receipt().tests();
        CoverageBaseline coverage = part.coverage();
        given.problems(here.tests()).forEach(problem -> wrong(part.name(), problem));
        if (!coverage.inventory().keySet().equals(here.tests().keySet())) {
            wrong(part.name(), "it has results of " + coverage.inventory().keySet() + " and not of "
                    + here.tests().keySet());
            return;
        }
        SortedSet<String> results = new TreeSet<>();
        coverage.inventory().forEach((task, tests) -> tests.forEach((test, counts) -> {
            results.add(test);
            if (!given.has(task, test)) {
                wrong(part.name(), "it has a result of " + test + " of " + task + ", which it was not given");
            }
            if (counts.failed() > 0) {
                wrong(part.name(), test + " of " + task + " failed");
            }
        }));
        SortedSet<String> others = new TreeSet<>(coverage.testCoverage().keySet());
        others.addAll(coverage.contextTests());
        others.removeAll(results);
        if (!others.isEmpty()) {
            wrong(part.name(), "it says what " + String.join(", ", others) + " ran, and has no result of it");
        }
        SortedSet<String> booted = new TreeSet<>(coverage.taskBoot().keySet());
        booted.removeIf(given::has);
        if (!booted.isEmpty()) {
            wrong(part.name(), "it has a test JVM of " + String.join(", ", booted) + ", of which it was given nothing");
        }
    }

    /** Whether each class of a task has exactly one part. */
    private void checkAssignments(String task, SortedSet<String> tests, List<Part> parts) {
        List<String> whole = parts.stream().filter(part -> part.receipt().tests().whole().contains(task))
                .map(Part::name).toList();
        SortedMap<String, List<String>> owners = new TreeMap<>();
        for (Part part : parts) {
            part.receipt().tests().classes().getOrDefault(task, Collections.emptySortedSet())
                    .forEach(test -> owners.computeIfAbsent(test, key -> new ArrayList<>()).add(part.name()));
        }
        if (whole.size() > 1) {
            problems.add("More than one part has all of " + task + ": " + String.join(", ", whole) + ".");
        }
        if (!whole.isEmpty()) {
            owners.forEach((test, names) -> problems.add(test + " of " + task + " is in " + String.join(", ", names)
                    + ", and " + whole.getFirst() + " has all of the task."));
            return;
        }
        if (tests.isEmpty() && here.withCandidates().contains(task)) {
            problems.add("No part has " + task + ". The gate knows no test in its classes, and another test engine may. "
                    + "Give the whole task to one part (\"" + Assignment.ALL + "\").");
        }
        owners.forEach((test, names) -> {
            if (names.size() > 1) {
                problems.add(test + " of " + task + " is in more than one part: " + String.join(", ", names) + ".");
            }
        });
        SortedSet<String> missing = new TreeSet<>(tests);
        missing.removeAll(owners.keySet());
        if (!missing.isEmpty()) {
            problems.add("No part has these test classes of " + task + ": " + String.join(", ", missing) + ".");
        }
    }
}
