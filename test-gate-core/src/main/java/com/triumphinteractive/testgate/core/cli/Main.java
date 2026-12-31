package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Entry point of the engine process: {@code Main <command> --request <file.json>}.
 *
 * <p>Exit code 0 is success, 2 a failed gate, 3 wrong usage or an internal error, and 4 a build or repository that is
 * set up in a way the gate cannot work with. For 4, the only line on the error stream is
 * {@code Configuration error (<option>): <message>}.
 */
public final class Main {

    static final int SUCCESS = 0;
    static final int GATE_FAILED = 2;
    static final int ERROR = 3;
    static final int CONFIGURATION = 4;

    private static final List<String> COMMANDS =
            List.of("graph", "plan", "merge", "list-tests", "start-part", "merge-parts", "finish-part", "verify",
                    "verify-parts", "check-receipt", "explain", "clear-killswitch");
    private static final Set<String> WRITE_ONE_OUTPUT = Set.of("graph", "plan", "verify", "verify-parts",
            "list-tests", "start-part");

    private Main() {
    }

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
        System.exit(run(args, System.getenv(), out, err, Clock.systemUTC()));
    }

    static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err, Clock clock) {
        if (args.length != 3 || !COMMANDS.contains(args[0]) || !args[1].equals("--request")) {
            err.println("Usage: <" + String.join("|", COMMANDS) + "> --request <file.json>");
            return ERROR;
        }
        try {
            Map<String, Object> json = CanonicalJson.readFile(Path.of(args[2]));
            deleteOutput(args[0], json);
            StrictObject request = new StrictObject(json, "request");
            request.schemaVersion(Request.SCHEMA_VERSION);
            // One line for each message, on both streams.
            Commands commands = new Commands(Seal.fromEnvironment(environment), clock,
                    line -> out.println(oneLine(line)), stepSummary(environment));
            switch (args[0]) {
                case "graph" -> commands.graph(request);
                case "plan" -> commands.plan(request);
                case "merge" -> commands.merge(request);
                case "list-tests" -> commands.listTests(request);
                case "start-part" -> commands.startPart(request);
                case "merge-parts" -> commands.mergeParts(request);
                case "finish-part" -> commands.finishPart(request);
                case "verify" -> commands.verify(request);
                case "verify-parts" -> commands.verifyParts(request);
                case "check-receipt" -> commands.checkReceipt(request);
                case "explain" -> commands.explain(request);
                default -> commands.clearKillSwitch(request);
            }
            return SUCCESS;
        } catch (GateFailedException e) {
            e.reasons().forEach(reason -> err.println(oneLine(reason)));
            return GATE_FAILED;
        } catch (ConfigurationException e) {
            err.println(oneLine("Configuration error (" + e.option() + "): " + e.getMessage()));
            return CONFIGURATION;
        } catch (IOException | RuntimeException e) {
            err.println(oneLine(args[0] + " failed: " + (e.getMessage() == null ? e
                    : e.getClass().getSimpleName() + ": " + e.getMessage())));
            return ERROR;
        }
    }

    /**
     * Removes what the command is going to write, before anything else of the request is looked at: whatever fails
     * later, a wrong member of the request included, the selection or receipt of an earlier run must not remain and
     * pass for the result of this one. So must the receipt of an earlier part, without which its coverage is nothing. A
     * baseline is different: {@code merge} and {@code merge-parts} keep the old one until the new one is complete.
     *
     * <p>Only what can be such a result is deleted: a regular file at an absolute path. The request is not checked
     * yet, so a mistake in it must not cost anything else, least of all a file that the command is going to read.
     */
    private static void deleteOutput(String command, Map<String, Object> request) throws IOException {
        boolean part = command.equals("merge");
        Object holder = part ? request.get("part") : WRITE_ONE_OUTPUT.contains(command) ? request : null;
        if (!(holder instanceof Map<?, ?> members)) {
            return;
        }
        deleteMemberOutput(members, request, part, "output");
        if (command.equals("plan") || command.equals("verify") || command.equals("verify-parts")) {
            deleteMemberOutput(members, request, false, "summary");
        }
    }

    private static void deleteMemberOutput(Map<?, ?> members, Map<String, Object> request, boolean part, String member)
            throws IOException {
        if (!(members.get(member) instanceof String output)) {
            return;
        }
        Path file = absolute(output);
        if (file == null) {
            // The command says what is wrong with the value.
            return;
        }
        Map<Object, Object> rest = new HashMap<>(members);
        rest.remove(member);
        Map<String, Object> others = new TreeMap<>(request);
        others.remove("part");
        if (names(rest, file) || part && names(others, file)) {
            throw new JsonException("'" + member + "' is " + file + ", which the request also names as a file to read "
                    + "or to keep. Nothing was deleted.");
        }
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(file);
        }
    }

    private static Path stepSummary(Map<String, String> environment) {
        String value = environment.get("GITHUB_STEP_SUMMARY");
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Path.of(value.trim());
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** An absolute path in its normal form, or {@code null} for a value that is none. */
    private static Path absolute(String value) {
        try {
            Path path = Path.of(value);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** Whether a value anywhere in a part of the request is the path of the file. */
    private static boolean names(Object value, Path file) {
        return switch (value) {
            case String text -> file.equals(absolute(text));
            case Map<?, ?> members -> members.values().stream().anyMatch(member -> names(member, file));
            case List<?> items -> items.stream().anyMatch(item -> names(item, file));
            case null, default -> false;
        };
    }

    /**
     * Callers read one message per line, and a value of the user, such as a glob or a file name, can contain a line
     * break or other control characters. They are written as in a Java string.
     */
    static String oneLine(String message) {
        StringBuilder line = new StringBuilder(message.length());
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            switch (c) {
                case '\n' -> line.append("\\n");
                case '\r' -> line.append("\\r");
                case '\t' -> line.append("\\t");
                default -> {
                    if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                        line.append(String.format("\\u%04x", (int) c));
                    } else {
                        line.append(c);
                    }
                }
            }
        }
        return line.toString();
    }
}
