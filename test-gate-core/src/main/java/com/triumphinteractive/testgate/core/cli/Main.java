package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Entry point of the engine process: {@code Main <command> --request <file.json>}.
 *
 * <p>Exit code 0 is success, 2 a failed gate, and 3 wrong usage or an internal error.
 */
public final class Main {

    static final int SUCCESS = 0;
    static final int GATE_FAILED = 2;
    static final int ERROR = 3;

    private static final List<String> COMMANDS =
            List.of("graph", "plan", "merge", "verify", "explain", "clear-killswitch");

    private Main() {
    }

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
        System.exit(run(args, System.getenv(), out, err, TemporaryVerifiers::forFile, Clock.systemUTC()));
    }

    static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err,
            Function<String, Optional<TestSourceVerifier>> verifiers, Clock clock) {
        if (args.length != 3 || !COMMANDS.contains(args[0]) || !args[1].equals("--request")) {
            err.println("Usage: <" + String.join("|", COMMANDS) + "> --request <file.json>");
            return ERROR;
        }
        try {
            StrictObject request = new StrictObject(CanonicalJson.readFile(Path.of(args[2])), "request");
            request.schemaVersion(Request.SCHEMA_VERSION);
            Commands commands = new Commands(verifiers, Seal.fromEnvironment(environment), clock, out);
            switch (args[0]) {
                case "graph" -> commands.graph(request);
                case "plan" -> commands.plan(request);
                case "merge" -> commands.merge(request);
                case "verify" -> commands.verify(request);
                case "explain" -> commands.explain(request);
                default -> commands.clearKillSwitch(request);
            }
            return SUCCESS;
        } catch (GateFailedException e) {
            e.reasons().forEach(err::println);
            return GATE_FAILED;
        } catch (IOException | RuntimeException e) {
            err.println(args[0] + " failed: " + (e.getMessage() == null ? e : e.getClass().getSimpleName() + ": "
                    + e.getMessage()));
            return ERROR;
        }
    }
}
