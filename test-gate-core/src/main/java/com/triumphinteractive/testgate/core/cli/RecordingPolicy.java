package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import javax.lang.model.SourceVersion;

/** The part of the policy that affects what the recorder credits to a test. */
final class RecordingPolicy {

    private static final String CALLBACKS = "perCallCallbacks";
    private static final String OPTION = "policy." + CALLBACKS;

    private RecordingPolicy() {
    }

    /** Merge and verify need only the recording policy. Older builds send no policy for these commands. */
    static SortedMap<String, String> toolchain(StrictObject request) {
        SortedMap<String, String> toolchain = request.stringMap("toolchain");
        StrictObject policy = new StrictObject(request.takeOrDefault("policy", Map.of()), "policy");
        bind(policy, toolchain);
        policy.end();
        return toolchain;
    }

    /** Keep an empty list compatible with recordings made before the option existed. */
    static void bind(StrictObject policy, SortedMap<String, String> toolchain) {
        Object value = policy.takeOrDefault(CALLBACKS, List.of());
        if (!(value instanceof List<?> entries)) {
            throw new ConfigurationException(OPTION, "Expected a list of callbacks, got '" + value + "'.");
        }
        SortedSet<String> names = new TreeSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof String name) || !valid(name)) {
                throw new ConfigurationException(OPTION, "Invalid callback '" + entry
                        + "'. Give a binary type name and a method name or *, for example a.b.Type.method or a.b.Type.*.");
            }
            names.add(name);
        }
        if (toolchain.containsKey(OPTION)) {
            throw new ConfigurationException(OPTION, "The engine reserves the toolchain key " + OPTION + ".");
        }
        if (!names.isEmpty()) {
            toolchain.put(OPTION, Digests.sha256(CanonicalJson.write(names)));
        }
    }

    private static boolean valid(String entry) {
        int dot = entry.lastIndexOf('.');
        if (dot <= 0 || entry.codePoints().anyMatch(Character::isIdentifierIgnorable)) {
            return false;
        }
        String method = entry.substring(dot + 1);
        return SourceVersion.isName(entry.substring(0, dot), SourceVersion.RELEASE_21)
                && (method.equals("*") || SourceVersion.isName(method, SourceVersion.RELEASE_21));
    }
}
