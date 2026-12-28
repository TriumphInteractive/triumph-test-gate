package com.triumphinteractive.testgate.proof;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Command line of the proof.
 *
 * @param only       ids of the mutants to run; empty for all
 * @param crossCheck run all tests without the gate after each gated run
 * @param generated  derive the mutants from the main sources instead of reading {@code mutants.json}
 * @param sample     number of mutants to keep, or 0 for all
 * @param shard      one-based number of the part to run
 * @param shards     number of parts
 * @param recordingParts number of builds that record the baseline together
 * @param archive    directory of complete runs, or null to run everything here and now
 */
record Options(Path root, String version, String app, String lane, int workers, List<String> only, Path work,
        boolean crossCheck, boolean generated, int sample, int shard, int shards, Path archive, int recordingParts) {

    static Options parse(String[] args) {
        if (args.length != 13) {
            throw new IllegalArgumentException("Run the task proveMutations");
        }
        int workers = Integer.parseInt(args[4]);
        int sample = args[9].isEmpty() ? 0 : Integer.parseInt(args[9]);
        String[] shard = args[10].isEmpty() ? new String[] {"1", "1"} : args[10].split("/");
        if (shard.length != 2) {
            throw new IllegalArgumentException("Not of the form i/n: -Pshard=" + args[10]);
        }
        int part = Integer.parseInt(shard[0]);
        int parts = Integer.parseInt(shard[1]);
        int recordingParts = Integer.parseInt(args[12]);
        if (workers < 1 || sample < 0 || !args[9].isEmpty() && sample == 0 || part < 1 || part > parts
                || recordingParts < 1) {
            throw new IllegalArgumentException("Out of range: workers " + workers + ", sample " + args[9]
                    + ", shard " + args[10] + ", recordingParts " + recordingParts);
        }
        return new Options(Path.of(args[0]), args[1], args[2], args[3], workers,
                args[5].isEmpty() ? List.of() : List.of(args[5].split(",")), Path.of(args[6]),
                flag(args[7]), flag(args[8]), sample, part, parts,
                args[11].isEmpty() ? null : Path.of(args[11]).toAbsolutePath(), recordingParts);
    }

    private static boolean flag(String value) {
        if (!value.equals("true") && !value.equals("false")) {
            throw new IllegalArgumentException("Neither true nor false: " + value);
        }
        return value.equals("true");
    }

    /** The mutants to run, in their original order. The sample depends only on the ids, not on their order. */
    List<Mutant> choose(List<Mutant> all) {
        List<Mutant> chosen = new ArrayList<>(all);
        if (!only.isEmpty()) {
            chosen.removeIf(mutant -> !only.contains(mutant.id()));
            if (chosen.size() != only.size()) {
                throw new IllegalArgumentException("Unknown mutant in " + only);
            }
        }
        if (sample > 0) {
            List<Mutant> kept = chosen.stream().sorted(Comparator.comparing(mutant -> digest(mutant.id())))
                    .limit(sample).toList();
            chosen.retainAll(kept);
        }
        List<Mutant> part = new ArrayList<>();
        for (int i = shard - 1; i < chosen.size(); i += shards) {
            part.add(chosen.get(i));
        }
        return part;
    }

    private static String digest(String id) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
