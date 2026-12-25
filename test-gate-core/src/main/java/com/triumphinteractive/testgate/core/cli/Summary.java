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
        out.println("FULL: " + line(reasons.getFirst()));
        reasons.stream().skip(1).limit(TOP_REASONS - 1).forEach(reason -> out.println("  also: " + line(reason)));
        if (reasons.size() > TOP_REASONS) {
            out.println("  and " + number(reasons.size() - TOP_REASONS, "more reason") + " in selection.json");
        }
        if (selection.naturalDecision() == Decision.SCOPED) {
            out.println("  The selector alone would have chosen " + scoped);
        }
    }

    /** The code is what the documentation and {@code selection.json} list a reason under. */
    private static String line(Reason reason) {
        return reason.code() + ": " + reason.message();
    }

    /** To the nearest tenth of a percent. A selection never shows as 0.0%, and less than everything never as 100.0%. */
    static String share(int selected, int all) {
        long tenths = all == 0 ? 0 : (selected * 2000L + all) / (2L * all);
        if (selected > 0 && tenths == 0) {
            tenths = 1;
        } else if (selected < all && tenths == 1000) {
            tenths = 999;
        }
        return selected + " of " + number(all, "test class") + " (" + tenths / 10 + "." + tenths % 10 + "%)";
    }

    /** @param noun singular; its plural ends in {@code s}, or in {@code es} after an {@code s} */
    static String number(int count, String noun) {
        return count + " " + (count == 1 ? noun : noun + (noun.endsWith("s") ? "es" : "s"));
    }

    static int known(SortedMap<String, SortedSet<String>> selected, SortedMap<String, SortedSet<String>> graph) {
        return Math.max(Commands.count(selected), Commands.count(graph));
    }
}
