package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.coverage.JunitXmlReports.Reports;
import com.triumphinteractive.testgate.core.coverage.JunitXmlReports.Tally;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The results of a test task, each for the test class that ran it.
 *
 * <p>A report names a result by the class that declares the test, and not by the one that ran it: a nested class that
 * test classes inherit is {@code p.Base$Cases} for all of them. So the test task writes all its results into its test
 * owners file, each one with the chain of classes that Gradle ran it in. That file is the evidence, and the reports
 * are the cross-check: the two must agree completely. Then a result counts for the outermost class of its chain.
 */
public final class TestOwners {

    private static final Set<String> MEMBERS = Set.of("schemaVersion", "task", "run", "results", "testJvms");
    private static final Set<String> ENTRY = Set.of("classes", "method", "executed", "skipped", "failed", "childless");
    private static final Set<String> CHILDLESS = Set.of("name", "descriptor", "executed", "skipped", "failed");
    private static final Tally NONE = new Tally(0, 0, 0);
    /** More differences than this say nothing new. */
    private static final int NAMED = 10;
    private static final String AGAIN = "Run the build again.";
    /** What Gradle calls the class of a test descriptor that says of no class what it is. */
    private static final String UNKNOWN_CLASS = "UnknownClass";

    private final String task;
    private final Path reports;
    private final Path file;

    private TestOwners(String task, Path reports, Path file) {
        this.task = task;
        this.reports = reports;
        this.file = file;
    }

    /**
     * What ran in one chain of classes.
     *
     * @param classes   from the outermost class to the one that the reports name
     * @param method    name of the method or feature descriptor above its invocations
     * @param tests     by display name, with identity hash codes replaced
     * @param childless what Gradle calls composite, and what ended without a child
     */
    private record Entry(List<String> classes, String method, SortedMap<String, Tally> tests, List<Childless> childless) {

        String reportedClass() {
            return classes.getLast();
        }

        String owner() {
            return topLevel(classes.getFirst());
        }

        /** Whether the row is the class itself, which ran without any test, and not a method of it. */
        boolean isClass(Childless row) {
            return row.descriptor().equals(reportedClass());
        }
    }

    private record Childless(String name, String descriptor, Tally tally) {
    }

    private record Content(List<Entry> entries, int testJvms) {
    }

    /**
     * What a test task did in a recording.
     *
     * @param counts    by top-level test class
     * @param foundTest whether any test had a result, a skipped one included. A container without a child is no test,
     *                  as Gradle counts them for {@code failOnNoMatchingTests}
     * @param testJvms  how many test JVMs the task started
     * @param failedOutsideTests test classes with a failure that the reports have outside of a test
     */
    public record Recorded(SortedMap<String, TestCounts> counts, boolean foundTest, int testJvms,
            SortedSet<String> failedOutsideTests) {
    }

    /**
     * @param task    path of the test task
     * @param reports its report directory, which need not exist
     * @param file    its test owners
     * @param marker  id in the execution marker of the task, or {@code null} without one
     * @return counts by top-level test class; empty for a task that neither finished nor has a report
     * @throws TestOwnersException if the file is missing, malformed, of another run, or does not agree with the
     *                             reports, or if there are reports of a task that did not finish
     * @throws IOException         if a report cannot be read
     */
    public static SortedMap<String, TestCounts> results(String task, Path reports, Path file, String marker)
            throws IOException {
        return gated(task, reports, file, marker).counts();
    }

    /** As {@link #results}, with everything that is known about the task. */
    public static Recorded gated(String task, Path reports, Path file, String marker) throws IOException {
        Reports found = Files.isDirectory(reports) ? JunitXmlReports.read(reports)
                : new Reports(0, false, new TreeMap<>());
        return new TestOwners(task, reports, file).results(found, marker, false);
    }

    /**
     * As {@link #results}, for a recording. There a marker says that no test failed for good, because a recording lets
     * no failure pass. So a test that failed and passed was repeated by a plugin, and it counts once, as in a run
     * without a failure. A gate run ignores failures, to report them all: there two results of one name can be an
     * attempt and its retry, or two tests of which one is broken, and nothing in the file tells them apart.
     */
    public static Recorded recorded(String task, Path reports, Path file, String marker) throws IOException {
        return new TestOwners(task, reports, file).results(JunitXmlReports.read(reports), marker, true);
    }

