package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.tasks.testing.TestDescriptor;
import org.gradle.api.tasks.testing.TestListener;
import org.gradle.api.tasks.testing.TestResult;
import org.gradle.api.tasks.testing.TestResult.ResultType;

/**
 * Notes every result of a test task with the classes that lead to it (section 9 of the contract, test owners). A
 * report names a result by the class that declares the test: {@code p.Base$Cases} for a nested class that a test class
 * inherits, whichever class ran it. The descriptors that Gradle gives a listener still have the class that ran:
 * {@code p.LowerTest > p.Base$Cases > a()}. This class only writes down what Gradle says. What it means for a test
 * class is decided by the engine.
 *
 * <p>A result is a descriptor without children. A test is one, and so is a composite that ends without a child, for
 * example a disabled {@code @ParameterizedTest}: Gradle calls only {@link #afterSuite} for it.
 *
 * <p>One instance belongs to one execution of one test task. It is made directly before the tests and written directly
 * after them, so nothing of it is part of the configuration cache, and a second execution starts empty. Gradle calls
 * a listener from the thread that dispatches the results of all test JVMs of the task. That is not part of its
 * contract, so every access is synchronized.
 */
final class TestOwners implements TestListener {

    private static final String TEST_RUN = "Gradle Test Run ";
    private static final String TEST_JVM = "Gradle Test Executor ";

    /** The composites that have a child, until they end. By identity: Gradle passes the same object each time. */
    private final Set<TestDescriptor> parents = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Chain, Results> results = new TreeMap<>();
    /** Test JVMs that ended without saying so. */
    private final Set<String> lostJvms = new TreeSet<>();
    private int testJvms;

    @Override
    public synchronized void beforeSuite(TestDescriptor suite) {
        noteParent(suite);
        if (suite.getParent() != null && isRunOrJvm(suite)) {
            testJvms++;
        }
    }

    @Override
    public synchronized void beforeTest(TestDescriptor test) {
        noteParent(test);
    }

    private void noteParent(TestDescriptor child) {
        if (child.getParent() != null) {
            parents.add(child.getParent());
        }
    }

    @Override
    public synchronized void afterSuite(TestDescriptor suite, TestResult result) {
        // A test JVM that says that it is done succeeds or fails, also if all its tests were skipped or it had none.
        // Gradle closes the level as skipped if the JVM never said it.
        if (suite.getParent() != null && isRunOrJvm(suite) && result.getResultType() == ResultType.SKIPPED) {
            lostJvms.add(displayName(suite));
        }
        if (!parents.remove(suite) && !isRunOrJvm(suite)) {
            count(results(suite).childless.computeIfAbsent(
                    new Childless(reported(displayName(suite)), reported(suite.getName())), key -> new int[3]), result);
        }
    }

    @Override
    public synchronized void afterTest(TestDescriptor test, TestResult result) {
        count(results(test).tests.computeIfAbsent(reported(displayName(test)), key -> new int[3]), result);
    }

    /**
     * The test JVMs that ended in the middle of the tests. Gradle fails the task for an exit code other than 0. On
     * Linux it lets a test JVM pass that ends with 0, for example by {@code System.exit(0)} in a test, and the tests
     * that this JVM still had to run have no result at all.
     */
    synchronized Set<String> lostJvms() {
        return new TreeSet<>(lostJvms);
    }

    /** The two outermost levels: the run of the task, and a test JVM. A JVM that got no class has no child. */
    private static boolean isRunOrJvm(TestDescriptor suite) {
        TestDescriptor parent = suite.getParent();
        return parent == null || parent.getParent() == null && suite.getClassName() == null
                && suite.getName().startsWith(TEST_JVM) && parent.getName().startsWith(TEST_RUN);
    }

    private Results results(TestDescriptor descriptor) {
        return results.computeIfAbsent(Chain.of(descriptor), chain -> new Results());
    }

    private static String displayName(TestDescriptor descriptor) {
        return descriptor.getDisplayName() == null ? descriptor.getName() : descriptor.getDisplayName();
    }

    private static void count(int[] counts, TestResult result) {
        switch (result.getResultType()) {
            case SKIPPED -> counts[1]++;
            case FAILURE -> {
                counts[0]++;
                counts[2]++;
            }
            default -> counts[0]++;
        }
    }

    /**
     * A string as a parser reads it from the report. XML 1.0 has no way to write most control characters, a
     * surrogate without its partner, and U+FFFE and U+FFFF, and Gradle writes a question mark for each of them.
     * Everything else comes back as it was: Gradle writes tabs, line ends, and the other characters that a parser
     * would change as character references.
     */
    static String reported(String string) {
        if (string == null) {
            return "";
        }
        StringBuilder out = null;
        for (int i = 0; i < string.length(); ) {
            int point = string.codePointAt(i);
            int length = Character.charCount(point);
            boolean legal = point == 0x9 || point == 0xa || point == 0xd || point >= 0x20 && point <= 0xd7ff
                    || point >= 0xe000 && point <= 0xfffd || point >= 0x10000;
            if (!legal && out == null) {
                out = new StringBuilder(string.length()).append(string, 0, i);
            }
            if (out != null) {
                if (legal) {
                    out.append(string, i, i + length);
                } else {
                    out.append('?');
                }
            }
            i += length;
        }
        return out == null ? string : out.toString();
    }

