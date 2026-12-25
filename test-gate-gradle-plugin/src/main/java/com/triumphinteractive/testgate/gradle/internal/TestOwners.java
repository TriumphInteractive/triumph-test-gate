package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.gradle.api.tasks.testing.TestDescriptor;
import org.gradle.api.tasks.testing.TestListener;
import org.gradle.api.tasks.testing.TestResult;

/**
 * Notes which test class ran each result of a test task (section 9 of the contract, test owners). A test class that
 * inherits a {@code @Nested} class from a base class runs it, and the JUnit XML names the nested class as the base
 * class declares it: {@code p.Base$Cases}, in the name of the file, in the suite, and in every test case. The
 * descriptors that Gradle gives a listener still have the class that ran: {@code p.LowerTest > p.Base$Cases > a()}.
 *
 * <p>One instance belongs to one execution of one test task. It is made directly before the tests and written directly
 * after them, so nothing of it is part of the configuration cache, and a second execution starts empty. Gradle calls
 * a listener from the thread that dispatches the results of all test JVMs of the task. That is not part of its
 * contract, so every access is synchronized.
 */
final class TestOwners implements TestListener {

    private static final String HEX = "0123456789abcdef";

    /** Executed, skipped, and failed results of each test class, reported class, and name. */
    private final Map<Row, int[]> rows = new TreeMap<>();
    /** Reported classes with a result of a test class that they do not lie in. */
    private final Set<String> foreign = new HashSet<>();

    @Override
    public void beforeSuite(TestDescriptor suite) {
        // Only tests count: a report has a test case for each of them, and for nothing else.
    }

    @Override
    public void afterSuite(TestDescriptor suite, TestResult result) {
        // A container that fails before its tests comes as a test of its own, with the same parents.
    }

    @Override
    public void beforeTest(TestDescriptor test) {
        // Counted when it ends, with its result.
    }

    @Override
    public void afterTest(TestDescriptor test, TestResult result) {
        if (test.getClassName() == null) {
            // No report can name a class for it, so there is nothing to tell apart.
            return;
        }
        String reportedClass = reported(test.getClassName());
        String testClass = reportedClass;
        // The outermost class: a nested class in a nested class has two classes between itself and the one that ran.
        for (TestDescriptor parent = test.getParent(); parent != null; parent = parent.getParent()) {
            if (parent.getClassName() != null) {
                testClass = reported(parent.getClassName());
            }
        }
        // The name that the report has for the test case.
        String name = test.getDisplayName() == null ? test.getName() : test.getDisplayName();
        Row row = new Row(testClass, reportedClass, reported(name));
        synchronized (rows) {
            if (!liesIn(reportedClass, testClass)) {
                foreign.add(reportedClass);
            }
            int[] counts = rows.computeIfAbsent(row, key -> new int[3]);
            switch (result.getResultType()) {
                case SKIPPED -> counts[1]++;
                case FAILURE -> {
                    counts[0]++;
                    counts[2]++;
                }
                default -> counts[0]++;
            }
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

    /** Whether a report that names the one class leads to the other one by the name alone. */
    static boolean liesIn(String reportedClass, String testClass) {
        return reportedClass.equals(testClass) || reportedClass.startsWith(testClass + "$");
    }

    /**
     * The document: all results of every reported class that has a result of a test class that it does not lie in,
     * in the order of test class, reported class, and name.
     *
     * @param run the id that the execution marker of the task gets
     */
    Map<String, Object> document(String task, String run) {
        List<Object> list = new ArrayList<>();
        synchronized (rows) {
            rows.forEach((row, counts) -> {
                if (foreign.contains(row.reportedClass)) {
                    Map<String, Object> entry = new TreeMap<>();
                    entry.put("testClass", row.testClass);
                    entry.put("reportedClass", row.reportedClass);
                    entry.put("name", row.name);
                    entry.put("executed", counts[0]);
                    entry.put("skipped", counts[1]);
                    entry.put("failed", counts[2]);
                    list.add(entry);
                }
            });
        }
        Map<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("task", task);
        document.put("run", run);
        document.put("owners", list);
        return document;
    }

    /** Writes through a temporary file next to the target, so that a reader never sees a part of the document. */
    void write(File file, String task, String run) {
        Path target = file.toPath().toAbsolutePath();
        try {
            Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
            try {
                Files.write(temporary, canonical(document(task, run)).getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    /** Canonical JSON as the engine writes it: sorted keys, two spaces for a level, and a line feed at the end. */
    static String canonical(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, 0);
        return out.append('\n').toString();
    }

    private static void write(Object value, StringBuilder out, int depth) {
        if (value instanceof String string) {
            quote(string, out);
        } else if (value instanceof Integer number) {
            out.append(number.intValue());
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append('{');
            String separator = "";
            for (Map.Entry<?, ?> entry : new TreeMap<>(map).entrySet()) {
                out.append(separator);
                line(out, depth + 1);
                quote((String) entry.getKey(), out);
                out.append(": ");
                write(entry.getValue(), out, depth + 1);
                separator = ",";
            }
            line(out, depth);
            out.append('}');
        } else if (value instanceof Collection<?> items) {
            if (items.isEmpty()) {
                out.append("[]");
                return;
            }
            out.append('[');
            String separator = "";
            for (Object item : items) {
                out.append(separator);
                line(out, depth + 1);
                write(item, out, depth + 1);
                separator = ",";
            }
            line(out, depth);
            out.append(']');
        } else {
            throw new IllegalArgumentException("Not a value of this document: " + value);
        }
    }

    private static void line(StringBuilder out, int depth) {
        out.append('\n').append("  ".repeat(depth));
    }

    private static void quote(String string, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c == 0x7f || Character.isSurrogate(c)) {
                        out.append("\\u").append(HEX.charAt(c >> 12)).append(HEX.charAt((c >> 8) & 15))
                                .append(HEX.charAt((c >> 4) & 15)).append(HEX.charAt(c & 15));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /** A plain class and no record, as everything else that Gradle may want to store. */
    private static final class Row implements Comparable<Row> {

        private final String testClass;
        private final String reportedClass;
        private final String name;

        Row(String testClass, String reportedClass, String name) {
            this.testClass = testClass;
            this.reportedClass = reportedClass;
            this.name = name;
        }

        @Override
        public int compareTo(Row other) {
            int order = testClass.compareTo(other.testClass);
            if (order == 0) {
                order = reportedClass.compareTo(other.reportedClass);
            }
            return order == 0 ? name.compareTo(other.name) : order;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Row row && compareTo(row) == 0;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * testClass.hashCode() + reportedClass.hashCode()) + name.hashCode();
        }
    }
}
