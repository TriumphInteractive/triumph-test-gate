package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.EngineProject.UPPER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChangedTestDeclarationsTest {

    @TempDir
    private Path temp;

    private void addSuiteEngines(RealRun run) {
        for (String library : System.getProperty("testgate.suiteEngines").split(File.pathSeparator)) {
            run.project.libraries.add(Path.of(library));
        }
    }

    @Test
    void deletingOnlySuiteRunningMemberWithNestedClassLosesItsRunner() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        addSuiteEngines(run);
        String suite = """
                package p;
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses({MemberTest.class})
                public class AllSuite { }
                """;
        run.write("src/test/java/p/MemberTest.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                public class MemberTest {
                    @Nested public class Details {
                        @Test public void inner() { new Upper().of("x"); }
                    }
                }
                """);
        run.write("src/test/java/p/AllSuite.java", suite);
        run.delete(UPPER_TEST);
        // Simulate `include '**/*Suite.class'` / `exclude '**/MemberTest.class'` where only AllSuite runs MemberTest.
        run.project.excluded.add("p.MemberTest");
        run.project.repo.commit();
        run.run();
        run.first = run.first.stream().filter(ran -> !ran.runner().equals("p.MemberTest")).toList();
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();

        run.delete("src/test/java/p/AllSuite.java");
        run.project.repo.commit();
        run.run();
        run.first = run.first.stream().filter(ran -> !ran.runner().equals("p.MemberTest")).toList();
        run.project.plan();
        run.writeResults();
        run.project.expect(2, "verify", run.project.verifyRequest());
        assertFalse(run.project.output.contains("removed 'inner()'"), run.project.output);
        run.fails("FEWER_TESTS: p.MemberTest$Details (run by p.AllSuite) lost its runner");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void removingSuiteMemberWithNestedClassFromSelectClasses(boolean appendOnly) throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        run.project.policy.put("enforceAppendOnlyTestEdits", appendOnly);
        addSuiteEngines(run);
        String suite = """
                package p;
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses({LowerTest.class, OtherTest.class})
                public class AllSuite { }
                """;
        run.write(LOWER_TEST, "package p;\npublic class LowerTest {\n"
                + "    @org.junit.jupiter.api.Test public void a() { new Upper().of(\"x\"); }\n}\n");
        run.write("src/test/java/p/OtherTest.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                public class OtherTest {
                    @Nested public class Details {
                        @Test public void inner() { new Upper().of("x"); }
                    }
                }
                """);
        run.write("src/test/java/p/AllSuite.java", suite);
        run.delete(UPPER_TEST);
        run.record();

        run.write("src/test/java/p/AllSuite.java", suite.replace(", OtherTest.class", ""));
        assertEquals("FULL", run.commitPlanAndRun().get("decision"));
        assertEquals(List.of("inner() by p.OtherTest"), RealRun.ran(run.first, "p.OtherTest$Details"));
        run.passes();
        run.delete("src/test/java/p/AllSuite.java");
        assertEquals("FULL", run.commitPlanAndRun().get("decision"));
        run.passes();
    }

    @Test
    void changingOnlyTheReturnTypeCanStopDiscoveryButDoesNotRemoveTheMethod() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Test;
                class LowerTest {
                    @Test void check() { new Upper().of("x"); }
                    @Test void other() { new Upper().of("y"); }
                }
                """;
        run.write(LOWER_TEST, source);
        run.record();
        for (String replacement : List.of("String check() { return new Upper().of(\"x\"); }", "int check() { return 1; }")) {
            run.write(LOWER_TEST, source.replace("void check() { new Upper().of(\"x\"); }", replacement));
            run.commitPlanAndRun();
            run.fails("FEWER_TESTS: p.LowerTest ran 'check()' 0 times in :test");
        }
    }

    @Test
    void migratingJUnit4TestsToJupiterWithParameters() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        addSuiteEngines(run);
        run.write(LOWER_TEST, """
                package p;
                public class LowerTest {
                    @org.junit.Test public void check() { new Upper().of("x"); }
                    @org.junit.Test public void injected() { new Upper().of("y"); }
                }
                """);
        run.record();

        run.write(LOWER_TEST, """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                public class LowerTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void check(int v) { new Upper().of("x"); }
                    @org.junit.jupiter.api.Test void injected(org.junit.jupiter.api.TestInfo info) { new Upper().of("y"); }
                }
                """);
        run.commitPlanAndRun();
        run.passes();
    }

    @Test
    void deletingJUnit4TestWithOverloadedHelper() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        addSuiteEngines(run);
        run.write(LOWER_TEST, """
                package p;
                public class LowerTest {
                    private int check;
                    @org.junit.Test public void keep() { check("x"); }
                    @org.junit.Test public void check() { check("y"); }
                    private void check(String s) { new Upper().of(s); }
                }
                """);
        run.record();

        run.write(LOWER_TEST, """
                package p;
                public class LowerTest {
                    private int check;
                    @org.junit.Test public void keep() { check("x"); }
                    private void check(String s) { new Upper().of(s); }
                }
                """);
        run.commitPlanAndRun();
        run.passes();
    }

    @Test
    void migratingJUnit4ParameterizedToJUnit5Parameterized() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        addSuiteEngines(run);
        run.write(LOWER_TEST, """
                package p;
                import java.util.List;
                import org.junit.Test;
                import org.junit.runner.RunWith;
                import org.junit.runners.Parameterized;
                @RunWith(Parameterized.class)
                public class LowerTest {
                    @Parameterized.Parameters(name = "{index}: value({0})") public static List<Object[]> data() {
                        return List.of(new Object[]{1}, new Object[]{2});
                    }
                    public LowerTest(int n) { }
                    @Test public void check() { new Upper().of("x"); }
                }
                """);
        run.record();

        run.write(LOWER_TEST, """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                public class LowerTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void check(int n) { new Upper().of("x"); }
                }
                """);
        run.commitPlanAndRun();
        run.passes();
    }

    @Test
    void makingAbstractWhileShrinkingParameterizedTableInNestedClass() throws Exception {
        RealRun run = new RealRun(temp, Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @Nested class Cases {
                        @ParameterizedTest @ValueSource(ints = {1, 2, 3}) void check(int v) { new Upper().of("x"); }
                    }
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
}
