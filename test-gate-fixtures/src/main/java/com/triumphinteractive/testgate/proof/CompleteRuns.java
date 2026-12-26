package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * An archive of runs of all tests of a mutant without the gate. Such a run says which tests the mutant breaks, whatever
 * the gate would select, so a proof of another version of the gate can use it again if nothing else differs. Each file
 * names the digest of its content, so that a damaged one is never used.
 */
final class CompleteRuns {

    /** So many archived runs are repeated in each proof that uses the archive. */
    static final int CONTROLS = 5;

    /** @param commit what was checked out when it ran */
    record Run(SortedSet<String> all, SortedSet<String> red, int exit, String commit) {

        /** A run that lost a build, or a report, has not shown what the mutant breaks. */
        boolean isComplete(Collection<String> known) {
            return !all.isEmpty() && all.containsAll(known) && all.containsAll(red) && (exit == 0) == red.isEmpty();
        }

        boolean sameAs(Run other) {
            return all.equals(other.all) && red.equals(other.red) && exit == other.exit;
        }

        String describe() {
            return "broke " + red + " of " + all.size() + " test classes, exit code " + exit;
        }
    }

    private final Path directory;
    private final String influences;

    CompleteRuns(Path directory, SortedMap<String, Object> influences) throws IOException {
        this.directory = directory;
        this.influences = digest(influences);
        // Not read again. It tells a person why an entry does not match.
        write(directory.resolve("influences").resolve(this.influences + ".json"), influences);
    }

    /** @return the archived run of exactly this mutant with these tasks, or null */
    Run find(Mutant mutant, Collection<String> tasks) {
        SortedMap<String, Object> inputs = inputs(mutant, tasks);
        Path file = file(inputs);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            Map<String, Object> document = CanonicalJson.readFile(file);
            Map<String, Object> content = CanonicalJson.object(document.get("content"), "content");
            Run run = new Run(new TreeSet<>(CanonicalJson.strings(content.get("tests"), "tests")),
                    new TreeSet<>(CanonicalJson.strings(content.get("failedTests"), "failedTests")),
                    Math.toIntExact(CanonicalJson.number(content.get("exitCode"), "exitCode")),
                    CanonicalJson.string(content.get("commit"), "commit"));
            if (digest(content).equals(document.get("sha256"))
                    && digest(content.get("inputs")).equals(digest(inputs)) && run.isComplete(List.of())) {
                return run;
            }
        } catch (IOException | JsonException | ArithmeticException e) {
            // Said below.
        }
        System.out.println("Not used, because it is damaged: " + file);
        return null;
    }

    void store(Mutant mutant, Collection<String> tasks, Run run) throws IOException {
        SortedMap<String, Object> inputs = inputs(mutant, tasks);
        write(file(inputs), new TreeMap<>(Map.of("inputs", inputs, "tests", run.all(), "failedTests", run.red(),
                "exitCode", run.exit(), "commit", run.commit())));
    }

    /** The mutants to repeat live. The commit decides, so that another version repeats others, and nobody chooses. */
    SortedSet<String> controls(List<Mutant> mutants, Collection<String> tasks, String commit) {
        return mutants.stream().filter(mutant -> find(mutant, tasks) != null).map(Mutant::id)
                .sorted(Comparator.comparing(id -> digest(commit + " " + id))).limit(CONTROLS)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    static void write(Path file, Map<String, Object> content) throws IOException {
        CanonicalJson.writeFile(file, Map.of("content", content, "sha256", digest(content)));
    }

    private static String digest(Object content) {
        return Digests.sha256(CanonicalJson.write(content));
    }

    private Path file(SortedMap<String, Object> inputs) {
        return directory.resolve("runs").resolve(digest(inputs) + ".json");
    }

    private SortedMap<String, Object> inputs(Mutant mutant, Collection<String> tasks) {
        // An edit has a null for a text that it does not have.
        List<List<String>> edits = mutant.edits().stream()
                .map(edit -> Arrays.asList(edit.path(), edit.find(), edit.replacement())).toList();
        return new TreeMap<>(Map.of("influences", influences, "edits", edits, "tasks", new TreeSet<>(tasks)));
    }
}
