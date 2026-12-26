package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.EngineProject.UPPER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test results when a change to a test source coincides with a change to discovery. */
class ChangedTestDiscoveryTest {
    @TempDir
    private Path temp;

    private RealRun realRun(Tasks tasks) throws Exception {
        return new RealRun(temp, tasks);
    }

    private void addSuiteEngines(RealRun run) {
        for (String library : System.getProperty("testgate.suiteEngines").split(File.pathSeparator)) {
            run.project.libraries.add(Path.of(library));
        }
    }

    @Test
    void twoTaskParameterizedMethodDropsSecondTaskWhenTestFileEditedFails() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void charge(int n) { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.delete("src/test/java/p/AdderTest.java");
        run.project.secondTask = ":integrationTest";
        run.project.splitByTag = false;
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = run.project.launchTask(null, null, "test");
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();

        run.project.secondTask = null;
        run.write("build.gradle", "// accidentally dropped :integrationTest\n");
        run.write(UPPER_TEST, source.replace("new Upper().of(\"y\")", "new Upper().of(\"edited\")"));
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = null;
        Map<String, Object> plan = run.project.plan();
        assertEquals("FULL", plan.get("decision"));
        run.writeResults();

        run.fails("FEWER_TESTS: p.UpperTest ran 'charge(int)' 2 times in the other tasks, and 4 times in the baseline.");
    }

    @Test
    void modifiedTestFileStillOnDiskDroppedByRemovedTaskFails() throws Exception {
        RealRun run = realRun(Tasks.SOURCE_SETS);
        String itSource = RealRun.testClass("ItTest", null, RealRun.test("integration"));
        String itPath = EngineProject.SECOND_SOURCES + "/p/ItTest.java";
        run.write(itPath, itSource);
        run.record();

        run.write(itPath, itSource.replace("\"x\"", "\"updated\""));
        run.project.secondTask = null;
        run.write("build.gradle", "// accidentally removed :integrationTest\n");
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = null;
        Map<String, Object> plan = run.project.plan();
        assertEquals("FULL", plan.get("decision"));
        run.writeResults();

        run.fails("FEWER_TESTS: p.ItTest");
    }

    @Test
    void removingTestAnnotationFromOnlyTestWithAppendOnlyOffFails() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        run.project.policy.put("enforceAppendOnlyTestEdits", false);
        run.write(UPPER_TEST, RealRun.testClass("UpperTest", null, RealRun.test("one")));
        run.record();

        run.write(UPPER_TEST, "package p;\nclass UpperTest {\n    void one() { new Upper().of(\"x\"); }\n}\n");
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"));

        run.fails("FEWER_TESTS: p.UpperTest");
    }

    @Test
    void makingAbstractWhileShrinkingParameterizedTablePasses() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2, 3}) void check(int v) { new Upper().of("x"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.write(LOWER_TEST, "package p;\nclass LowerTest extends UpperTest { }\n");
        run.record();

        run.write(UPPER_TEST, source.replace("class UpperTest", "abstract class UpperTest")
                .replace("{1, 2, 3}", "{1, 2}"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void abstractBaseWithNestedExtendedByNestedSubclassInAnotherClassPasses() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Nested class Cases {
                        @Test void nested() { new Upper().of("y"); }
                    }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, source.replace("class UpperTest", "abstract class UpperTest"));
        run.write(LOWER_TEST, """
                package p;
                import org.junit.jupiter.api.Nested;
                class LowerTest {
                    @Nested class ViaNested extends UpperTest { }
                }
                """);
        run.commitPlanAndRun();
        assertEquals(List.of("nested() by p.LowerTest"), RealRun.ran(run.first, "p.UpperTest$Cases"));
        assertEquals(List.of("one() by p.LowerTest"), RealRun.ran(run.first, "p.LowerTest$ViaNested"));

        run.passes();
    }

    @Test
    void removingLibrarySuperclassWithInheritedTestPasses() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        run.project.library("contract", "q/Contract.java", "package q;\npublic abstract class Contract {\n"
                + "    @org.junit.jupiter.api.Test void fromLib() { }\n}\n");
        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                class UpperTest extends q.Contract {
                    @Test void own() { new Upper().of("x"); }
                }
                """);
        run.record();

        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void own() { new Upper().of("x"); }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void subclassShrinkingInheritedNestedFactoryItemsPass() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        run.write(RealRun.BASE, """
                package p;
                import java.util.List;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.DynamicTest;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.TestFactory;
                abstract class Base {
                    abstract List<String> items();
                    @Nested class Cases {
                        @TestFactory Stream<DynamicTest> checks() {
                            return items().stream().map(s -> DynamicTest.dynamicTest(s, () -> new Upper().of(s)));
                        }
                    }
                }
                """);
        run.write(LOWER_TEST, """
                package p;
                import java.util.List;
                class LowerTest extends Base {
                    @Override List<String> items() { return List.of("a", "b"); }
                }
                """);
        run.record();

        run.write(LOWER_TEST, """
                package p;
                import java.util.List;
                class LowerTest extends Base {
                    @Override List<String> items() { return List.of("a"); }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void removingMemberFromSuiteSelectClassesPasses() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        addSuiteEngines(run);
        String suite = """
                package p;
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses({LowerTest.class, OtherTest.class})
                public class AllSuite { }
                """;
        run.write(LOWER_TEST, "package p;\npublic class LowerTest {\n"
                + "    @org.junit.jupiter.api.Test public void a() { new Upper().of(\"x\"); }\n}\n");
        run.write("src/test/java/p/OtherTest.java", "package p;\npublic class OtherTest {\n"
                + "    @org.junit.jupiter.api.Test public void c() { new Upper().of(\"x\"); }\n}\n");
        run.write("src/test/java/p/AllSuite.java", suite);
        run.delete(UPPER_TEST);
        run.record();

        run.write("src/test/java/p/AllSuite.java", suite.replace(", OtherTest.class", ""));
        run.commitPlanAndRun();

        run.passes();
        assertTrue(run.project.output.contains("removed p.OtherTest from the member list of p.AllSuite"),
                run.project.output);
    }

    @Test
    void deletingParameterizedMethodsWithVariousParameterTypes() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import java.util.Map;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.Arguments;
                import org.junit.jupiter.params.provider.CsvSource;
                import org.junit.jupiter.params.provider.MethodSource;
                class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                    @ParameterizedTest @CsvSource({"1,a"}) void multi(int n, String s) { new Upper().of(s); }
                    @ParameterizedTest @MethodSource("arrs") void arr(String[] xs) { new Upper().of(xs[0]); }
                    @ParameterizedTest @MethodSource("primArrs") void primArr(int[] xs) { new Upper().of("" + xs[0]); }
                    @ParameterizedTest @MethodSource("entries") void nested(Map.Entry<String, Integer> e) { new Upper().of(e.getKey()); }
                    static Stream<Arguments> arrs() { return Stream.of(Arguments.of((Object) new String[]{"x"})); }
                    static Stream<Arguments> primArrs() { return Stream.of(Arguments.of((Object) new int[]{1})); }
                    static Stream<Map.Entry<String, Integer>> entries() { return Stream.of(Map.entry("x", 1)); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                }
                """);
        run.commitPlanAndRun();
        run.passes();
    }
}
