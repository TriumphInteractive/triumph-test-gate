package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/** Writes the test owners of a task in the form of the contract, as the plugin does. */
public final class Ledger {

    private record Row(String name, String descriptor) {
    }

    private static final class Entry {
        private final Map<String, Map<String, Integer>> tests = new TreeMap<>(Map.of("executed", new TreeMap<>(),
                "skipped", new TreeMap<>(), "failed", new TreeMap<>()));
        private final Map<Row, int[]> childless = new TreeMap<>(Comparator.comparing(Row::name)
                .thenComparing(Row::descriptor));
    }

    private final SortedMap<List<String>, Entry> entries = new TreeMap<>((one, other) -> {
        for (int i = 0; i < Math.min(one.size(), other.size()); i++) {
            int order = one.get(i).compareTo(other.get(i));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(one.size(), other.size());
    });

    private int testJvms = 1;

    /** How many test JVMs the task started; one unless a test says so. */
    public Ledger testJvms(int number) {
        testJvms = number;
        return this;
    }

    private Entry entry(List<String> classes, String method) {
        List<String> keyParts = new ArrayList<>(classes);
        keyParts.add(method);
        return entries.computeIfAbsent(keyParts, key -> new Entry());
    }

    /** Results of tests with one name. {@code failed} ones are among the {@code executed} ones. */
    public Ledger tests(List<String> classes, String name, int executed, int skipped, int failed) {
        return tests(classes, name, JunitXmlReports.normalize(name), executed, skipped, failed);
    }

    public Ledger tests(List<String> classes, String name, String method, int executed, int skipped, int failed) {
        Entry entry = entry(classes, method);
        Map.of("executed", executed, "skipped", skipped, "failed", failed).forEach((kind, number) -> {
            if (number != 0) {
                entry.tests.get(kind).merge(name, number, Integer::sum);
            }
        });
        return this;
    }

    /** Results of a container that ended without a child: the class itself, if the descriptor is the last class. */
    public Ledger childless(List<String> classes, String name, String descriptor, int executed, int skipped,
            int failed) {
        int[] numbers = entry(classes, descriptor).childless.computeIfAbsent(new Row(name, descriptor), key -> new int[3]);
        numbers[0] += executed;
        numbers[1] += skipped;
        numbers[2] += failed;
        return this;
    }

    /**
     * Every result of reports, for the class that the report names and the classes that this one is nested in, unless
     * this ledger already has a chain that ends with it.
     */
    public Ledger addReports(JunitXmlReports.Reports reports) {
        Set<String> owned = new HashSet<>();
        entries.keySet().forEach(classes -> owned.add(classes.get(classes.size() - 2)));
        reports.classes().forEach((reportedClass, reported) -> {
            if (!owned.contains(reportedClass)) {
                List<String> classes = new ArrayList<>();
                for (int i = reportedClass.indexOf('$'); i > 0; i = reportedClass.indexOf('$', i + 1)) {
                    classes.add(reportedClass.substring(0, i));
                }
                classes.add(reportedClass);
                reported.names().forEach((name, tally) -> tests(classes, name, tally.executed(), tally.skipped(),
                        tally.failed()));
            }
        });
        return this;
    }

    public Map<String, Object> json(String task, String run) {
        List<Object> results = new ArrayList<>();
        entries.forEach((classes, entry) -> {
            List<Object> childless = new ArrayList<>();
            entry.childless.forEach((row, numbers) -> childless.add(new TreeMap<>(Map.of("name", row.name(),
                    "descriptor", row.descriptor(), "executed", numbers[0], "skipped", numbers[1], "failed",
                    numbers[2]))));
            Map<String, Object> json = new TreeMap<>(entry.tests);
            json.put("classes", classes.subList(0, classes.size() - 1));
            json.put("method", classes.getLast());
            json.put("childless", childless);
            results.add(json);
        });
        return new TreeMap<>(Map.of("schemaVersion", 3, "task", task, "run", run, "results", results, "testJvms",
                testJvms));
    }

    public void write(Path file, String task, String run) throws IOException {
        CanonicalJson.writeFile(file, json(task, run));
    }
}
