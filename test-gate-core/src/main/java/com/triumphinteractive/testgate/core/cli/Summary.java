package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** What a person reads after planning. */
final class Summary {

    private static final int TOP_REASONS = 5;
    private static final int TOP_FILES = 5;
    private static final int LISTED_TESTS = 10;

    private Summary() {
    }

    /**
     * @param unrelated files of projects that no gated test task uses
     * @param plan      the file with the plan
     */
    static void print(Selection selection, SortedMap<String, SortedSet<String>> known, Predicate<String> unrelated,
            Path plan, Consumer<String> out) {
        String scoped = share(Commands.count(counted(selection.wouldSelect(), selection)),
                Commands.count(counted(known, selection)));
        if (selection.decision() == Decision.SCOPED) {
            out.accept("SCOPED: " + scoped);
            printTests(selection, known, plan, out);
        } else {
            List<String> reasons = lines(selection.escalations());
            out.accept("FULL: " + reasons.getFirst());
            reasons.stream().skip(1).limit(TOP_REASONS - 1).forEach(reason -> out.accept("  also: " + reason));
            if (reasons.size() > TOP_REASONS) {
                out.accept("  and " + number(reasons.size() - TOP_REASONS, "more reason") + " in selection.json");
            }
            if (selection.naturalDecision() == Decision.SCOPED) {
                out.accept("  The selector alone would have chosen " + scoped);
                printTests(selection, known, plan, out);
            }
        }
        List<String> elsewhere = selection.ignoredChanges().stream().filter(unrelated).toList();
        if (!elsewhere.isEmpty()) {
            out.accept("  " + number(elsewhere.size(), "changed file") + (elsewhere.size() == 1 ? " belongs" : " belong")
                    + " to no project that a gated test task uses: " + some(elsewhere));
        }
        List<String> ignored = selection.ignoredChanges().stream().filter(unrelated.negate()).toList();
        if (!ignored.isEmpty()) {
            out.accept("  policy.ignored leaves out " + number(ignored.size(), "changed file") + ": "
                    + some(ignored));
        }
    }

    /** @param edited changed test source to what the gate cannot take for an addition */
    static void printEditedTests(SortedMap<String, String> edited, Consumer<String> out) {
        if (edited.isEmpty()) {
            return;
        }
        out.accept("WARNING: " + number(edited.size(), "existing test file") + " changed. The gate cannot tell "
                + "whether the tests still check as much as before, so review the edit:");
        edited.entrySet().stream().limit(TOP_FILES).forEach(
                file -> out.accept("  " + file.getKey() + ": " + file.getValue()));
        if (edited.size() > TOP_FILES) {
            out.accept("  and " + (edited.size() - TOP_FILES) + " more, see editedTests in selection.json");
        }
    }

    private static void printTests(Selection selection, SortedMap<String, SortedSet<String>> known, Path plan,
            Consumer<String> out) {
        List<String> tasks = new ArrayList<>();
        SortedSet<String> tests = new TreeSet<>();
        SortedMap<String, SortedSet<String>> wouldSelect = counted(selection.wouldSelect(), selection);
        int withoutTests = Commands.count(selection.wouldSelect()) - Commands.count(wouldSelect);
        counted(known, selection).forEach((task, inTask) -> {
            SortedSet<String> chosen = wouldSelect.getOrDefault(task, new TreeSet<>());
            tests.addAll(chosen);
            if (!inTask.isEmpty()) {
                tasks.add(task + " " + chosen.size() + " of " + inTask.size());
            }
        });
        if (tests.isEmpty() && withoutTests == 0) {
            return;
        }
        if (tasks.size() > 1) {
            out.accept("  " + String.join(", ", tasks));
        }
        if (withoutTests > 0) {
            out.accept("  Not counted: " + number(withoutTests, "chosen class") + " of which no test ran in the "
                    + "recording, for example because a filter leaves " + (withoutTests == 1 ? "it" : "them") + " out");
        }
        if (tests.size() <= LISTED_TESTS) {
            tests.forEach(test -> out.accept("  " + test));
        }
        out.accept("  Why each was chosen: testReasons in " + plan);
    }

    /**
     * What a shadow run showed, in one line. Call it only if the run can be compared with the plan.
     *
     * @param failed test task path to the test classes that failed
     */
    static String shadow(Selection selection, SortedMap<String, SortedSet<String>> failed) {
        if (selection.naturalDecision() == Decision.FULL) {
            return "Shadow check: this change runs everything without shadow mode too, "
                    + "so nothing would have been missed.";
        }
        int all = Commands.count(failed);
        int missed = 0;
        for (var entry : failed.entrySet()) {
            SortedSet<String> chosen = selection.wouldSelect().getOrDefault(entry.getKey(), new TreeSet<>());
            missed += (int) entry.getValue().stream().filter(test -> !chosen.contains(test)).count();
        }
        String scoped = share(Commands.count(counted(selection.wouldSelect(), selection)),
                Commands.count(counted(selection.selectedTests(), selection)));
        return "Shadow check: the selector alone would have run " + scoped + ". " + (all == 0
                ? "No test failed, so it would have missed nothing."
                : missed == 0 ? "It would have missed nothing: the " + number(all, "test class") + " that failed "
                        + (all == 1 ? "is" : "are") + " among them."
                : "It would have MISSED " + (missed == all ? "" : missed + " of ") + "the " + number(all, "test class")
                        + " that failed.");
    }