    /**
     * The part of the name before the first {@code $}. Nothing tells a nested class from a top-level class with a
     * dollar sign in its name; the latter gets a name that no recording knows, which fails closed.
     */
    public static String topLevel(String className) {
        int nested = className.indexOf('$', className.lastIndexOf('.') + 2);
        return nested < 0 ? className : className.substring(0, nested);
    }

    private Recorded results(Reports found, String marker, boolean green) throws IOException {
        if (marker == null) {
            if (found.files() > 0) {
                throw refused("has test reports in " + reports + " and no execution marker, so it did not finish, and "
                        + "nothing says which test classes these results belong to. " + AGAIN);
            }
            return new Recorded(new TreeMap<>(), false, 0, new TreeSet<>());
        }
        if (!Files.exists(file)) {
            throw refused("has no test owners (" + file + "). The task writes them each time it runs for the gate or "
                    + "for a recording. " + AGAIN);
        }
        try {
            Content content = content(marker);
            List<Entry> entries = content.entries();
            requireTestsInSuites(entries, found);
            requireClasses(entries);
            requireAgreement(entries, found);
            SortedMap<String, Counts> byTest = byTest(green ? withoutAttempts(entries) : entries, found);
            SortedSet<String> outside = new TreeSet<>(byTest.keySet());
            outside.removeIf(test -> !byTest.get(test).failedOutsideTests);
            return new Recorded(counts(byTest), entries.stream().anyMatch(entry -> !entry.tests().isEmpty()),
                    content.testJvms(), outside);
        } catch (JsonException e) {
            throw refused("has test owners that are not usable (" + file + "): " + e.getMessage() + ". " + AGAIN);
        } catch (ArithmeticException e) {
            throw refused("has test owners that are not usable (" + file + "): impossible numbers. " + AGAIN);
        }
    }

    private TestOwnersException refused(String what) {
        return new TestOwnersException(List.of(task + " " + what));
    }

    private Content content(String marker) throws IOException {
        Map<String, Object> json = CanonicalJson.readFile(file);
        CoverageJson.requireMembers(json, MEMBERS, "test owners");
        if (CanonicalJson.number(json.get("schemaVersion"), "schemaVersion") != 3) {
            throw new JsonException("unsupported schemaVersion, expected test owners version 3 with the number of test "
                    + "JVMs");
        }
        String ofTask = CanonicalJson.string(json.get("task"), "task");
        if (!ofTask.equals(task)) {
            throw new JsonException("they are those of the test task '" + ofTask + "'");
        }
        if (!CanonicalJson.string(json.get("run"), "run").equals(marker)) {
            throw new JsonException("they belong to another run than the execution marker of the task");
        }
        List<Entry> entries = new ArrayList<>();
        Set<Map.Entry<List<String>, String>> chains = new HashSet<>();
        for (Object item : CanonicalJson.array(json.get("results"), "results")) {
            Map<String, Object> entry = CanonicalJson.object(item, "results");
            CoverageJson.requireMembers(entry, ENTRY, "results");
            List<String> classes = CanonicalJson.strings(entry.get("classes"), "classes");
            if (classes.stream().anyMatch(String::isBlank)) {
                throw new JsonException("a chain has a class without a name");
            }
            String method = CanonicalJson.string(entry.get("method"), "method");
            if (method.isEmpty()) {
                throw new JsonException("a test has no method descriptor");
            }
            if (!chains.add(Map.entry(classes, method))) {
                throw new JsonException("the chain " + String.join(" > ", classes) + " has " + method + " twice");
            }
            entries.add(new Entry(classes, method, tests(entry), childless(entry)));
        }
        int testJvms = CoverageJson.count(json.get("testJvms"), "testJvms");
        if (testJvms == 0 && !entries.isEmpty()) {
            throw new JsonException("they have results and no test JVM");
        }
        return new Content(entries, testJvms);
    }

