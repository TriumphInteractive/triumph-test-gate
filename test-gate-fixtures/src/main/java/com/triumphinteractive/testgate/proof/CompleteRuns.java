package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * the gate would select, so a proof of another version of the gate can use it again if nothing else differs.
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
    }

    private final Path directory;
    private final String influences;

    CompleteRuns(Path directory, SortedMap<String, Object> influences) throws IOException {
        this.directory = directory;
        this.influences = SealedJson.digest(influences);
        // Not read again. It tells a person why an entry does not match.
        SealedJson.write(directory.resolve("influences").resolve(this.influences + ".json"), influences);
    }

    String influences() {
        return influences;
    }

    /** @return the archived run of exactly this mutant with these tasks, or null */
    Run find(Mutant mutant, Collection<String> tasks) throws IOException {
        SortedMap<String, Object> inputs = inputs(mutant, tasks);
        Map<String, Object> content = SealedJson.read(file(inputs));
        if (content == null) {
            return null;
        }
        try {
            Run run = new Run(new TreeSet<>(CanonicalJson.strings(content.get("tests"), "tests")),
                    new TreeSet<>(CanonicalJson.strings(content.get("failedTests"), "failedTests")),
                    Math.toIntExact(CanonicalJson.number(content.get("exitCode"), "exitCode")),
                    CanonicalJson.string(content.get("commit"), "commit"));
            boolean same = SealedJson.digest(content.get("inputs")).equals(SealedJson.digest(inputs));
            return same && run.isComplete(List.of()) ? run : null;
        } catch (JsonException e) {
            return null;
        }
    }

    void store(Mutant mutant, Collection<String> tasks, Run run) throws IOException {
        SortedMap<String, Object> inputs = inputs(mutant, tasks);
        SortedMap<String, Object> content = new TreeMap<>();
        content.put("inputs", inputs);
        content.put("tests", run.all());
        content.put("failedTests", run.red());
        content.put("exitCode", run.exit());
        content.put("commit", run.commit());
        SealedJson.write(file(inputs), content);
    }

    /** The mutants to repeat live. The commit decides, so that another version repeats others, and nobody chooses. */
    SortedSet<String> controls(List<Mutant> mutants, Collection<String> tasks, String commit) throws IOException {
        List<Mutant> archived = new ArrayList<>();
        for (Mutant mutant : mutants) {
            if (find(mutant, tasks) != null) {
                archived.add(mutant);
            }
        }
        return archived.stream().map(Mutant::id)
                .sorted(Comparator.comparing(id -> SealedJson.digest(commit + " " + id))).limit(CONTROLS)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Path file(SortedMap<String, Object> inputs) {
        return directory.resolve("runs").resolve(SealedJson.digest(inputs) + ".json");
    }

    private SortedMap<String, Object> inputs(Mutant mutant, Collection<String> tasks) {
        return new TreeMap<>(Map.of("influences", influences, "edits", mutant.describeEdits(),
                "tasks", List.copyOf(new TreeSet<>(tasks))));
    }
}
