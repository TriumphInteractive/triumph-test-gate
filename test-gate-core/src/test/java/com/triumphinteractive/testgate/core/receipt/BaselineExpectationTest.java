package com.triumphinteractive.testgate.core.receipt;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.receipt.BaselineExpectation.Expected;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** UpperTest, LowerTest and OnlyTest inherit {@code p.Base$Cases}; NewTest does too, and the baseline does not know it. */
class BaselineExpectationTest {

    private static final String NESTED = "p.Base$Cases";

    private final GraphFixture graph = new GraphFixture().put("p/Base$Cases", "src/test/java/p/Base.java", true);
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
    private final SortedMap<String, SortedSet<String>> ran = new TreeMap<>();

    BaselineExpectationTest() {
        for (String test : List.of("p.UpperTest", "p.LowerTest", "p.OnlyTest", "p.NewTest", "p.PlainTest")) {
            graph.test(":test", test.replace('.', '/'));
            if (!test.equals("p.PlainTest")) {
                graph.edge(NodeIds.testNode(test), NodeIds.classNode("p/Base$Cases"), "test");
            }
        }
        ran.put(":test", set("p.UpperTest", "p.LowerTest", "p.OnlyTest", "p.PlainTest"));
        ran.put(":other", set());
        inventory.put(":test", new TreeMap<>());
        inventory.put(":other", new TreeMap<>());
    }

    /**
     * @param names reported class and name, separated by a blank, with {@code ~} before a skipped one and a count after
     *              {@code *}: {@code p.ATest one()}, {@code ~p.Base$Cases off()*3}
     */
    private static TestCounts counts(String... names) {
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>();
        SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>();
        int tests = 0;
        int skipped = 0;
        for (String entry : names) {
            boolean skip = entry.startsWith("~");
            String[] parts = entry.substring(skip ? 1 : 0).split("[ *]");
            int count = parts.length > 2 ? Integer.parseInt(parts[2]) : 1;
            (skip ? skippedMethods : methods).computeIfAbsent(parts[0], key -> new TreeMap<>()).put(parts[1], count);
            tests += count;
            skipped += skip ? count : 0;
        }
        return new TestCounts(tests, skipped, 0, methods, skippedMethods);
    }

    private void record(String test, String... names) {
        inventory.get(":test").put(test, counts(names));
    }

    private Expected expected(String test, TestCounts now) {
        return new BaselineExpectation(inventory, new ReportOwners(graph.data(null), ran))
                .of(":test", List.of(":test"), test, now);
    }

    private void recordThree(String... nested) {
        String[] withOwn = new String[nested.length + 1];
        System.arraycopy(nested, 0, withOwn, 1, nested.length);
        withOwn[0] = "p.UpperTest one()";
        record("p.UpperTest", withOwn);
        withOwn[0] = "p.LowerTest one()";
        record("p.LowerTest", withOwn);
        record("p.OnlyTest", nested);
    }

    @Test
    void classOfItsOwnIsExpectedAsRecorded() {
        TestCounts recorded = counts("p.PlainTest one()", "p.PlainTest$Inner two()*2", "~p.PlainTest$Inner off()");
        inventory.get(":test").put("p.PlainTest", recorded);
        Expected expected = expected("p.PlainTest", counts("p.PlainTest one()"));
        assertEquals(recorded, expected.counts());
        assertEquals(set(), expected.scaled());
        assertNull(expected("p.OtherTest", counts("p.OtherTest one()")));
        assertNull(expected("p.OtherTest", counts("p.OtherTest$Inner one()")));
    }

    @Test
    void sameClassesAreExpectedToShowTheSameSum() {
        recordThree(NESTED + " inherited()*3");
        assertEquals(counts("p.UpperTest one()", NESTED + " inherited()*3"),
                expected("p.UpperTest", counts(NESTED + " inherited()*3")).counts());
        assertEquals(counts(NESTED + " inherited()*3"), expected("p.OnlyTest", counts()).counts());
    }