    private static SortedMap<String, Tally> tests(Map<String, Object> entry) {
        SortedMap<String, Integer> executed = numbers(entry, "executed");
        SortedMap<String, Integer> failed = numbers(entry, "failed");
        failed.forEach((name, number) -> {
            if (number > executed.getOrDefault(name, 0)) {
                throw new JsonException("'" + name + "' failed more often than it ran");
            }
        });
        SortedMap<String, Tally> tests = new TreeMap<>();
        executed.forEach((name, number) -> add(tests, name, new Tally(number, 0, failed.getOrDefault(name, 0))));
        numbers(entry, "skipped").forEach((name, number) -> add(tests, name, new Tally(0, number, 0)));
        return tests;
    }

    private static SortedMap<String, Integer> numbers(Map<String, Object> entry, String member) {
        return CoverageJson.map(entry.get(member), member, (value, name) -> {
            int number = CoverageJson.count(value, name);
            if (number == 0) {
                throw new JsonException("'" + name + "' has the number 0 in '" + member + "'");
            }
            return number;
        });
    }

    private static List<Childless> childless(Map<String, Object> entry) {
        List<Childless> result = new ArrayList<>();
        Set<List<String>> seen = new HashSet<>();
        for (Object item : CanonicalJson.array(entry.get("childless"), "childless")) {
            Map<String, Object> row = CanonicalJson.object(item, "childless");
            CoverageJson.requireMembers(row, CHILDLESS, "childless");
            String name = CanonicalJson.string(row.get("name"), "name");
            String descriptor = CanonicalJson.string(row.get("descriptor"), "descriptor");
            Tally tally = new Tally(CoverageJson.count(row.get("executed"), "executed"),
                    CoverageJson.count(row.get("skipped"), "skipped"), CoverageJson.count(row.get("failed"), "failed"));
            if (tally.equals(NONE) || tally.failed() > tally.executed()) {
                throw new JsonException("'" + name + "' has impossible numbers in 'childless'");
            }
            if (!seen.add(List.of(name, descriptor))) {
                throw new JsonException("'" + name + "' (" + descriptor + ") is twice in 'childless'");
            }
            result.add(new Childless(JunitXmlReports.normalize(name), descriptor, tally));
        }
        return result;
    }

    private static void add(SortedMap<String, Tally> names, String name, Tally tally) {
        names.merge(JunitXmlReports.normalize(name), tally, Tally::plus);
    }

    /**
     * A suite of JUnit 4 without a test that JUnit 4 runs, for example one that lists only specifications of Spock 2,
     * is a test without a class for Gradle. It has the display name of the suite, and the reports have it below the
     * name of the test run.
     */
    private void requireTestsInSuites(List<Entry> entries, Reports found) {
        String testRun = "Gradle Test Run " + task;
        SortedMap<String, Tally> ofTestRun = found.classes().containsKey(testRun)
                ? found.classes().get(testRun).names() : new TreeMap<>();
        List<String> empty = entries.stream().filter(entry -> entry.classes().equals(List.of(UNKNOWN_CLASS)))
                .flatMap(entry -> entry.tests().entrySet().stream())
                .filter(test -> test.getValue().equals(ofTestRun.get(test.getKey()))).map(Map.Entry::getKey).toList();
        if (!empty.isEmpty()) {
            throw new TestOwnersException(empty.stream().map(name -> task + " has a suite without results: suite '"
                    + name + "' ran no recognizable tests. Check its members and test engines. Use the JUnit Platform "
                    + "@Suite for Spock 2 specifications.").toList());
        }
    }

    private void requireClasses(List<Entry> entries) {
        for (Entry entry : entries) {
            if (entry.classes().isEmpty() || entry.classes().contains(UNKNOWN_CLASS)) {
                SortedSet<String> names = new TreeSet<>(entry.tests().keySet());
                entry.childless().forEach(row -> names.add(row.name()));
                throw refused("ran '" + (names.isEmpty() ? "" : names.first()) + "' without a test class. The gate "
                        + "selects test classes, so it could neither select nor miss it. Run such tests in a task that "
                        + "is not in testGate.testTasks.");
            }
        }
    }

