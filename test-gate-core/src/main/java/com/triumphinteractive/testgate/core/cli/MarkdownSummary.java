package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.receipt.RunInput;
import com.triumphinteractive.testgate.core.receipt.RunVerifier;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Concise Markdown summary for pull request reports ({@code build/test-gate/summary.md}) and GitHub Actions job
 * summaries ({@code GITHUB_STEP_SUMMARY}).
 */
final class MarkdownSummary {

    private static final int MAX_LIST_ITEMS = 10;
    private static final String SHADOW_PREFIX = "Shadow check: ";

    private MarkdownSummary() {
    }

    /** Plan-only Markdown summary (used by {@code testGatePlan}). */
    static String forPlan(SelectionDocument plan, SortedMap<String, SortedSet<String>> known) {
        Selection selection = plan.selection();
        StringBuilder md = new StringBuilder();
        md.append("### Triumph Test Gate").append(projectLabel(plan.project())).append(": ")
                .append(selection.decision()).append(" (plan, ").append(plan.mode()).append(")\n\n");
        appendSelectionSummary(md, selection, known, null, "Selected");
        appendEscalations(md, selection);
        appendEditedTests(md, plan);
        appendFooter(md, selection);
        return md.toString();
    }

    /** Full verdict Markdown summary (used by {@code testGateVerify} and {@code testGateVerifyParts}). */
    static String forVerdict(RunInput input, RunVerifier.Result result, SortedMap<String, SortedSet<String>> failed,
            String how, boolean killSwitchTripped) {
        SelectionDocument plan = input.plan();
        Selection selection = plan.selection();
        SortedMap<String, SortedSet<String>> known = knownForVerdict(selection, input.head(),
                input.baseline());
        StringBuilder md = new StringBuilder();
        md.append("### Triumph Test Gate").append(projectLabel(plan.project())).append(": ")
                .append(result.passed() ? "PASSED" : "FAILED").append(" (").append(selection.decision())
                .append(", ").append(plan.mode());
        if (how != null && !how.isEmpty()) {
            md.append(",").append(how);
        }
        md.append(")\n\n");
        boolean incomplete = result.problems().stream().anyMatch(problem -> switch (problem.code()) {
            case "TASK_NOT_EXECUTED", "STALE_EXECUTION", "TEST_NOT_EXECUTED", "FEWER_TESTS", "NEW_SKIP" -> true;
            default -> false;
        });
        appendSelectionSummary(md, selection, known, failed, incomplete ? "Planned" : "Ran");
        if (plan.mode().equals("shadow")) {
            appendShadowCheck(md, selection, result, failed, killSwitchTripped);
        }
        appendEscalations(md, selection);
        appendEditedTests(md, plan);
        if (!result.passed()) {
            appendProblems(md, result.problems().stream()
                    .map(problem -> problem.code() + ": " + problem.message()).toList());
        }
        appendFooter(md, selection);
        return md.toString();
    }

    /**
     * Verdict Markdown summary when verification fails before {@link RunVerifier#verify} can run (for example missing
     * test owners or incomplete split parts).
     */
    static String forVerdictFailure(SelectionDocument plan, List<String> problems,
            SortedMap<String, SortedSet<String>> missed, boolean killSwitchTripped) {
        Selection selection = plan.selection();
        StringBuilder md = new StringBuilder();
        md.append("### Triumph Test Gate").append(projectLabel(plan.project())).append(": FAILED (")
                .append(selection.decision()).append(", ").append(plan.mode()).append(")\n\n");
        appendEscalations(md, selection);
        appendEditedTests(md, plan);
        if (missed != null && !missed.isEmpty()) {
            appendMissedFailures(md, missed, killSwitchTripped);
        }
        appendProblems(md, problems);
        appendFooter(md, selection);
        return md.toString();
    }

