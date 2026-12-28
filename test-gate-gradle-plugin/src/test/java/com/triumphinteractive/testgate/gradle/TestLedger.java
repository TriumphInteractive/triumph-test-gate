package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The file with all results of one test task (section 9 of the contract, test owners), as a test reads it. A test
 * writes down every row that it expects, for all classes of the task, so a result that the file leaves out is seen.
 */
final class TestLedger {

    private final Set<String> rows = new TreeSet<>();
    private final Map<String, int[]> expectedCases = new TreeMap<>();
    private final Path reports;

    /**
     * @param base    directory of the project of the task below that of the build, empty or with a slash at the end
     * @param oldForm whether Gradle writes reports as 9.0.0 does
     */
    private TestLedger(TestProject project, String base, String task, boolean oldForm) {
        String executions = base + "build/test-gate/executions/" + task;
        reports = project.directory.resolve(base + "build/test-gate/reports/" + task);
        String path = (base.isEmpty() ? "" : ":" + base.replace("/", "")) + ":" + task;
        Map<String, Object> document = project.json(executions + ".owners.json");
        assertEquals(Set.of("schemaVersion", "task", "run", "results", "testJvms"), document.keySet());
        assertEquals(3, ((Number) document.get("schemaVersion")).intValue());
        assertEquals(path, document.get("task"));
        assertEquals(project.read(executions + ".txt"), document.get("run"));
        for (Object element : (List<?>) document.get("results")) {
            Map<?, ?> entry = (Map<?, ?>) element;
            assertEquals(Set.of("classes", "method", "executed", "skipped", "failed", "childless"), entry.keySet());
            entry(entry, "Gradle Test Run " + path, oldForm);
        }
    }

    private void entry(Map<?, ?> entry, String testRun, boolean oldForm) {
        List<String> classes = ((List<?>) entry.get("classes")).stream().map(String.class::cast).toList();
        String last = classes.isEmpty() ? "" : classes.get(classes.size() - 1);
        String chain = String.join(" > ", classes) + " | ";
        Map<String, int[]> tests = new TreeMap<>();
        List<String> kinds = List.of("executed", "skipped", "failed");
        for (int kind = 0; kind < 3; kind++) {
            for (Map.Entry<?, ?> test : ((Map<?, ?>) entry.get(kinds.get(kind))).entrySet()) {
                int count = ((Number) test.getValue()).intValue();
                assertTrue(count > 0, chain + test);
                tests.computeIfAbsent((String) test.getKey(), key -> new int[3])[kind] = count;
            }
        }
        tests.forEach((name, counts) -> {
            add(chain + name + " " + text(counts));
            expect(last + " | " + name, counts);
        });
        for (Object element : (List<?>) entry.get("childless")) {
            Map<?, ?> row = (Map<?, ?>) element;
            assertEquals(Set.of("name", "descriptor", "executed", "skipped", "failed"), row.keySet());
            int[] counts = kinds.stream().mapToInt(kind -> ((Number) row.get(kind)).intValue()).toArray();
            add(chain + "childless " + row.get("name") + " (" + row.get("descriptor") + ") " + text(counts));
            boolean isClass = row.get("descriptor").equals(last);
            if (!oldForm) {
                String before = classes.size() > 1 ? classes.get(classes.size() - 2) : testRun;
                expect((isClass ? before : last) + " | " + row.get("name"), counts);
            } else if (!isClass && counts[1] > 0) {
                expect(last + " | " + row.get("descriptor"), new int[] {0, counts[1], 0});
            }
        }
    }

    private void add(String row) {
        assertTrue(rows.add(row), "twice: " + row);
    }

    private void expect(String testCase, int[] counts) {
        int[] sum = expectedCases.computeIfAbsent(testCase, key -> new int[3]);
        for (int kind = 0; kind < 3; kind++) {
            sum[kind] += counts[kind];
        }
    }

    private static String text(int[] counts) {
        return counts[0] + "/" + counts[1] + "/" + counts[2];
    }

    /** All rows of the task {@code :test} as {@code outer > inner | name executed/skipped/failed}. */
    static Set<String> rows(TestProject project) {
        return rows(project, "", "test", false);
    }

    /**
     * All rows, after the comparison with all test cases of the reports that the engine gets: rule 3 of the engine, for
     * every class and in both directions.
     */
    static Set<String> rows(TestProject project, String base, String task, boolean oldForm) {
        TestLedger ledger = new TestLedger(project, base, task, oldForm);
        assertEquals(text(ledger.expectedCases), text(ledger.testCases()), "the file and the reports of " + task);
        return ledger.rows;
    }

    private Map<String, int[]> testCases() {
        Map<String, int[]> result = new TreeMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(reports, "TEST-*.xml")) {
            for (Path report : files) {
                NodeList cases = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.toFile())
                        .getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    Element testCase = (Element) cases.item(i);
                    int[] counts = result.computeIfAbsent(testCase.getAttribute("classname") + " | "
                            + testCase.getAttribute("name"), key -> new int[3]);
                    boolean failed = testCase.getElementsByTagName("failure").getLength() > 0
                            || testCase.getElementsByTagName("error").getLength() > 0;
                    boolean skipped = !failed && testCase.getElementsByTagName("skipped").getLength() > 0;
                    counts[skipped ? 1 : 0]++;
                    counts[2] += failed ? 1 : 0;
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return result;
    }

    private static Map<String, String> text(Map<String, int[]> counts) {
        Map<String, String> result = new TreeMap<>();
        counts.forEach((name, numbers) -> result.put(name, text(numbers)));
        return result;
    }
}
