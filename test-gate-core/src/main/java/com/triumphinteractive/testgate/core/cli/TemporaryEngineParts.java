package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.receipt.TestReports;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * TEMPORARY: replaced by {@code CoverageMerger}, {@code CoverageJson},
 * {@code JunitXmlReports}, and {@code TestSourceVerifiers} at integration. Until then it cannot merge shards, and rejects every edit of an existing test.
 */
final class TemporaryEngineParts implements EngineParts {

    @Override
    public CoverageBaseline mergeCoverage(DependencyGraph head, Path shards, SortedMap<String, Path> junitXml,
            SortedMap<String, String> toolchain) {
        throw new UnsupportedOperationException("The coverage merger is not integrated yet");
    }

    @Override
    public Optional<TestSourceVerifier> verifier(String path) {
        return Optional.empty();
    }

    @Override
    public CoverageBaseline readCoverage(Path file) throws IOException {
        StrictObject in = new StrictObject(CanonicalJson.readFile(file), "coverage");
        in.schemaVersion(CoverageBaseline.SCHEMA_VERSION);
        CoverageBaseline coverage = new CoverageBaseline(in.string("commitSha"), in.stringMap("toolchain"),
                in.setMap("bootMethods"), in.set("initialized"), in.setMap("testCoverage"), in.set("contextTests"),
                in.map("inventory", (value, task) -> {
                    SortedMap<String, TestCounts> tests = new TreeMap<>();
                    CanonicalJson.object(value, task).forEach((test, counts) -> tests.put(test, counts(counts, test)));
                    return tests;
                }));
        in.end();
        return coverage;
    }

    @Override
    public void writeCoverage(Path file, CoverageBaseline coverage) throws IOException {
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", CoverageBaseline.SCHEMA_VERSION);
        json.put("commitSha", coverage.commitSha());
        json.put("toolchain", coverage.toolchain());
        json.put("bootMethods", coverage.bootMethods());
        json.put("initialized", coverage.initialized());
        json.put("testCoverage", coverage.testCoverage());
        json.put("contextTests", coverage.contextTests());
        Map<String, Object> inventory = new TreeMap<>();
        coverage.inventory().forEach((task, tests) -> {
            Map<String, Object> items = new TreeMap<>();
            tests.forEach((test, counts) -> items.put(test, Map.of("tests", counts.tests(), "skipped",
                    counts.skipped(), "failed", counts.failed(), "methods", counts.methods())));
            inventory.put(task, items);
        });
        json.put("inventory", inventory);
        CanonicalJson.writeFile(file, json);
    }

    @Override
    public TestReports readReports(Path dir) throws IOException {
        SortedMap<String, TestCounts> result = new TreeMap<>();
        TreeSet<String> failed = new TreeSet<>();
        List<Path> files = new ArrayList<>();
        try (var list = Files.list(dir)) {
            list.filter(file -> file.getFileName().toString().endsWith(".xml")).sorted().forEach(files::add);
        }
        for (Path file : files) {
            NodeList cases = document(file).getElementsByTagName("testcase");
            for (int i = 0; i < cases.getLength(); i++) {
                Element item = (Element) cases.item(i);
                String name = item.getAttribute("classname").replaceAll("\\$.*", "");
                boolean skipped = item.getElementsByTagName("skipped").getLength() > 0;
                boolean bad = item.getElementsByTagName("failure").getLength() > 0
                        || item.getElementsByTagName("error").getLength() > 0;
                TestCounts old = result.getOrDefault(name, new TestCounts(0, 0, 0, new TreeMap<>()));
                SortedMap<String, Integer> methods = new TreeMap<>(old.methods());
                methods.merge(item.getAttribute("name").replaceAll("@[0-9a-f]+|\\d+", "#"), 1, Integer::sum);
                result.put(name, new TestCounts(old.tests() + 1, old.skipped() + (skipped ? 1 : 0),
                        old.failed() + (bad ? 1 : 0), methods));
                if (bad) {
                    failed.add(name);
                }
            }
        }
        return new TestReports(result, failed);
    }

    private static Element document(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(in).getDocumentElement();
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Cannot parse " + file + ": " + e.getMessage(), e);
        }
    }

    private static TestCounts counts(Object value, String name) {
        StrictObject in = new StrictObject(value, name);
        TestCounts counts = new TestCounts(in.integer("tests"), in.integer("skipped"), in.integer("failed"),
                in.map("methods", (count, method) -> (int) CanonicalJson.number(count, method)));
        in.end();
        return counts;
    }
}
