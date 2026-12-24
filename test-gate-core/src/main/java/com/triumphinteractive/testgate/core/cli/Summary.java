package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import java.io.PrintStream;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;

/** What a person reads after planning. */
final class Summary {

    private static final int TOP_REASONS = 5;

    private Summary() {
    }

    static void print(Selection selection, int knownTests, PrintStream out) {
        String scoped = share(Commands.count(selection.wouldSelect()), knownTests);
        if (selection.decision() == Decision.SCOPED) {
            out.println("SCOPED: " + scoped);
            return;
        }
        List<Reason> reasons = selection.escalations();
        out.println("FULL: " + reasons.getFirst().message());
        reasons.stream().skip(1).limit(TOP_REASONS - 1).forEach(reason -> out.println("  also: " + reason.message()));
        if (reasons.size() > TOP_REASONS) {
            out.println("  and " + (reasons.size() - TOP_REASONS) + " more reasons in selection.json");
        }
        if (selection.naturalDecision() == Decision.SCOPED) {
            out.println("  The selector alone would have chosen " + scoped);
        }
    }

    /** Rounded up, so that a selection never looks smaller than it is. */
    static String share(int selected, int all) {
        long tenths = all == 0 ? 0 : (selected * 1000L + all - 1) / all;
        return selected + " of " + all + " test classes (" + tenths / 10 + "." + tenths % 10 + "%)";
    }

    static int known(SortedMap<String, SortedSet<String>> selected, SortedMap<String, SortedSet<String>> graph) {
        return Math.max(Commands.count(selected), Commands.count(graph));
    }
}
