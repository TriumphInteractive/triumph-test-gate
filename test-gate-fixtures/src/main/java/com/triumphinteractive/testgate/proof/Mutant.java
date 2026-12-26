package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** One deliberate defect, or one change that must not be scoped. */
record Mutant(String id, String category, String expected, SortedSet<String> killedBy, List<Edit> edits) {

    /** Replaces {@code find}, or creates the file if {@code find} is null, or deletes it if both texts are null. */
    record Edit(String path, String find, String replacement) {

        void apply(Path project) throws IOException {
            Path file = project.resolve(path);
            if (find != null) {
                String text = Files.readString(file);
                int at = text.indexOf(find);
                if (at < 0 || text.indexOf(find, at + 1) >= 0) {
                    throw new IllegalStateException("Must occur exactly once in " + path + ": " + find);
                }
                Files.writeString(file, text.substring(0, at) + replacement + text.substring(at + find.length()));
            } else if (replacement != null) {
                if (Files.exists(file)) {
                    throw new IllegalStateException("Exists already: " + path);
                }
                Files.createDirectories(file.getParent());
                Files.writeString(file, replacement);
            } else {
                Files.delete(file);
            }
        }
    }

    /** What the mutant changes, for JSON. A text that an edit does not have is left out. */
    List<Object> describeEdits() {
        List<Object> result = new ArrayList<>();
        for (Edit edit : edits) {
            Map<String, Object> value = new TreeMap<>(Map.of("path", edit.path()));
            if (edit.find() != null) {
                value.put("find", edit.find());
            }
            if (edit.replacement() != null) {
                value.put("replacement", edit.replacement());
            }
            result.add(value);
        }
        return result;
    }

    static List<Mutant> read(Path file) throws IOException {
        List<Mutant> result = new ArrayList<>();
        for (Object item : CanonicalJson.array(CanonicalJson.readFile(file).get("mutants"), "mutants")) {
            Map<String, Object> mutant = CanonicalJson.object(item, "mutants");
            String id = CanonicalJson.string(mutant.get("id"), "id");
            String expected = CanonicalJson.string(mutant.get("expected"), id + ".expected");
            if (!expected.equals("SCOPED") && !expected.equals("FULL")) {
                throw new JsonException("Bad expectation of " + id + ": " + expected);
            }
            List<Edit> edits = new ArrayList<>();
            for (Object value : CanonicalJson.array(mutant.get("edits"), id + ".edits")) {
                edits.add(edit(CanonicalJson.object(value, id + ".edits"), id));
            }
            if (edits.isEmpty()) {
                throw new JsonException("No edits: " + id);
            }
            result.add(new Mutant(id, CanonicalJson.string(mutant.get("category"), id + ".category"), expected,
                    new TreeSet<>(CanonicalJson.strings(mutant.get("killedBy"), id + ".killedBy")), edits));
        }
        return result;
    }

    private static Edit edit(Map<String, Object> value, String id) {
        String path = CanonicalJson.string(value.get("path"), id + ".path");
        if (value.containsKey("delete")) {
            return new Edit(path, null, null);
        }
        if (value.containsKey("create")) {
            return new Edit(path, null, CanonicalJson.string(value.get("create"), id + ".create"));
        }
        return new Edit(path, CanonicalJson.string(value.get("find"), id + ".find"),
                CanonicalJson.string(value.get("replace"), id + ".replace"));
    }
}