    @Test
    void classThatIsGoneTakesItsShare() {
        recordThree(NESTED + " inherited()*3", NESTED + " twice()*6", "~" + NESTED + " off()*3");
        ran.put(":test", set("p.UpperTest", "p.OnlyTest"));
        Expected expected = expected("p.UpperTest", counts(NESTED + " inherited()*2"));
        // Fewer skips are no loss, so the most that may be skipped stays what it was.
        assertEquals(new TestCounts(9, 2, 0, counts("p.UpperTest one()", NESTED + " inherited()*2",
                NESTED + " twice()*4").methods(), counts("~" + NESTED + " off()*3").skippedMethods()),
                expected.counts());
        assertEquals(set(NESTED), expected.scaled());
        assertEquals(set(), expected.inexact());

        // The class itself, if it still exists and does not run the nested class any more, should show its share.
        Expected gone = expected("p.LowerTest", counts("p.LowerTest one()"));
        assertEquals(Map.of("inherited()", 1, "twice()", 2), gone.counts().methods().get(NESTED));
        assertEquals(5, gone.counts().tests());
    }

    @Test
    void newClassHasTheExpectationOfTheOthersAndAddsNothing() {
        recordThree(NESTED + " inherited()*3", "~" + NESTED + " off()*3", "~" + NESTED + " sometimes()",
                NESTED + " sometimes()*2");
        ran.get(":test").add("p.NewTest");
        Expected expected = expected("p.NewTest", counts(NESTED + " inherited()*4"));
        assertEquals(Map.of("inherited()", 3, "sometimes()", 2), expected.counts().methods().get(NESTED));
        // A test that never ran for any class may be skipped by the new class too. Another skip is one of an old class.
        assertEquals(Map.of("off()", 4, "sometimes()", 1), expected.counts().skippedMethods().get(NESTED));
        assertEquals(set(), expected.scaled());
        assertEquals(expected.counts().methods().get(NESTED),
                expected("p.UpperTest", counts()).counts().methods().get(NESTED));
    }

    @Test
    void unevenSumIsRoundedDownAndSaysSo() {
        // UpperTest ran one row and LowerTest another one.
        record("p.UpperTest", NESTED + " rowA()", NESTED + " rowB()", NESTED + " both()*2");
        record("p.LowerTest", NESTED + " rowA()", NESTED + " rowB()", NESTED + " both()*2");
        ran.put(":test", set("p.UpperTest"));
        Expected expected = expected("p.UpperTest", counts(NESTED + " rowA()"));
        assertEquals(Map.of("rowA()", 0, "rowB()", 0, "both()", 1), expected.counts().methods().get(NESTED));
        assertEquals(set(NESTED), expected.inexact());
    }

    @Test
    void baselineOfAnEarlierVersionCountedTheNestedClassForItsTopLevelClass() {
        graph.test(":test", "p/Base");
        graph.edge(NodeIds.testNode("p.Base"), NodeIds.classNode("p/Base$Cases"), "test");
        record("p.Base", "p.Base base()", NESTED + " inherited()*2");
        record("p.UpperTest", "p.UpperTest base()");
        ran.put(":test", set("p.Base", "p.UpperTest"));
        assertEquals(counts("p.UpperTest base()", NESTED + " inherited()*2"),
                expected("p.UpperTest", counts("p.UpperTest base()", NESTED + " inherited()*2")).counts());
        assertEquals(counts("p.Base base()", NESTED + " inherited()*2"),
                expected("p.Base", counts("p.Base base()", NESTED + " inherited()*2")).counts());
    }

    @Test
    void classThatMovedToAnotherTaskIsComparedWithItsShare() {
        recordThree(NESTED + " inherited()*3");
        ran.put(":test", set("p.UpperTest", "p.OnlyTest"));
        ran.put(":other", set("p.LowerTest"));
        graph.tests.put(":other", set("p.LowerTest"));
        Expected moved = new BaselineExpectation(inventory, new ReportOwners(graph.data(null), ran))
                .of(":test", List.of(":other"), "p.LowerTest", counts("p.LowerTest one()", NESTED + " inherited()"));
        assertEquals(counts("p.LowerTest one()", NESTED + " inherited()"), moved.counts());
    }
}
