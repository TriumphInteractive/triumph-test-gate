package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.Reason;
import java.util.List;
import org.junit.jupiter.api.Test;

class SummaryTest {

    @Test
    void shareIsRoundedToTheNearestTenth() {
        assertEquals("1 of 3 test classes (33.3%)", Summary.share(1, 3));
        assertEquals("2 of 3 test classes (66.7%)", Summary.share(2, 3));
        assertEquals("1 of 8 test classes (12.5%)", Summary.share(1, 8));
        assertEquals("1 of 16 test classes (6.3%)", Summary.share(1, 16));
        assertEquals("0 of 0 test classes (0.0%)", Summary.share(0, 0));
    }

    @Test
    void somethingNeverLooksLikeNothingNorLessThanAllLikeAll() {
        assertEquals("1 of 3000 test classes (0.1%)", Summary.share(1, 3000));
        assertEquals("2999 of 3000 test classes (99.9%)", Summary.share(2999, 3000));
        assertEquals("0 of 3000 test classes (0.0%)", Summary.share(0, 3000));
        assertEquals("3000 of 3000 test classes (100.0%)", Summary.share(3000, 3000));
    }

    @Test
    void oneIsSingular() {
        assertEquals("1 of 1 test class (100.0%)", Summary.share(1, 1));
        assertEquals("0 of 1 test class (0.0%)", Summary.share(0, 1));
        assertEquals("1 test class", Summary.number(1, "test class"));
        assertEquals("0 test classes", Summary.number(0, "test class"));
        assertEquals("2 files", Summary.number(2, "file"));
        assertEquals("1 edge", Summary.number(1, "edge"));
    }

    private static Reason reason(String code, String subject, String message) {
        return new Reason(code, subject, message, List.of());
    }

    private static Reason view(String name, String after) {
        return reason("BOOT_VIEW_CHANGED", "class:" + name, name.replace('/', '.') + " depends on it." + after);
    }

    @Test
    void ruleOfAFileSaysMoreThanThatNothingIsKnownAboutIt() {
        Reason rule = reason("POLICY_PATH", "file:a.yml", "a.yml matches.");
        Reason other = reason("UNMAPPED_FILE", "file:b.txt", ImpactSelector.NOTHING_KNOWN + "b.txt.");
        // These say something that no rule says.
        Reason attributes = reason("UNMAPPED_FILE", "file:.gitattributes", ".gitattributes changed. It decides.");
        Reason ruleForAttributes = reason("POLICY_PATH", "file:.gitattributes", ".gitattributes matches.");
        assertEquals(List.of("POLICY_PATH: a.yml matches.", "POLICY_PATH: .gitattributes matches.",
                "UNMAPPED_FILE: " + ImpactSelector.NOTHING_KNOWN + "b.txt.",
                "UNMAPPED_FILE: .gitattributes changed. It decides."),
                Summary.lines(List.of(rule, ruleForAttributes,
                        reason("UNMAPPED_FILE", "file:a.yml", ImpactSelector.NOTHING_KNOWN + "a.yml."), other,
                        attributes)));
    }

    @Test
    void closuresAndNestedClassesAreOneLineWithTheirClass() {
        assertEquals(List.of("BOOT_VIEW_CHANGED: p.BootStrap depends on it. The same holds for 2 closures or nested "
                + "classes of p.BootStrap.", "BOOT_VIEW_CHANGED: p.BootStrapper depends on it.",
                "BOOT_VIEW_CHANGED: gsp_x$_run_closure1 depends on it. The same holds for 1 other closure or nested "
                + "class of gsp_x."),
                Summary.lines(List.of(view("p/BootStrap", ""), view("p/BootStrap$_closure1", ""),
                        view("p/BootStrap$_closure1$_closure2", ""), view("p/BootStrapper", ""),
                        view("gsp_x$_run_closure1", ""), view("gsp_x$_run_closure2", ""))));
        // Another file with another remedy is no repetition, and neither is another code.
        assertEquals(List.of("BOOT_VIEW_CHANGED: p.A depends on it. Git reports x.",
                "BOOT_VIEW_CHANGED: p.A$B depends on it.", "BOOT_METHOD_CHANGED: p.A$B.run() changed.",
                "BOOT_METHOD_CHANGED: p.A$C.run() changed."),
                Summary.lines(List.of(view("p/A", " Git reports x."), view("p/A$B", ""),
                        reason("BOOT_METHOD_CHANGED", "class:p/A$B", "p.A$B.run() changed."),
                        reason("BOOT_METHOD_CHANGED", "class:p/A$C", "p.A$C.run() changed."))));
    }
}