    /**
     * Writes the file of the task. Entry by entry: a task can have a hundred thousand results, and they are in memory
     * once already.
     *
     * @param run the id that the execution marker of the task gets
     */
    synchronized void write(File file, String task, String run) {
        RunFiles.write(file, out -> {
            CanonicalWriter json = new CanonicalWriter(out);
            json.object(() -> {
                json.member("results").array(results.entrySet(), each -> entry(json, each.getKey(), each.getValue()));
                json.member("run").string(run);
                json.member("schemaVersion").number(3);
                json.member("task").string(task);
                json.member("testJvms").number(testJvms);
            });
            json.end();
        });
    }

    private static void entry(CanonicalWriter json, Chain chain, Results results) throws IOException {
        json.object(() -> {
            json.member("childless").array(results.childless.entrySet(), row -> json.object(() -> {
                json.member("descriptor").string(row.getKey().descriptor);
                json.member("executed").number(row.getValue()[0]);
                json.member("failed").number(row.getValue()[2]);
                json.member("name").string(row.getKey().name);
                json.member("skipped").number(row.getValue()[1]);
            }));
            json.member("classes").array(chain.classes, json::string);
            tests(json.member("executed"), results.tests, 0);
            tests(json.member("failed"), results.tests, 2);
            json.member("method").string(chain.method);
            tests(json.member("skipped"), results.tests, 1);
        });
    }

    private static void tests(CanonicalWriter json, Map<String, int[]> tests, int kind) throws IOException {
        json.object(() -> {
            for (Map.Entry<String, int[]> test : tests.entrySet()) {
                if (test.getValue()[kind] > 0) {
                    json.member(test.getKey()).number(test.getValue()[kind]);
                }
            }
        });
    }

    /** What ran below one chain of classes: executed, skipped, and failed results. */
    private static final class Results {

        private final Map<String, int[]> tests = new TreeMap<>();
        private final Map<Childless, int[]> childless = new TreeMap<>();
    }

    /** The classes from the outermost one down to a result. A shorter list comes before one that it begins. */
    private static final class Chain implements Comparable<Chain> {

        private final List<String> classes;

        private final String method;

        private Chain(List<String> classes, String method) {
            this.classes = classes;
            this.method = method;
        }

        static Chain of(TestDescriptor result) {
            List<String> classes = new ArrayList<>();
            for (TestDescriptor level = result; level != null; level = level.getParent()) {
                // The descriptor of a class has the name of the class. That of a method, of a container of dynamic
                // tests, or of one invocation of a class only says which class it belongs to, or nothing.
                if (level.getClassName() != null && level.getClassName().equals(level.getName())) {
                    classes.add(0, reported(level.getClassName()));
                }
            }
            if (result.getClassName() != null && !result.getClassName().isBlank()) {
                String own = reported(result.getClassName());
                if (classes.isEmpty() || !classes.get(classes.size() - 1).equals(own)) {
                    classes.add(own);
                }
            }
            // The first descriptor below the class names the method, even when the leaf names an
            // invocation, a dynamic test below several containers, or an unrolled Spock iteration.
            TestDescriptor method = result;
            for (TestDescriptor parent = result.getParent(); parent != null; parent = parent.getParent()) {
                if (parent.getClassName() != null && parent.getClassName().equals(parent.getName())) {
                    break;
                }
                if (parent.getClassName() != null && parent.getClassName().equals(result.getClassName())) {
                    method = parent;
                }
            }
            return new Chain(classes, reported(method.getName()));
        }

        @Override
        public int compareTo(Chain other) {
            for (int i = 0; i < Math.min(classes.size(), other.classes.size()); i++) {
                int order = classes.get(i).compareTo(other.classes.get(i));
                if (order != 0) {
                    return order;
                }
            }
            int length = Integer.compare(classes.size(), other.classes.size());
            return length == 0 ? method.compareTo(other.method) : length;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Chain chain && classes.equals(chain.classes) && method.equals(chain.method);
        }

        @Override
        public int hashCode() {
            return 31 * classes.hashCode() + method.hashCode();
        }
    }

    /** A composite without children. Gradle 9.0.0 reports it by the name of its descriptor, later versions do not. */
    private static final class Childless implements Comparable<Childless> {

        private final String name;
        private final String descriptor;

        Childless(String name, String descriptor) {
            this.name = name;
            this.descriptor = descriptor;
        }

        @Override
        public int compareTo(Childless other) {
            int order = name.compareTo(other.name);
            return order == 0 ? descriptor.compareTo(other.descriptor) : order;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Childless childless && compareTo(childless) == 0;
        }

        @Override
        public int hashCode() {
            return 31 * name.hashCode() + descriptor.hashCode();
        }
    }
}
