package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * A project with one or two test tasks whose baseline and whose checked run are real runs of the JUnit Platform, with
 * the tag filter or the class directories of each task. The reports, the test owners, and the shards all come from the
 * same run. A test takes results away from a run to show a class that did not run.
 */
final class RealRun {

    static final String BASE = "src/test/java/p/Base.java";
    static final String LOWER_TEST = "src/test/java/p/LowerTest.java";
    static final String SLOW_TEST = "src/test/java/p/SlowTest.java";

    /** How the project has two test tasks, if it does. */
    enum Tasks {
        ONE,
        /** {@code :test} leaves out the tag "slow", the other task runs nothing else. Both have the same classes. */
        WITHOUT_SLOW,
        /** {@code :test} runs the tag "fast", the other task the tag "slow". Both have the same classes. */
        FAST_AND_SLOW,
        /** Each task has its source set. */
        SOURCE_SETS,
        /** Each task has its source set, and the other task runs only the tag "slow" of its own. */
        SLOW_SOURCE_SET
    }

    final EngineProject project;
    private Tasks tasks;
    /** Whether the reports are those of Gradle 9.9.4, else those of Gradle 9.0.0. */
    boolean filePerRun = true;
    /** The results of each task. The second list is {@code null} if there is no second task. */
    List<Ran> first;
    List<Ran> second;

    RealRun(Path temp, Tasks tasks) throws Exception {
        this.project = new EngineProject(temp.toRealPath());
        this.tasks = tasks;
        if (tasks == Tasks.WITHOUT_SLOW) {
            project.discovery.put("excludeTags", "[slow]");
        } else if (tasks == Tasks.FAST_AND_SLOW) {
            project.discovery.put("includeTags", "[fast]");
        }
        project.createWithBaseline();
        if (tasks != Tasks.ONE) {
            project.secondTask = ":integrationTest";
            project.splitByTag = tasks == Tasks.WITHOUT_SLOW || tasks == Tasks.FAST_AND_SLOW;
        }
        if (tasks == Tasks.FAST_AND_SLOW) {
            write("src/test/java/p/AdderTest.java", "package p;\n@org.junit.jupiter.api.Tag(\"fast\")\n"
                    + "class AdderTest {\n    @org.junit.jupiter.api.Test void one() { new Adder().add(1, 2); }\n}\n");
        }
    }

    /** An edit of the build script: a new task runs the tag "slow", and {@code :test} leaves it out from now on. */
    void addSlowTask() {
        tasks = Tasks.WITHOUT_SLOW;
        project.discovery.put("excludeTags", "[slow]");
        project.secondTask = ":slowTest";
        project.splitByTag = true;
    }

    void write(String path, String source) throws Exception {
        project.repo.write(path, source);
    }

    void delete(String path) throws Exception {
        project.repo.delete(path);
    }