    /**
     * Gradle writes every test as a test case. For what is composite and has no child there are two forms, and a task
     * has all its reports from one Gradle version.
     */
    private void requireAgreement(List<Entry> entries, Reports found) {
        SortedMap<String, SortedMap<String, Tally>> inReports = new TreeMap<>();
        found.classes().forEach((reportedClass, reported) -> {
            if (!reported.names().isEmpty()) {
                inReports.put(reportedClass, reported.names());
            }
        });
        SortedMap<String, SortedMap<String, Tally>> all = new TreeMap<>();
        SortedMap<String, SortedMap<String, Tally>> skippedOnly = new TreeMap<>();
        for (Entry entry : entries) {
            String reportedClass = entry.reportedClass();
            entry.tests().forEach((name, tally) -> {
                add(all.computeIfAbsent(reportedClass, key -> new TreeMap<>()), name, tally);
                add(skippedOnly.computeIfAbsent(reportedClass, key -> new TreeMap<>()), name, tally);
            });
            for (Childless row : entry.childless()) {
                boolean isClass = entry.isClass(row);
                int depth = entry.classes().size();
                String parent = depth > 1 ? entry.classes().get(depth - 2) : "Gradle Test Run " + task;
                add(all.computeIfAbsent(isClass ? parent : reportedClass, key -> new TreeMap<>()), row.name(),
                        row.tally());
                if (!isClass && row.tally().skipped() > 0) {
                    add(skippedOnly.computeIfAbsent(reportedClass, key -> new TreeMap<>()), row.descriptor(),
                            new Tally(0, row.tally().skipped(), 0));
                }
            }
        }
        List<String> differences = differences(all, inReports);
        List<String> ofOtherForm = differences(skippedOnly, inReports);
        if (ofOtherForm.size() < differences.size()) {
            differences = ofOtherForm;
        }
        if (differences.isEmpty()) {
            return;
        }
        String remedy = found.mergedRetries() ? " The reports have retries that are merged into one test case. Set "
                + "reports.junitXml.mergeReruns to false for this task." : " " + AGAIN + " The task then writes both "
                + "together. If it happens again, look at the directory of the JUnit XML reports of " + task + ": "
                + "either another task writes TEST-*.xml files there too, or this version of Gradle reports these "
                + "results in a form that the gate does not know.";
        List<String> problems = new ArrayList<>();
        for (String difference : differences.subList(0, Math.min(NAMED, differences.size()))) {
            problems.add(task + " has test owners that do not agree with its reports (" + file + "): " + difference
                    + "." + remedy);
        }
        if (differences.size() > NAMED) {
            problems.add(task + " has " + (differences.size() - NAMED) + " more such differences.");
        }
        throw new TestOwnersException(problems);
    }

    private static List<String> differences(SortedMap<String, SortedMap<String, Tally>> owners,
            SortedMap<String, SortedMap<String, Tally>> inReports) {
        List<String> differences = new ArrayList<>();
        SortedSet<String> classes = new TreeSet<>(owners.keySet());
        classes.addAll(inReports.keySet());
        for (String reportedClass : classes) {
            SortedMap<String, Tally> listed = owners.getOrDefault(reportedClass, new TreeMap<>());
            SortedMap<String, Tally> reported = inReports.getOrDefault(reportedClass, new TreeMap<>());
            SortedSet<String> names = new TreeSet<>(listed.keySet());
            names.addAll(reported.keySet());
            for (String name : names) {
                Tally one = reported.getOrDefault(name, NONE);
                Tally other = listed.getOrDefault(name, NONE);
                if (!one.equals(other)) {
                    differences.add(reportedClass + " has '" + name + "' " + one.executed() + " times executed, "
                            + one.skipped() + " times skipped, and " + one.failed() + " times failed in the reports, "
                            + "and " + other.executed() + ", " + other.skipped() + ", and " + other.failed()
                            + " times in the test owners");
                }
            }
        }
        return differences;
    }