    /**
     * Writes the Markdown summary file (if given) and optionally appends it to {@code GITHUB_STEP_SUMMARY}. Failure to
     * append to the CI step summary emits a warning and does not fail the gate.
     */
    static void write(Path summaryFile, Path stepSummaryFile, String markdown, Consumer<String> out) throws IOException {
        if (summaryFile != null) {
            Path parent = summaryFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(summaryFile, markdown, StandardCharsets.UTF_8);
        }
        if (stepSummaryFile != null) {
            try {
                Path parent = stepSummaryFile.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(stepSummaryFile, markdown + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                out.accept("Warning: could not append to GITHUB_STEP_SUMMARY (" + stepSummaryFile + "): "
                        + e.getMessage());
            }
        }
    }

    private static SortedMap<String, SortedSet<String>> knownForVerdict(Selection selection, DependencyGraph head,
            CoverageBaseline coverage) {
        if (head == null) {
            return selection.selectedTests();
        }
        return Summary.known(selection, head, coverage);
    }

    private static void appendSelectionSummary(StringBuilder md, Selection selection,
            SortedMap<String, SortedSet<String>> known, SortedMap<String, SortedSet<String>> failed,
            String verb) {
        SortedMap<String, SortedSet<String>> knownCounted = Summary.counted(known, selection);
        SortedMap<String, SortedSet<String>> wouldCounted = Summary.counted(selection.wouldSelect(), selection);
        int totalCount = Commands.count(knownCounted);
        int wouldCount = Commands.count(wouldCounted);
        boolean compareWould = selection.decision() == Decision.FULL && selection.naturalDecision() == Decision.SCOPED;

        if (selection.decision() == Decision.SCOPED) {
            md.append("Selected ").append(Summary.share(wouldCount, totalCount)).append(".\n\n");
        } else if (compareWould) {
            md.append(verb).append(" all ").append(Summary.number(totalCount, "test class"))
                    .append(" (selector alone would have chosen ").append(Summary.share(wouldCount, totalCount))
                    .append(").\n\n");
        } else {
            md.append(verb).append(" all ").append(Summary.number(totalCount, "test class")).append(".\n\n");
        }

        SortedSet<String> tasks = new TreeSet<>(knownCounted.keySet());
        tasks.addAll(wouldCounted.keySet());
        if (failed != null) {
            tasks.addAll(failed.keySet());
        }
        boolean showFailed = failed != null && Commands.count(failed) > 0;
        if (!tasks.isEmpty()) {
            if (compareWould) {
                md.append(showFailed
                        ? "| Task | " + verb + " | Would select | Total | Share | Failed |\n| --- | ---: | ---: | ---: | ---: | ---: |\n"
                        : "| Task | " + verb + " | Would select | Total | Share |\n| --- | ---: | ---: | ---: | ---: |\n");
            } else {
                String column = selection.decision() == Decision.FULL ? verb : "Selected";
                md.append(showFailed
                        ? "| Task | " + column + " | Total | Share | Failed |\n| --- | ---: | ---: | ---: | ---: |\n"
                        : "| Task | " + column + " | Total | Share |\n| --- | ---: | ---: | ---: |\n");
            }
            for (String task : tasks) {
                int total = knownCounted.getOrDefault(task, new TreeSet<>()).size();
                int would = wouldCounted.getOrDefault(task, new TreeSet<>()).size();
                int selected = selection.decision() == Decision.FULL ? total : would;
                int failedCount = failed == null ? 0 : failed.getOrDefault(task, new TreeSet<>()).size();
                if (total == 0 && selected == 0 && would == 0 && failedCount == 0) {
                    continue;
                }
                md.append("| ").append(inlineCode(task)).append(" | ").append(selected);
                if (compareWould) {
                    md.append(" | ").append(would);
                }
                md.append(" | ").append(total).append(" | ")
                        .append(Summary.percent(compareWould ? would : selected, total));
                if (showFailed) {
                    md.append(" | ").append(failedCount);
                }
                md.append(" |\n");
            }
            md.append('\n');
        }
    }

    private static void appendShadowCheck(StringBuilder md, Selection selection, RunVerifier.Result result,
            SortedMap<String, SortedSet<String>> failed, boolean killSwitchTripped) {
        boolean comparable = result.problems().stream()
                .allMatch(problem -> problem.code().equals("TEST_FAILED") || problem.code().equals("MISSED_FAILURE"));
        if (!comparable) {
            return;
        }
        String text = Summary.shadow(selection, failed);
        if (text.startsWith(SHADOW_PREFIX)) {
            text = text.substring(SHADOW_PREFIX.length());
        }
        md.append("**Shadow check:** ").append(escapeText(text)).append("\n\n");
        if (!result.missedFailures().isEmpty()) {
            appendMissedFailures(md, result.missedFailures(), killSwitchTripped);
        }
    }

    private static void appendMissedFailures(StringBuilder md, SortedMap<String, SortedSet<String>> missed,
            boolean killSwitchTripped) {
        int shown = 0;
        int total = Commands.count(missed);
        for (Map.Entry<String, SortedSet<String>> entry : missed.entrySet()) {
            for (String test : entry.getValue()) {
                if (shown < MAX_LIST_ITEMS) {
                    md.append("- Missed: ").append(inlineCode(entry.getKey())).append(' ')
                            .append(inlineCode(test)).append('\n');
                }
                shown++;
            }
        }
        if (total > MAX_LIST_ITEMS) {
            md.append("- and ").append(total - MAX_LIST_ITEMS).append(" more missed failures in `receipt.json`\n");
        }
        if (killSwitchTripped) {
            md.append("- Kill-switch tripped: later runs will execute all tests until cleared with `testGateClearKillSwitch`.\n");
        }
        md.append('\n');
    }

    private static void appendEscalations(StringBuilder md, Selection selection) {
        List<String> reasons = Summary.lines(selection.escalations());
        if (reasons.isEmpty()) {
            return;
        }
        md.append("**Escalations:**\n");
        reasons.stream().limit(MAX_LIST_ITEMS).forEach(reason -> md.append("- ").append(formatCodedLine(reason)).append('\n'));
        if (reasons.size() > MAX_LIST_ITEMS) {
            md.append("- and ").append(Summary.number(reasons.size() - MAX_LIST_ITEMS, "more reason"))
                    .append(" in `selection.json`\n");
        }
        md.append('\n');
    }

    private static void appendEditedTests(StringBuilder md, SelectionDocument plan) {
        if (plan.appendOnlyEnforced() || plan.editedTests().isEmpty()) {
            return;
        }
        SortedMap<String, String> edited = plan.editedTests();
        md.append("**Edited test warning:** ").append(Summary.number(edited.size(), "existing test file"))
                .append(" changed (review required):\n");
        edited.entrySet().stream().limit(MAX_LIST_ITEMS).forEach(entry -> md.append("- ")
                .append(inlineCode(entry.getKey())).append(": ").append(escapeText(entry.getValue())).append('\n'));
        if (edited.size() > MAX_LIST_ITEMS) {
            md.append("- and ").append(edited.size() - MAX_LIST_ITEMS).append(" more in `selection.json`\n");
        }
        md.append('\n');
    }

    private static void appendProblems(StringBuilder md, List<String> problems) {
        if (problems.isEmpty()) {
            return;
        }
        md.append("**Problems:**\n");
        problems.stream().limit(MAX_LIST_ITEMS).forEach(problem -> md.append("- ").append(formatCodedLine(problem)).append('\n'));
        if (problems.size() > MAX_LIST_ITEMS) {
            md.append("- and ").append(Summary.number(problems.size() - MAX_LIST_ITEMS, "more problem"))
                    .append(" in `receipt.json`\n");
        }
        md.append('\n');
    }

    private static void appendFooter(StringBuilder md, Selection selection) {
        String base = shortCommit(selection.baseCommit());
        String head = shortCommit(selection.headCommit());
        if (base != null || head != null) {
            md.append("Baseline ").append(base == null ? "none" : inlineCode(base))
                    .append(" -> HEAD ").append(head == null ? "none" : inlineCode(head));
            if (selection.dirty()) {
                md.append(" (dirty)");
            }
            md.append('\n');
        }
    }

    private static String projectLabel(String project) {
        return project == null || project.isEmpty() || project.equals(".") ? "" : " (" + inlineCode(project) + ")";
    }

    private static String shortCommit(String commit) {
        if (commit == null || commit.isEmpty()) {
            return null;
        }
        return commit.length() > 7 ? commit.substring(0, 7) : commit;
    }

    private static String formatCodedLine(String line) {
        int colon = line.indexOf(": ");
        if (colon > 0) {
            String code = line.substring(0, colon);
            if (code.matches("[A-Z0-9_]+")) {
                return inlineCode(code) + ": " + escapeText(line.substring(colon + 2));
            }
        }
        return escapeText(line);
    }

    private static String inlineCode(String text) {
        String safe = Main.oneLine(text);
        int longest = 0;
        int current = 0;
        for (int i = 0; i < safe.length(); i++) {
            if (safe.charAt(i) == '`') {
                current++;
                longest = Math.max(longest, current);
            } else {
                current = 0;
            }
        }
        String fence = "`".repeat(longest + 1);
        boolean pad = safe.startsWith("`") || safe.endsWith("`") || safe.startsWith(" ") || safe.endsWith(" ");
        return pad ? fence + " " + safe + " " + fence : fence + safe + fence;
    }

    private static String escapeText(String text) {
        return Main.oneLine(text).replace("&", "&amp;").replace("<", "&lt;").replace("|", "\\|");
    }
}