    /** An edit of production code that every test class of the package runs, apart from AdderTest. */
    void editUpper() throws Exception {
        write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.trim().toUpperCase(); } }\n");
    }

    /** An abstract class Base with a nested class Cases that has the given tests. */
    static String base(String modifier, String... tests) {
        StringBuilder source = new StringBuilder("package p;\nimport org.junit.jupiter.api.Nested;\n"
                + "import org.junit.jupiter.api.Test;\n" + modifier + "abstract class Base {\n    @Nested " + modifier
                + "class Cases {\n");
        for (String test : tests) {
            source.append("        @Test void ").append(test).append("() { new Upper().of(\"x\"); }\n");
        }
        return source.append("    }\n}\n").toString();
    }

    /**
     * A test class that inherits from Base.
     *
     * @param tag  for the class, or {@code null}
     * @param body the members of the class; {@code own} for a test of its own
     */
    static String heir(String name, String tag, String body) {
        return testClass(name + " extends Base", tag, body);
    }

    /** A test class with members as for {@link #heir}. */
    static String testClass(String name, String tag, String body) {
        return "package p;\n" + (tag == null ? "" : "@org.junit.jupiter.api.Tag(\"" + tag + "\")\n") + "class " + name
                + " {\n" + (body.equals("own") ? test("own") : body) + "}\n";
    }

    static String test(String name) {
        return "    @org.junit.jupiter.api.Test void " + name + "() { new Upper().of(\"x\"); }\n";
    }

    /** Compiles, and runs each test task for real. */
    void run() throws Exception {
        project.graph();
        second = null;
        switch (tasks) {
            case ONE -> first = project.launchTask(null, null, "test");
            case WITHOUT_SLOW -> {
                first = project.launchTask(null, "slow", "test");
                second = project.launchTask("slow", null, "test", "it");
            }
            case FAST_AND_SLOW -> {
                first = project.launchTask("fast", null, "test");
                second = project.launchTask("slow", null, "test", "it");
            }
            default -> {
                first = project.launchTask(null, null, "test");
                second = project.launchTask(tasks == Tasks.SLOW_SOURCE_SET ? "slow" : null, null, "it");
            }
        }
    }

    /** Commits, and records a baseline with a real run. */
    void record() throws Exception {
        project.repo.commit();
        run();
        recordResults();
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
    }

    /** Writes the reports, test owners, and shards of a recording. */
    void recordResults() throws Exception {
        project.repo.delete("build/results/TEST-p.AdderTest.xml");
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        writeReports();
        project.shards(first, second);
    }

    private void writeReports() throws Exception {
        project.report("build/results", first, filePerRun);
        if (second != null) {
            project.report("build/itresults", second, filePerRun);
        }
    }

    /** Commits, plans, runs the tests for real, and writes the results of the classes that the plan selected. */
    Map<String, Object> commitPlanAndRun() throws Exception {
        project.repo.commit();
        run();
        Map<String, Object> plan = project.plan();
        Map<String, Object> selected = CanonicalJson.object(plan.get("selectedTests"), "selectedTests");
        first = selected(first, selected.get(":test"));
        if (second != null) {
            second = selected(second, selected.get(project.secondTask));
        }
        writeResults();
        return plan;
    }

    private static List<Ran> selected(List<Ran> results, Object selected) {
        return results.stream().filter(ran -> CanonicalJson.strings(selected, "selected").contains(ran.runner()))
                .toList();
    }

    /** Writes the results as those of the current plan, in the place of all others. */
    void writeResults() throws Exception {
        project.clearResults();
        writeReports();
    }

    /** Takes results away, in both tasks. There must be one. */
    void without(Predicate<Ran> missing) throws Exception {
        List<Ran> kept = new ArrayList<>(first);
        boolean removed = kept.removeIf(missing);
        first = kept;
        if (second != null) {
            kept = new ArrayList<>(second);
            removed |= kept.removeIf(missing);
            second = kept;
        }
        if (!removed) {
            throw new AssertionError("Nothing to take away from " + first + " and " + second);
        }
        writeResults();
    }

    void withoutRunOf(String runner, String reportedClass) throws Exception {
        without(ran -> ran.runner().equals(runner) && ran.reportedClass().equals(reportedClass));
    }

    /** What ran of a class in a task: {@code a() by p.UpperTest}, with {@code ?} before a skipped test. */
    static List<String> ran(List<Ran> results, String reportedClass) {
        return results.stream().filter(ran -> ran.reportedClass().equals(reportedClass))
                .map(ran -> (ran.skipped() ? "?" : "") + ran.name() + " by " + ran.runner()).sorted().toList();
    }

    void passes() throws Exception {
        project.expect(0, "verify", project.verifyRequest());
    }

    /** The check fails with exactly these problems, each one given by its beginning, and the receipt is refused. */
    void fails(String... problems) throws Exception {
        project.expect(2, "verify", project.verifyRequest());
        List<String> lines = project.errors.lines().filter(line -> line.matches("[A-Z_]+: .*")).toList();
        if (lines.size() != problems.length) {
            throw new AssertionError("Expected " + problems.length + " problems:\n" + project.errors);
        }
        for (String problem : problems) {
            if (lines.stream().noneMatch(line -> line.startsWith(problem))) {
                throw new AssertionError("Expected " + problem + "\n" + project.errors);
            }
        }
        project.expectRefusedReceipt("");
    }
}
