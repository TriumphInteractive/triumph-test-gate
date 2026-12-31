package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import org.gradle.api.tasks.testing.TestDescriptor;
import org.gradle.api.tasks.testing.TestResult;
import org.gradle.api.tasks.testing.TestResult.ResultType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestOwnersTest {

    private static final TestDescriptor RUN = descriptor("Gradle Test Run :test", null, null);
    private static final TestDescriptor WORKER = descriptor("Gradle Test Executor 3", null, RUN);

    @TempDir
    Path directory;

    /** Descriptors as Gradle gives them: the classes from the one that ran down to the one of the test. */
    private static TestDescriptor test(String name, String... classes) {
        TestDescriptor parent = WORKER;
        for (int i = 0; i < classes.length - 1; i++) {
            parent = descriptor(classes[i], classes[i], parent);
        }
        return descriptor(name, classes[classes.length - 1], parent);
    }

    private static TestDescriptor descriptor(String name, String className, TestDescriptor parent) {
        return (TestDescriptor) Proxy.newProxyInstance(TestOwnersTest.class.getClassLoader(),
                new Class<?>[] {TestDescriptor.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName", "getDisplayName" -> name;
                    case "getClassName" -> className;
                    case "getParent" -> parent;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static TestResult result(ResultType type) {
        return (TestResult) Proxy.newProxyInstance(TestOwnersTest.class.getClassLoader(),
                new Class<?>[] {TestResult.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("getResultType")) {
                        return type;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    /** The rows of the file: classes, name, and the numbers executed, skipped, and failed. */
    private List<String> lines(TestOwners owners) {
        List<String> lines = new ArrayList<>();
        for (Object element : (List<?>) document(owners).get("results")) {
            Map<?, ?> entry = (Map<?, ?>) element;
            String chain = String.join(">", ((List<?>) entry.get("classes")).stream().map(String.class::cast).toList());
            Map<String, String> tests = new TreeMap<>();
            for (String kind : List.of("executed", "skipped", "failed")) {
                ((Map<?, ?>) entry.get(kind)).forEach((name, count) ->
                        tests.merge((String) name, kind + "=" + count, (a, b) -> a + " " + b));
            }
            tests.forEach((name, counts) -> lines.add(chain + " " + name + " " + counts));
            for (Object row : (List<?>) entry.get("childless")) {
                Map<?, ?> childless = (Map<?, ?>) row;
                lines.add(chain + " childless " + childless.get("name") + " (" + childless.get("descriptor") + ") "
                        + childless.get("executed") + "/" + childless.get("skipped") + "/" + childless.get("failed"));
            }
        }
        return lines;
    }

    /** What is in the file, which has to be canonical for the engine. */
    private Map<String, Object> document(TestOwners owners) {
        Path file = directory.resolve("owners/test.json");
        owners.write(file.toFile(), ":test", "run-1");
        try {
            String text = Files.readString(file);
            Map<String, Object> document = CanonicalJson.parseObject(text);
            assertEquals(CanonicalJson.write(document), text);
            assertEquals(Set.of("results", "run", "schemaVersion", "task", "testJvms"), document.keySet());
            return document;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** On Linux, Gradle reports nothing else about a test JVM that ends with exit code 0 before its tests do. */
    @Test
    void knowsTheTestJvmsThatEndedBeforeTheirTests() {
        for (ResultType healthy : List.of(ResultType.SUCCESS, ResultType.FAILURE)) {
            TestOwners owners = new TestOwners();
            TestDescriptor testClass = descriptor("p.OffTest", "p.OffTest", WORKER);
            owners.beforeSuite(WORKER);
            owners.beforeSuite(testClass);
            owners.afterSuite(testClass, result(ResultType.SKIPPED));
            owners.afterSuite(WORKER, result(healthy));
            owners.afterSuite(RUN, result(ResultType.SKIPPED));
            assertEquals(Set.of(), owners.lostJvms());
        }
        TestOwners owners = new TestOwners();
        owners.beforeSuite(WORKER);
        owners.afterSuite(WORKER, result(ResultType.SKIPPED));
        assertEquals(Set.of("Gradle Test Executor 3"), owners.lostJvms());
    }

    @Test
    void hasEveryResultWithItsChainOfClasses() {
        TestOwners owners = new TestOwners();
        owners.afterTest(test("own()", "p.LowerTest"), result(ResultType.SUCCESS));
        owners.afterTest(test("inner()", "p.LowerTest", "p.LowerTest$Inner"), result(ResultType.SUCCESS));
        owners.afterTest(test("a()", "p.LowerTest", "p.Base$Cases"), result(ResultType.SUCCESS));
        owners.afterTest(test("a()", "p.UpperTest", "p.Base$Cases"), result(ResultType.FAILURE));
        owners.afterTest(test("b()", "p.UpperTest", "p.Base$Cases", "p.Base$Cases$Deep"), result(ResultType.SKIPPED));
        // Levels that are no class: a method with its class, an invocation without one, and a class name of a test
        // that no level above it has.
        TestDescriptor testClass = descriptor("p.ValuesTest", "p.ValuesTest", WORKER);
        TestDescriptor invocation = descriptor("[0]", null, testClass);
        TestDescriptor method = descriptor("each(int)", "p.ValuesTest", invocation);
        owners.afterTest(descriptor("[1] 1", "p.ValuesTest", method), result(ResultType.SUCCESS));
        owners.afterTest(descriptor("elsewhere", "p.Other", invocation), result(ResultType.SUCCESS));
        owners.afterTest(descriptor("blank", " ", invocation), result(ResultType.SUCCESS));
        owners.afterTest(descriptor("classless", null, WORKER), result(ResultType.SUCCESS));

        assertEquals(List.of(
                " classless executed=1",
                "p.LowerTest own() executed=1",
                "p.LowerTest>p.Base$Cases a() executed=1",
                "p.LowerTest>p.LowerTest$Inner inner() executed=1",
                "p.UpperTest>p.Base$Cases a() executed=1 failed=1",
                "p.UpperTest>p.Base$Cases>p.Base$Cases$Deep b() skipped=1",
                "p.ValuesTest blank executed=1",
                "p.ValuesTest [1] 1 executed=1",
                "p.ValuesTest>p.Other elsewhere executed=1"), lines(owners));
    }

    @Test
    void aCompositeIsAResultOnlyIfNothingBeganBelowIt() {
        TestOwners owners = new TestOwners();
        TestDescriptor testClass = descriptor("p.LowerTest", "p.LowerTest", WORKER);
        TestDescriptor full = descriptor("full()", "p.LowerTest", testClass);
        TestDescriptor child = descriptor("[1]", "p.LowerTest", full);
        TestDescriptor outer = descriptor("outer()", "p.LowerTest", testClass);
        TestDescriptor hollow = descriptor("hollow", "p.LowerTest", outer);
        List.of(RUN, WORKER, testClass, full).forEach(owners::beforeSuite);
        owners.beforeTest(child);
        owners.afterTest(child, result(ResultType.SUCCESS));
        owners.afterSuite(full, result(ResultType.SUCCESS));
        List.of(outer, hollow).forEach(owners::beforeSuite);
        owners.afterSuite(hollow, result(ResultType.SKIPPED));
        owners.afterSuite(outer, result(ResultType.SUCCESS));
        owners.afterSuite(testClass, result(ResultType.SUCCESS));
        // A class that ends without a test, and a test JVM that got no class, which is no result.
        TestDescriptor off = descriptor("p.OffTest", "p.OffTest", WORKER);
        owners.beforeSuite(off);
        owners.afterSuite(off, result(ResultType.FAILURE));
        TestDescriptor idle = descriptor("Gradle Test Executor 4", null, RUN);
        owners.beforeSuite(idle);
        owners.afterSuite(idle, result(ResultType.SUCCESS));
        owners.afterSuite(WORKER, result(ResultType.SUCCESS));
        owners.afterSuite(RUN, result(ResultType.SUCCESS));

        assertEquals(List.of("p.LowerTest [1] executed=1", "p.LowerTest childless hollow (hollow) 0/1/0",
                "p.OffTest childless p.OffTest (p.OffTest) 1/0/1"), lines(owners));
        // The run itself is none of them.
        assertEquals(2, ((Number) document(owners).get("testJvms")).intValue());
    }

    @Test
    void countsResultsOfOneNameTogether() {
        TestOwners owners = new TestOwners();
        for (ResultType type : List.of(ResultType.SUCCESS, ResultType.FAILURE, ResultType.SKIPPED,
                ResultType.SUCCESS)) {
            owners.afterTest(test("same name", "p.LowerTest", "p.Base$Cases"), result(type));
            owners.afterSuite(test("same name", "p.LowerTest", "p.Base$Cases"), result(type));
        }
        assertEquals(List.of("p.LowerTest>p.Base$Cases same name executed=3 skipped=1 failed=1",
                "p.LowerTest>p.Base$Cases childless same name (same name) 3/1/1"), lines(owners));
    }

    @Test
    void writesWhatTheEngineCallsCanonical() throws Exception {
        TestOwners owners = new TestOwners();
        List<String> names = List.of("[1] \"x\"", "back\\slash", "line\nfeed\r\ttab", "\u007f\u0085", "\u00e4\u20ac",
                "\ud83d\ude00", "</testcase>", "");
        for (String name : names) {
            for (String[] chain : new String[][] {{"p.B", "p.A$Cases"}, {"p.B"}, {"p.A$Test", "p.A$Cases"}}) {
                owners.afterTest(test(name, chain), result(ResultType.SUCCESS));
                owners.afterSuite(test(name, chain), result(ResultType.SKIPPED));
            }
        }
        // document() compares the text with what the engine makes of its content.
        Map<String, Object> document = document(owners);
        assertEquals(":test", document.get("task"));
        assertEquals("run-1", document.get("run"));
        List<?> results = (List<?>) document.get("results");
        assertEquals(3 * names.size(), results.size());
        int index = 0;
        for (List<String> chain : List.of(List.of("p.A$Test", "p.A$Cases"), List.of("p.B"),
                List.of("p.B", "p.A$Cases"))) {
            for (String name : names.stream().sorted().toList()) {
                Map<?, ?> entry = (Map<?, ?>) results.get(index++);
                assertEquals(chain, entry.get("classes"));
                assertEquals(name, entry.get("method"));
                assertEquals(Set.of(name), ((Map<?, ?>) entry.get("executed")).keySet());
                assertEquals(List.of(name), ((List<?>) entry.get("childless")).stream()
                        .map(row -> ((Map<?, ?>) row).get("name")).toList());
            }
        }

        // A second write replaces the first one, nothing else is left, and a run without a result has a file.
        Path file = directory.resolve("owners/test.json");
        new TestOwners().write(file.toFile(), ":test", "run-2");
        assertEquals("{\n  \"results\": [],\n"
                + "  \"run\": \"run-2\",\n  \"schemaVersion\": 3,\n  \"task\": \":test\",\n  \"testJvms\": 0\n}\n",
                Files.readString(file));
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }
    }

    /** A name for each result, as with a table of parameters: none is lost, and the file is still canonical. */
    @Test
    void holdsAHundredThousandResults() {
        TestOwners owners = new TestOwners();
        int classes = 100;
        int calls = 1000;
        for (int testClass = 0; testClass < classes; testClass++) {
            TestDescriptor parent = test("each(int)", "p.C" + testClass + "Test", "p.Base$Cases");
            for (int call = 0; call < calls; call++) {
                TestDescriptor test = descriptor("[" + call + "] value " + call, "p.Base$Cases", parent);
                owners.beforeTest(test);
                owners.afterTest(test, result(ResultType.SUCCESS));
            }
            owners.afterSuite(parent, result(ResultType.SUCCESS));
        }
        List<?> results = (List<?>) document(owners).get("results");
        assertEquals(classes, results.size());
        for (Object entry : results) {
            assertEquals("each(int)", ((Map<?, ?>) entry).get("method"));
            assertEquals(calls, ((Map<?, ?>) ((Map<?, ?>) entry).get("executed")).size());
            assertEquals(List.of(), ((Map<?, ?>) entry).get("childless"));
        }
    }

    @Test
    void countsCallsOfSeveralThreads() throws Exception {
        TestOwners owners = new TestOwners();
        int threads = 8;
        int calls = 2000;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> running = new ArrayList<>();
        for (int thread = 0; thread < threads; thread++) {
            String testClass = "p.T" + thread % 2;
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                for (int call = 0; call < calls; call++) {
                    TestDescriptor test = test("t" + call % 5, testClass, "p.Base$Cases");
                    owners.beforeTest(test);
                    owners.afterTest(test, result(call % 2 == 0 ? ResultType.SUCCESS : ResultType.SKIPPED));
                }
            });
            worker.start();
            running.add(worker);
        }
        start.countDown();
        for (Thread worker : running) {
            worker.join();
        }

        List<String> expected = new ArrayList<>();
        for (String testClass : List.of("p.T0", "p.T1")) {
            for (int name = 0; name < 5; name++) {
                expected.add(testClass + ">p.Base$Cases t" + name + " executed=800 skipped=800");
            }
        }
        assertEquals(expected, lines(owners));
    }

    /** What Gradle writes into a report and a parser reads back: a question mark for what XML 1.0 cannot have. */
    @Test
    void writesNamesAsAReportHasThem() {
        assertEquals("a?b?", TestOwners.reported("a\u0001b\0"));
        assertEquals("? ?? ?", TestOwners.reported("\ud83d \ude00\ud83d \ude00"));
        assertEquals("??", TestOwners.reported("\ufffe\uffff"));
        assertEquals("", TestOwners.reported(null));
        for (String same : List.of("", "plain()", "\t\n\r \u007f\u0085\u009f\ufffd", "\ud83d\ude00", "[1] \"x\"")) {
            assertSame(same, TestOwners.reported(same));
        }

        TestOwners owners = new TestOwners();
        owners.afterTest(test("lone\ud83dx", "p.LowerTest", "p.Base$Cases"), result(ResultType.SUCCESS));
        owners.afterTest(test("lone?x", "p.LowerTest", "p.Base$Cases"), result(ResultType.SUCCESS));
        assertEquals(List.of("p.LowerTest>p.Base$Cases lone?x executed=2"), lines(owners));
    }

    @Test
    void refusesMembersOutOfOrder() {
        CanonicalWriter json = new CanonicalWriter(new StringBuilder());
        assertThrows(IllegalStateException.class, () -> json.object(() -> {
            json.member("b").number(1);
            json.member("a").number(1);
        }));
    }
}
