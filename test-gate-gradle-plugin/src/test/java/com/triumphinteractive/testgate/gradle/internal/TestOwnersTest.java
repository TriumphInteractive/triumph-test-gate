package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    private static List<String> lines(TestOwners owners) {
        List<String> lines = new ArrayList<>();
        for (Object entry : (List<?>) owners.document(":test", "run-1").get("owners")) {
            Map<?, ?> run = (Map<?, ?>) entry;
            lines.add(run.get("testClass") + " " + run.get("reportedClass") + " " + run.get("name") + " "
                    + run.get("executed") + "/" + run.get("skipped") + "/" + run.get("failed"));
        }
        return lines;
    }

    @Test
    void hasAllResultsOfTheClassesThatAReportNamesForAnotherTestClass() {
        TestOwners owners = new TestOwners();
        owners.afterTest(test("own()", "p.LowerTest"), result(ResultType.SUCCESS));
        owners.afterTest(test("inner()", "p.LowerTest", "p.LowerTest$Inner"), result(ResultType.SUCCESS));
        owners.afterTest(test("deep()", "p.LowerTest", "p.LowerTest$Inner", "p.LowerTest$Inner$Deep"),
                result(ResultType.SUCCESS));
        // A class whose name only starts like that of the one that ran is another class.
        owners.afterTest(test("other()", "p.LowerTest", "p.LowerTestBase$Cases"), result(ResultType.SUCCESS));
        owners.afterTest(test("a()", "p.LowerTest", "p.Base$Cases"), result(ResultType.SUCCESS));
        owners.afterTest(test("a()", "p.UpperTest", "p.Base$Cases"), result(ResultType.FAILURE));
        owners.afterTest(test("b()", "p.UpperTest", "p.Base$Cases", "p.Base$Cases$Deep"), result(ResultType.SKIPPED));
        // A base class that is a test class itself: its own run of the nested class is in the file with the others.
        owners.afterTest(test("a()", "p.Base", "p.Base$Cases"), result(ResultType.SUCCESS));
        owners.afterTest(test("alone()", "p.Base"), result(ResultType.SUCCESS));
        // Without a class no report can name one. Without a class above it the test class is the reported class.
        owners.afterTest(test("free", "p.LowerTest", null), result(ResultType.SUCCESS));
        owners.afterTest(descriptor("alone()", "p.Alone", WORKER), result(ResultType.SUCCESS));

        assertEquals(List.of(
                "p.Base p.Base$Cases a() 1/0/0",
                "p.LowerTest p.Base$Cases a() 1/0/0",
                "p.LowerTest p.LowerTestBase$Cases other() 1/0/0",
                "p.UpperTest p.Base$Cases a() 1/0/1",
                "p.UpperTest p.Base$Cases$Deep b() 0/1/0"), lines(owners));
        assertEquals(List.of("owners", "run", "schemaVersion", "task"),
                List.copyOf(owners.document(":test", "run-1").keySet()));
    }

    @Test
    void countsTestsOfOneNameTogether() {
        TestOwners owners = new TestOwners();
        for (ResultType type : List.of(ResultType.SUCCESS, ResultType.FAILURE, ResultType.SKIPPED,
                ResultType.SUCCESS)) {
            owners.afterTest(test("same name", "p.LowerTest", "p.Base$Cases"), result(type));
        }
        assertEquals(List.of("p.LowerTest p.Base$Cases same name 3/1/1"), lines(owners));
    }

    @Test
    void writesWhatTheEngineCallsCanonical() throws Exception {
        TestOwners owners = new TestOwners();
        List<String> names = List.of("[1] \"x\"", "back\\slash", "line\nfeed\r\ttab", "\u007f\u0085", "\u00e4\u20ac",
                "\ud83d\ude00", "</testcase>", "");
        for (String name : names) {
            owners.afterTest(test(name, "p.B", "p.A$Cases"), result(ResultType.SUCCESS));
            owners.afterTest(test(name, "p.A$Test", "p.A$Cases"), result(ResultType.SUCCESS));
        }
        Path file = directory.resolve("owners/test.json");
        owners.write(file.toFile(), ":app:test", "run-1");

        String text = Files.readString(file);
        Map<String, Object> document = CanonicalJson.parseObject(text);
        assertEquals(CanonicalJson.write(document), text);
        assertEquals(CanonicalJson.write(owners.document(":app:test", "run-1")), text);
        assertEquals(":app:test", document.get("task"));
        assertEquals("run-1", document.get("run"));
        assertEquals(2 * names.size(), ((List<?>) document.get("owners")).size());
        // Sorted as strings of UTF-16 units, the order of the engine: test class, reported class, name.
        List<String> lines = lines(owners);
        assertEquals("p.A$Test", lines.get(0).substring(0, 8));
        assertEquals(names.stream().sorted().toList(),
                lines.subList(0, names.size()).stream().map(line -> line.substring("p.A$Test p.A$Cases ".length(),
                        line.length() - " 1/0/0".length())).toList());
        // Nothing but the file is left in the directory.
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }

        // A second write replaces the first one, and a listener without tests still has a document.
        new TestOwners().write(file.toFile(), ":test", "run-2");
        assertEquals("{\n  \"owners\": [],\n  \"run\": \"run-2\",\n  \"schemaVersion\": 1,\n  \"task\": \":test\"\n}\n",
                Files.readString(file));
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
                    owners.afterTest(test("t" + call % 5, testClass, "p.Base$Cases"),
                            result(call % 2 == 0 ? ResultType.SUCCESS : ResultType.SKIPPED));
                    if (call % 100 == 0) {
                        owners.document(":test", "run-1");
                    }
                }
            });
            worker.start();
            running.add(worker);
        }
        start.countDown();
        for (Thread worker : running) {
            worker.join();
        }

        List<String> lines = lines(owners);
        assertEquals(10, lines.size());
        int executed = 0;
        int skipped = 0;
        for (Object entry : (List<?>) owners.document(":test", "run-1").get("owners")) {
            executed += (Integer) ((Map<?, ?>) entry).get("executed");
            skipped += (Integer) ((Map<?, ?>) entry).get("skipped");
        }
        assertEquals(threads * calls / 2, executed);
        assertEquals(threads * calls / 2, skipped);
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
        assertEquals(List.of("p.LowerTest p.Base$Cases lone?x 2/0/0"), lines(owners));
    }

    @Test
    void aNestedClassLiesInItsOuterClass() {
        assertTrue(TestOwners.liesIn("p.A", "p.A"));
        assertTrue(TestOwners.liesIn("p.A$B$C", "p.A"));
        assertFalse(TestOwners.liesIn("p.AB$C", "p.A"));
        assertFalse(TestOwners.liesIn("p.A", "p.A$B"));
        assertFalse(TestOwners.liesIn("q.A$B", "p.A"));
    }
}