    /**
     * The results without the attempts that a later one of the same test made good. A retry can repeat more than the
     * test that failed: a method with all its invocations, or a nested class for all classes that inherit it. So next
     * to an attempt every name needs exactly one result that is no failure, else the number of its tests is unknown.
     */
    private List<Entry> withoutAttempts(List<Entry> entries) {
        Set<String> retried = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.tests().values().stream().anyMatch(TestOwners::retried)
                    || entry.childless().stream().map(Childless::tally).anyMatch(TestOwners::retried)) {
                retried.add(entry.owner());
                retried.add(entry.reportedClass());
            }
        }
        SortedSet<String> problems = new TreeSet<>();
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries) {
            if (!retried.contains(entry.owner()) && !retried.contains(entry.reportedClass())) {
                result.add(entry);
                continue;
            }
            SortedMap<String, Tally> tests = new TreeMap<>();
            entry.tests().forEach((name, tally) -> tests.put(name, once(entry, name, tally, problems)));
            result.add(new Entry(entry.classes(), entry.method(), tests, entry.childless().stream().map(row -> new Childless(
                    row.name(), row.descriptor(), once(entry, row.name(), row.tally(), problems))).toList()));
        }
        if (!problems.isEmpty()) {
            throw new TestOwnersException(List.copyOf(problems));
        }
        return result;
    }

    private static boolean retried(Tally tally) {
        return tally.failed() > 0 && tally.executed() > tally.failed();
    }

    private Tally once(Entry entry, String name, Tally tally, Set<String> problems) {
        int left = Math.addExact(tally.executed() - tally.failed(), tally.skipped());
        if (left > 1) {
            problems.add(task + " ran '" + name + "' of " + entry.reportedClass() + " " + left + " times, and a test "
                    + "of this class failed before it passed. A retry also repeats tests that passed, so nothing says "
                    + "how many tests have this name. Record the baseline again.");
        }
        return retried(tally) ? new Tally(tally.executed() - tally.failed(), tally.skipped(), 0) : tally;
    }

    private static SortedMap<String, Counts> byTest(List<Entry> entries, Reports found) {
        SortedMap<String, Counts> byTest = new TreeMap<>();
        for (Entry entry : entries) {
            Counts counts = byTest.computeIfAbsent(entry.owner(), key -> new Counts());
            entry.tests().values().forEach(tally -> counts.add(entry.reportedClass(), entry.method(), tally));
            for (Childless row : entry.childless()) {
                Tally tally = row.tally();
                // Gradle calls a disabled @ParameterizedClass a success. No test of it ran, whatever the reason.
                counts.add(entry.reportedClass(), entry.method(), entry.isClass(row) ? new Tally(tally.failed(),
                        Math.addExact(tally.executed() - tally.failed(), tally.skipped()), tally.failed()) : tally);
            }
        }
        found.classes().forEach((reportedClass, reported) -> {
            if (reported.otherFailures() > 0) {
                // Nothing says whose failure it is.
                Set<String> owners = new TreeSet<>();
                entries.stream().filter(entry -> entry.reportedClass().equals(reportedClass))
                        .forEach(entry -> owners.add(entry.owner()));
                if (owners.isEmpty()) {
                    owners.add(topLevel(reportedClass));
                }
                for (String owner : owners) {
                    Counts counts = byTest.computeIfAbsent(owner, key -> new Counts());
                    counts.failed = Math.addExact(counts.failed, reported.otherFailures());
                    counts.failedOutsideTests = true;
                }
            }
        });
        return byTest;
    }

    private static SortedMap<String, TestCounts> counts(SortedMap<String, Counts> byTest) {
        SortedMap<String, TestCounts> result = new TreeMap<>();
        byTest.forEach((test, counts) -> {
            if (counts.tests > 0 || counts.failed > 0) {
                result.put(test, new TestCounts(counts.tests, counts.skipped, counts.failed, counts.methods,
                        counts.skippedMethods));
            }
        });
        return result;
    }

    private static final class Counts {
        private int tests;
        private int skipped;
        private int failed;
        private boolean failedOutsideTests;
        private final SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>();
        private final SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>();

        void add(String reportedClass, String name, Tally tally) {
            tests = Math.addExact(tests, Math.addExact(tally.executed(), tally.skipped()));
            skipped += tally.skipped();
            failed += tally.failed();
            if (tally.executed() > 0) {
                methods.computeIfAbsent(reportedClass, key -> new TreeMap<>()).merge(name, tally.executed(),
                        Integer::sum);
            }
            if (tally.skipped() > 0) {
                skippedMethods.computeIfAbsent(reportedClass, key -> new TreeMap<>()).merge(name, tally.skipped(),
                        Integer::sum);
            }
        }
    }
}
