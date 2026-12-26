package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Test classes that inherit a {@code @Nested} class, in every combination of: one to three such classes, one or two
 * tests in the nested class, with and without a test of their own, all in one test task or the first one in another
 * task, and a change of the first one: none, a new class, its deletion, its new name, its move to the other task (by
 * its tag, by a tag that no task knows, or by its source set), and its change into an abstract class with a new
 * subclass.
 *
 * <p>Each combination has a base class of its own, and all of them are in one project, so that one recording, one
 * plan, and one real run of the JUnit Platform for each test task serve them all. The checked run must pass with the
 * results of that run. If the results of the nested class of one of its classes are taken away, it must fail for each
 * combination and name that class. The exception is an added class that still ran a test
 * of its own, because nothing says how many tests a new class has. A renamed class has those of its old name, and a
 * class that became abstract still owes its tests, which its subclass has to run.
 */
class InheritedNestedCombinationsTest {

    private enum Change { NONE, ADD, REMOVE, RENAME, MOVE, RETAG, UNKNOWN_TAG, ABSTRACT }

    /**
     * @param heirs   number of test classes that inherit the nested class: A, B, and C
     * @param tests   number of tests in the nested class
     * @param own     whether each test class has a test of its own
     * @param apart   whether A belongs to the second task, else all belong to the first one
     * @param change  what happens to A after the recording
     */
    private record Group(int id, int heirs, int tests, boolean own, boolean apart, Change change) {

        String name(String suffix) {
            return String.format("S%03d%s", id, suffix);
        }

        String nested() {
            return "p." + name("Base") + "$Cases";
        }

        /** How many classes run the nested class after the change. */
        int heirsAfter() {
            return heirs + (change == Change.ADD ? 1 : change == Change.REMOVE ? -1 : 0);
        }
    }

    private static final String TEST_SOURCES = "src/test/java";

    private EngineProject project;
    /** Whether the tasks have the same classes and split them by the tag "slow"; else each has its source set. */
    private boolean byTag;

    private List<Group> groups() {
        List<Change> changes = byTag
                ? List.of(Change.NONE, Change.ADD, Change.REMOVE, Change.RENAME, Change.RETAG, Change.UNKNOWN_TAG,
                        Change.ABSTRACT)
                : List.of(Change.NONE, Change.ADD, Change.REMOVE, Change.RENAME, Change.MOVE, Change.ABSTRACT);
        List<Group> groups = new ArrayList<>();
        for (int heirs = 1; heirs <= 3; heirs++) {
            for (int tests = 1; tests <= 2; tests++) {
                for (boolean own : List.of(true, false)) {
                    for (boolean apart : List.of(false, true)) {
                        for (Change change : changes) {
                            // Only a class with the tag of the second task can get a wrong one.
                            if (change != Change.UNKNOWN_TAG || apart) {
                                groups.add(new Group(groups.size() + 1, heirs, tests, own, apart, change));
                            }
                        }
                    }
                }
            }
        }
        return groups;
    }

    private String directoryOfA(Group group) {
        return byTag || !group.apart() ? TEST_SOURCES : EngineProject.SECOND_SOURCES;
    }

    private String tagOfA(Group group) {
        return byTag && group.apart() ? "slow" : null;
    }

    private void writeBase(Group group) throws Exception {
        // The second source set does not see the classes of the first one, so there the base class is production code.
        String modifier = byTag ? "" : "public ";
        project.repo.write((byTag ? TEST_SOURCES : "src/main/java") + "/p/" + group.name("Base") + ".java",
                "package p;\nimport org.junit.jupiter.api.Nested;\nimport org.junit.jupiter.api.Test;\n" + modifier
                        + "abstract class " + group.name("Base") + " {\n    @Nested " + modifier + "class Cases {\n"
                        + "        @Test void first() { new Upper().of(\"x\"); }\n" + (group.tests() == 2
                                ? "        @Test void second() { new Upper().of(\"y\"); }\n" : "") + "    }\n}\n");
    }

    private void writeHeir(String directory, String name, String tag, String modifier, String base, boolean own)
            throws Exception {
        String test = own ? "    @org.junit.jupiter.api.Test void own() { new Upper().of(\"x\"); }\n" : "";
        project.repo.write(directory + "/p/" + name + ".java", "package p;\n" + (tag == null ? ""
                : "@org.junit.jupiter.api.Tag(\"" + tag + "\")\n") + modifier + "class " + name + " extends " + base
                + " {\n" + test + "}\n");
    }

    private void writeBaseline(Group group) throws Exception {
        writeBase(group);
        String base = group.name("Base");
        writeHeir(directoryOfA(group), group.name("ATest"), tagOfA(group), "", base, group.own());
        if (group.heirs() >= 2) {
            writeHeir(TEST_SOURCES, group.name("BTest"), null, "", base, group.own());
        }
        if (group.heirs() == 3) {
            writeHeir(TEST_SOURCES, group.name("CTest"), null, "", base, group.own());
        }
    }

