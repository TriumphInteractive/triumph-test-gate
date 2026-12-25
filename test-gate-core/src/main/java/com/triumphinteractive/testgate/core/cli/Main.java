package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
            List.of("graph", "plan", "merge", "verify", "check-receipt", "explain", "clear-killswitch");
    private static final Set<String> WRITE_ONE_OUTPUT = Set.of("graph", "plan", "verify");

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
            Commands commands = new Commands(Seal.fromEnvironment(environment), clock, out);
            switch (args[0]) {
                case "graph" -> commands.graph(request);
                case "plan" -> commands.plan(request);
                case "merge" -> commands.merge(request);
                case "verify" -> commands.verify(request);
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
     * pass for the result of this one. A baseline is different: {@code merge} keeps the old one until the new one is
     * complete.
     */
    private static void deleteOutput(String command, Map<String, Object> request) throws IOException {
        if (WRITE_ONE_OUTPUT.contains(command) && request.get("output") instanceof String output) {
            Files.deleteIfExists(Path.of(output));
        }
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
