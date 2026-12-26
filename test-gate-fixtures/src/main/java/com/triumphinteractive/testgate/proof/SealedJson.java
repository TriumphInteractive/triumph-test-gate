package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Files that name the digest of their content, so that a damaged or incomplete one is never used. */
final class SealedJson {

    private SealedJson() {
    }

    static void write(Path file, Map<String, Object> content) throws IOException {
        CanonicalJson.writeFile(file, Map.of("content", content, "sha256", digest(content)));
    }

    /** @return the content, or null if there is no file or if it is not as it was written */
    static Map<String, Object> read(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            Map<String, Object> document = CanonicalJson.readFile(file);
            Map<String, Object> content = CanonicalJson.object(document.get("content"), "content");
            if (digest(content).equals(document.get("sha256"))) {
                return content;
            }
        } catch (JsonException e) {
            // Said below.
        }
        System.out.println("Not used, because it is damaged: " + file);
        return null;
    }

    static String digest(Object content) {
        return Digests.sha256(CanonicalJson.write(content));
    }
}