    private void change(Group group) throws Exception {
        String base = group.name("Base");
        String a = group.name("ATest");
        String directory = directoryOfA(group);
        String file = directory + "/p/" + a + ".java";
        switch (group.change()) {
            case NONE -> {
            }
            case ADD -> writeHeir(TEST_SOURCES, group.name("NTest"), null, "", base, group.own());
            case REMOVE -> project.repo.delete(file);
            case RENAME -> {
                project.repo.delete(file);
                writeHeir(directory, group.name("RTest"), tagOfA(group), "", base, group.own());
            }
            case MOVE -> {
                project.repo.delete(file);
                writeHeir(group.apart() ? TEST_SOURCES : EngineProject.SECOND_SOURCES, a, null, "", base, group.own());
            }
            case RETAG -> writeHeir(directory, a, group.apart() ? null : "slow", "", base, group.own());
            // The first task leaves out "slow" and nothing else, so it runs the class now.
            case UNKNOWN_TAG -> writeHeir(directory, a, "slwo", "", base, group.own());
            default -> {
                writeHeir(directory, a, tagOfA(group), "abstract ", base, group.own());
                writeHeir(directory, group.name("XTest"), null, "", a, false);
            }
        }
    }

    /** Runs a test task for real. */
    private List<Ran> run(boolean secondTask) throws Exception {
        if (byTag) {
            return secondTask ? project.launchTask("slow", null, "test") : project.launchTask(null, "slow", "test");
        }
        return project.launchTask(null, null, secondTask ? "it" : "test");
    }

    private void writeResults(List<Ran> first, List<Ran> second) throws Exception {
        // The files of Gradle 9.9.4 in one project, and those of Gradle 9.0.0 in the other one.
        project.report("build/results", first, byTag);
        project.report("build/itresults", second, byTag);
    }

    /** The classes that ran the nested class of a group, in both tasks. */
    private static SortedSet<String> runners(Group group, List<Ran> first, List<Ran> second) {
        SortedSet<String> runners = new TreeSet<>();
        for (List<Ran> results : List.of(first, second)) {
            results.stream().filter(ran -> ran.reportedClass().equals(group.nested()))
                    .forEach(ran -> runners.add(ran.runner()));
        }
        return runners;
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void everyChangeOfTheClassesPassesIfAllOfThemRanAndFailsIfOneDidNot(boolean tasksByTag, @TempDir Path temp)
            throws Exception {
        byTag = tasksByTag;
        project = new EngineProject(temp.toRealPath());
        if (byTag) {
            project.discovery.put("excludeTags", "[slow]");
        }
        project.createWithBaseline();
        project.secondTask = ":integrationTest";
        project.splitByTag = byTag;
        List<Group> groups = groups();
        for (Group group : groups) {
            writeBaseline(group);
        }
        project.repo.commit();
        project.graph();
        List<Ran> first = run(false);
        List<Ran> second = run(true);
        for (Group group : groups) {
            assertEquals(group.heirs(), runners(group, first, second).size(), group.toString());
        }
        writeResults(first, second);
        project.shards(first, second);
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();

        for (Group group : groups) {
            change(group);
        }
        project.repo.commit();
        project.graph();
        SortedSet<String> known = new TreeSet<>();
        Stream.concat(first.stream(), second.stream()).forEach(ran -> known.add(ran.runner()));
        first = run(false);
        second = run(true);
        for (Group group : groups) {
            assertEquals(group.heirsAfter(), runners(group, first, second).size(), group.toString());
        }
        Map<String, Object> plan = project.plan();
        assertEquals("FULL", plan.get("decision"), project.output);
        project.clearResults();
        writeResults(first, second);
        project.expect(0, "verify", project.verifyRequest());

        for (boolean last : List.of(false, true)) {
            List<Ran> firstLeft = new ArrayList<>(first);
            List<Ran> secondLeft = new ArrayList<>(second);
            Set<String> incomplete = new TreeSet<>();
            for (Group group : groups) {
                SortedSet<String> runners = runners(group, first, second);
                if (!runners.isEmpty()) {
                    String missing = last ? runners.last() : runners.first();
                    for (List<Ran> results : List.of(firstLeft, secondLeft)) {
                        results.removeIf(ran -> ran.reportedClass().equals(group.nested())
                                && ran.runner().equals(missing));
                    }
                    if (known.contains(missing) || !group.own()
                            || missing.equals("p." + group.name("RTest"))) {
                        incomplete.add(missing);
                    }
                    if (missing.equals("p." + group.name("XTest"))) {
                        incomplete.add("p." + group.name("ATest"));
                    }
                }
            }
            project.clearResults();
            writeResults(firstLeft, secondLeft);
            project.expect(2, "verify", project.verifyRequest());
            Set<String> named = new TreeSet<>();
            Matcher problem = Pattern.compile("(?m)^(?:[A-Z_]+: \\S+ \\(run by (\\S+)\\) ran 'first|"
                    + "TEST_NOT_EXECUTED: (\\S+) was selected )").matcher(project.errors);
            while (problem.find()) {
                named.add(problem.group(1) == null ? problem.group(2) : problem.group(1));
            }
            assertEquals(incomplete, named, project.errors);
        }
    }
}
