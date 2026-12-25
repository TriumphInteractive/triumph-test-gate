package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathRoots;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
}
