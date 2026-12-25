package com.triumphinteractive.testgate.core.coverage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Reads the JUnit XML reports ({@code TEST-*.xml}) of one test task. */
public final class JunitXmlReports {

    /**
     * {@code Object.toString()} of a class in a package, or of an array, at the end of a word. With fewer than
     * five digits it can be a label, such as {@code lib.core@12}. On HotSpot, which uses 31 random bits, one object in
     * 32768 has such a hash code.
     */
    private static final Pattern IDENTITY = Pattern.compile("((?:[\\w$]+\\.)+[\\w$]+|\\[+(?:[ZBCSIJFD]|L[\\w$.]+;))"
            + "@[1-9a-f][0-9a-f]{4,7}(?=[\\s,\\])}]|$)");

    private JunitXmlReports() {
    }

    /**
     * The results of one name.
     *
     * @param executed results that were not skipped, failed ones included
     * @param skipped  skipped results without a failure
     * @param failed   those of {@code executed} with a failure or an error
     */
    public record Tally(int executed, int skipped, int failed) {

        public Tally plus(Tally other) {
            return new Tally(Math.addExact(executed, other.executed), Math.addExact(skipped, other.skipped),
                    Math.addExact(failed, other.failed));
        }
    }

    /**
     * What the reports have of one reported class.
     *
     * @param names         test name, with identity hash codes replaced, to its results
     * @param otherFailures failures and errors of a suite with the name of the class that no test case has
     */
    public record Reported(SortedMap<String, Tally> names, int otherFailures) {
    }

    /**
     * @param files         number of {@code TEST-*.xml} files
     * @param mergedRetries whether a test case stands for several attempts, as with {@code mergeReruns} of Gradle
     * @param classes       by reported class: the class of a test case, or else the name of its suite
     */
    public record Reports(int files, boolean mergedRetries, SortedMap<String, Reported> classes) {
    }

    /**
     * The results as the reports name them. Which test class ran them is another question, which {@link TestOwners}
     * answers.
     *
     * @throws IOException if the directory does not exist or a report cannot be parsed
     */
    public static Reports read(Path dir) throws IOException {
        List<Path> files;
        try (Stream<Path> entries = Files.list(dir)) {
            files = entries.filter(file -> {
                String name = file.getFileName().toString();
                return name.startsWith("TEST-") && name.endsWith(".xml");
            }).sorted().toList();
        }
        Handler handler = new Handler();
        for (Path file : files) {
            try (InputStream in = Files.newInputStream(file)) {
                SAXParserFactory factory = SAXParserFactory.newInstance();
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.newSAXParser().parse(new InputSource(in), handler.reset());
            } catch (SAXException | ParserConfigurationException e) {
                throw new IOException("Cannot read the test report " + file + ": " + e.getMessage(), e);
            }
        }
        SortedMap<String, Reported> classes = new TreeMap<>();
        handler.classes.forEach((reportedClass, counter) -> classes.put(reportedClass,
                new Reported(Collections.unmodifiableSortedMap(counter.names), counter.otherFailures)));
        return new Reports(files.size(), handler.mergedRetries, Collections.unmodifiableSortedMap(classes));
    }

    /**
     * Replaces identity hash codes, which differ in every run. Everything else can tell two tests apart. That includes
     * the index of an invocation: only appended rows are accepted as an addition, and they do not move the others.
     */
    static String normalize(String testName) {
        return IDENTITY.matcher(testName).replaceAll("$1#");
    }

    private static final class Counter {
        private final SortedMap<String, Tally> names = new TreeMap<>();
        private int otherFailures;
    }

    private static final class Suite {
        private final String name;
        private final int reportedFailures;
        private int failures;

        Suite(String name, int reportedFailures) {
            this.name = name;
            this.reportedFailures = reportedFailures;
        }
    }

    private static final class Handler extends DefaultHandler {

        /** By reported class. */
        private final SortedMap<String, Counter> classes = new TreeMap<>();
        private final Deque<String> path = new ArrayDeque<>();
        private final Deque<Suite> suites = new ArrayDeque<>();
        private boolean mergedRetries;
        private Counter testClass;
        private String testName;
        private boolean failed;
        private boolean skipped;

        Handler reset() {
            path.clear();
            suites.clear();
            testClass = null;
            return this;
        }

        @Override
        public void startElement(String uri, String localName, String element, Attributes attributes)
                throws SAXException {
            String parent = path.peek();
            path.push(element);
            if (parent == null && !element.equals("testsuite") && !element.equals("testsuites")) {
                throw new SAXException("unexpected document element <" + element + ">");
            }
            switch (element) {
                case "testsuite" -> suites.push(new Suite(attributes.getValue("name"),
                        number(attributes, "failures") + number(attributes, "errors")));
                case "testcase" -> {
                    if (suites.isEmpty()) {
                        throw new SAXException("<testcase> outside of <testsuite>");
                    }
                    String name = attributes.getValue("name");
                    if (name == null) {
                        throw new SAXException("<testcase> without a name");
                    }
                    String className = attributes.getValue("classname");
                    testClass = counter(className == null ? suites.peek().name : className);
                    testName = normalize(name);
                    failed = false;
                    skipped = false;
                }
                case "failure", "error" -> {
                    if ("testcase".equals(parent)) {
                        failed = true;
                    } else if ("testsuite".equals(parent)) {
                        counter(suites.peek().name).otherFailures++;
                        suites.peek().failures++;
                    }
                }
                case "flakyFailure", "flakyError", "rerunFailure", "rerunError" -> mergedRetries = true;
                case "skipped" -> skipped |= "testcase".equals(parent);
                default -> {
                    // Properties and output do not matter.
                }
            }
        }

        @Override
        public void endElement(String uri, String localName, String element) throws SAXException {
            path.pop();
            if (element.equals("testcase")) {
                if (failed) {
                    suites.peek().failures++;
                }
                // A failed test ran, also if the report calls it skipped as well.
                testClass.names.merge(testName, failed ? new Tally(1, 0, 1) : skipped ? new Tally(0, 1, 0)
                        : new Tally(1, 0, 0), Tally::plus);
            } else if (element.equals("testsuite")) {
                Suite suite = suites.pop();
                int missing = suite.reportedFailures - suite.failures;
                if (missing > 0) {
                    counter(suite.name).otherFailures += missing;
                }
                if (!suites.isEmpty()) {
                    suites.peek().failures += Math.max(suite.failures, suite.reportedFailures);
                }
            }
        }

        @Override
        public void error(SAXParseException e) throws SAXException {
            throw e;
        }

        private Counter counter(String className) throws SAXException {
            if (className == null || className.isBlank()) {
                throw new SAXException("a result without a class name");
            }
            return classes.computeIfAbsent(className, key -> new Counter());
        }

        private static int number(Attributes attributes, String name) throws SAXException {
            String value = attributes.getValue(name);
            try {
                return value == null || value.isEmpty() ? 0 : Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new SAXException("the attribute " + name + " is not a number");
            }
        }
    }
}
