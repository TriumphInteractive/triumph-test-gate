package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathRoots;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

class TaggedTestsTest {

    private EngineProject project;

    @BeforeEach
    void record(@TempDir Path temp) throws Exception {
        project = new EngineProject(temp.toRealPath());
        project.discovery.put("excludeTags", "[slow]");
        project.createWithBaseline();
    }

    private TestExecutionSummary run(boolean slow, String... directories) throws Exception {
        var roots = new LinkedHashSet<Path>();
        List<URL> urls = new ArrayList<>(List.of(project.root.resolve("build/classes/main").toUri().toURL()));
        for (String directory : directories) {
            Path root = project.root.resolve("build/classes/" + directory);
            roots.add(root);
            urls.add(root.toUri().toURL());
        }
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), previous)) {
            thread.setContextClassLoader(loader);
            var listener = new SummaryGeneratingListener();
            LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                    .selectors(selectClasspathRoots(roots))
                    .filters(slow ? TagFilter.includeTags("slow") : TagFilter.excludeTags("slow")).build(), listener);
            return listener.getSummary();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test
    void newTestInInheritedNestedContainerMustRun() throws Exception {
        String base = """
                package p;
                import org.junit.jupiter.api.*;
                abstract class Base {
                    @Nested class Cases {
                        @Test @Tag("slow") void old() {}
                        // additional
                    }
                }
                """;
        String path = "src/test/java/p/Base.java";
        project.repo.write(path, base);
        project.repo.write(EngineProject.UPPER_TEST, "package p; class UpperTest extends Base {}");
        project.repo.commit();
        project.graph();
        assertEquals(1, run(false, "test").getTestsFoundCount());
        project.shard("Adder");
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));
        project.excluded.add("p.Base$Cases");
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"), EngineProject.codes(project.plan()));
        project.excluded.clear();

        project.repo.write(path, base.replace("// additional", "@Test void fast() { throw new AssertionError(); }"));
        project.graph();
        TestExecutionSummary full = run(false, "test");
        assertEquals(2, full.getTestsFoundCount());
        assertEquals(1, full.getTestsFailedCount());
        assertEquals("fast()", full.getFailures().getFirst().getTestIdentifier().getDisplayName());
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.UpperTest")), plan.get("selectedTests"));
        project.clearResults();
        project.expectRefusedReceipt("TEST_NOT_EXECUTED: p.UpperTest");
        project.report("UpperTest", "!fast()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void movedTestMustRunSomewhereEvenWhenTheDestinationUsedToExcludeIt(boolean moveSource) throws Exception {
        project.secondTask = ":integrationTest";
        project.splitByTag = true;
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/SlowTest.java", """
                package p;
                @org.junit.jupiter.api.Tag("slow")
                class SlowTest { @org.junit.jupiter.api.Test void two() { new Upper().of("x"); } }
                """);
        project.repo.commit();
        project.graph();
        assertEquals(2, run(false, "test").getTestsSucceededCount());
        assertEquals(1, run(true, "test", "it").getTestsSucceededCount());
        var second = new TreeMap<>(project.json("build/shards/worker-1-1.json"));
        second.put("task", project.secondTask);
        second.put("tests", Map.of("p.SlowTest", List.of("p/Upper")));
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-2-1.json"), second);
        project.reportSecond("SlowTest", "two()");
        project.repo.write("build/itrecorded", "recording\n");
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
        assertEquals("SCOPED", project.plan().get("decision"));
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());

        String destination = EngineProject.SECOND_SOURCES + "/p/UpperTest.java";
        if (moveSource) {
            project.repo.git("mv", EngineProject.UPPER_TEST, destination);
            project.repo.commit();
            project.graph();
        } else {
            Files.move(project.root.resolve("build/classes/test/p/UpperTest.class"),
                    project.root.resolve("build/classes/it/p/UpperTest.class"));
            project.expect(0, "graph", project.graphRequest());
        }
        // The full run is green but neither task runs UpperTest.
        assertEquals(1, run(false, "test").getTestsSucceededCount());
        assertEquals(1, run(true, "test", "it").getTestsSucceededCount());
        var plan = project.plan();
        assertEquals("FULL", plan.get("decision"), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("SlowTest", "two()");
        project.expectRefusedReceipt("FEWER_TESTS: p.UpperTest");
        assertTrue(EngineProject.codes(plan).contains("TEST_DISCOVERY_CHANGED"), plan.toString());
        project.reportSecond("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());

        project.repo.delete(moveSource ? destination : EngineProject.UPPER_TEST);
        project.graph();
        assertEquals("FULL", project.plan().get("decision"));
        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("SlowTest", "two()");
        project.expect(0, "verify", project.verifyRequest());
    }
}
