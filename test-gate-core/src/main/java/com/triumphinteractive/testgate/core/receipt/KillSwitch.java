package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.Selection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;

/** File that forces full runs from the moment the selector missed a failure until somebody clears it with a reason. */
public final class KillSwitch {

    private static final int SCHEMA_VERSION = 1;

    private final Path file;
    private final Clock clock;

    public KillSwitch(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    /** Anything at that path counts, and so does a path whose state cannot be determined. */
    public boolean active() {
        return !Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
    }

    /** One sentence for humans. */
    public String describe() {
        try {
            Map<String, Object> json = CanonicalJson.readFile(file);
            return "The selector missed failures at " + json.get("headCommit") + ": " + json.get("missedFailures")
                    + ". See " + file.getFileName() + ".";
        } catch (IOException | RuntimeException e) {
            return "The kill-switch " + file.getFileName() + " exists but cannot be read.";
        }
    }

    /** Does nothing if the switch is active: the first miss is the one to look at. */
    public void trip(Selection selection, SortedMap<String, SortedSet<String>> missedFailures) throws IOException {
        if (active()) {
            return;
        }
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("trippedAt", clock.instant().toString());
        json.put("baseCommit", selection.baseCommit());
        json.put("headCommit", selection.headCommit());
        json.put("dirty", selection.dirty());
        json.put("changedFiles", selection.changedFiles());
        json.put("missedFailures", missedFailures);
        CanonicalJson.writeFile(file, json);
    }

    /**
     * Appends one line of JSON to the audit log, then removes the switch.
     *
     * @return false if the switch was not active
     */
    public boolean clear(String reason, Path auditLog) throws IOException {
        if (reason.isBlank()) {
            throw new IllegalArgumentException("A reason is required to clear the kill-switch");
        }
        if (!active()) {
            return false;
        }
        byte[] content = Files.readAllBytes(file);
        Map<String, Object> entry = new TreeMap<>();
        entry.put("clearedAt", clock.instant().toString());
        entry.put("reason", reason);
        entry.put("killSwitchSha256", Digests.sha256(content));
        entry.put("killSwitch", new String(content, StandardCharsets.UTF_8));
        // Strings have no raw line breaks, so this only removes the layout.
        String line = CanonicalJson.write(entry).replaceAll("\n *", "") + "\n";
        Files.createDirectories(auditLog.toAbsolutePath().getParent());
        Files.writeString(auditLog, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Files.delete(file);
        return true;
    }
}