    /**
     * One line for each reason that says something of its own. The plan keeps them all.
     *
     * <p>That nothing is known about a file adds nothing to a rule that names it. Closures and nested classes are
     * classes of their own, but whoever reads the message has written one class.
     */
    static List<String> lines(List<Reason> reasons) {
        Set<String> withRule = new HashSet<>();
        reasons.stream().filter(reason -> reason.code().equals("POLICY_PATH"))
                .forEach(reason -> withRule.add(reason.subject()));
        SequencedMap<List<String>, List<Reason>> groups = new LinkedHashMap<>();
        for (Reason reason : reasons) {
            if (reason.code().equals("UNMAPPED_FILE") && withRule.contains(reason.subject())
                    && reason.message().startsWith(ImpactSelector.NOTHING_KNOWN)) {
                continue;
            }
            List<String> group = List.of(reason.code(), reason.subject(), reason.message());
            if (reason.code().equals("BOOT_VIEW_CHANGED")) {
                // The rest of the message can be about another file. Then it is no repetition.
                String name = className(reason);
                group = List.of(reason.code(), ImpactGraph.topLevel(name),
                        reason.message().replace(name.replace('/', '.'), ""));
            }
            groups.computeIfAbsent(group, key -> new ArrayList<>()).add(reason);
        }
        return groups.values().stream().map(Summary::line).toList();
    }

    /** The code is what the documentation and {@code selection.json} list a reason under. */
    private static String line(List<Reason> group) {
        Reason first = group.getFirst();
        String line = first.code() + ": " + first.message();
        int others = group.size() - 1;
        if (others == 0) {
            return line;
        }
        String name = className(first);
        String topLevel = ImpactGraph.topLevel(name);
        return line + " The same holds for " + others + (name.replace('/', '.').equals(topLevel) ? "" : " other")
                + (others == 1 ? " closure or nested class of " : " closures or nested classes of ") + topLevel + ".";
    }

    private static String className(Reason reason) {
        return reason.subject().substring(NodeIds.CLASS.length());
    }

    /** The first files, and how many more there are. */
    static String some(List<String> files) {
        return String.join(", ", files.subList(0, Math.min(TOP_FILES, files.size())))
                + (files.size() > TOP_FILES ? " and " + (files.size() - TOP_FILES) + " more" : "");
    }

    /** To the nearest tenth of a percent. A selection never shows as 0.0%, and less than everything never as 100.0%. */
    static String share(int selected, int all) {
        return selected + " of " + number(all, "test class") + " (" + percent(selected, all) + ")";
    }

    /** Percentage formatted to the nearest tenth, with the same edge clamping as {@link #share}. */
    static String percent(int selected, int all) {
        long tenths = all == 0 ? 0 : (selected * 2000L + all) / (2L * all);
        if (selected > 0 && tenths == 0) {
            tenths = 1;
        } else if (selected < all && tenths == 1000) {
            tenths = 999;
        }
        return tenths / 10 + "." + tenths % 10 + "%";
    }

    /** @param noun singular; its plural ends in {@code s}, or in {@code es} after an {@code s} */
    static String number(int count, String noun) {
        return count + " " + (count == 1 ? noun : noun + (noun.endsWith("s") ? "es" : "s"));
    }

    /** Without the classes that may have nothing to run: they would make every number larger than what runs. */
    static SortedMap<String, SortedSet<String>> counted(SortedMap<String, SortedSet<String>> tests,
            Selection selection) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        tests.forEach((task, inTask) -> {
            SortedSet<String> left = new TreeSet<>(inTask);
            left.removeAll(selection.mayNotRun().getOrDefault(task, new TreeSet<>()));
            result.put(task, left);
        });
        return result;
    }

    /**
     * The test classes that a complete run has. Two tasks can share a directory and leave out what the other one runs, so
     * a class of the graph without a result in the baseline does not count.
     *
     * @param coverage {@code null} if there is no baseline
     */
    static SortedMap<String, SortedSet<String>> known(Selection selection, DependencyGraph head,
            CoverageBaseline coverage) {
        if (coverage == null || selection.decision() == Decision.FULL) {
            return selection.selectedTests();
        }
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        selection.selectedTests().forEach((task, chosen) -> {
            SortedSet<String> tests = new TreeSet<>(coverage.inventory().getOrDefault(task, new TreeMap<>()).keySet());
            tests.removeIf(test -> !head.classes().containsKey(test.replace('.', '/')));
            tests.addAll(chosen);
            result.put(task, tests);
        });
        return result;
    }
}
