package com.triumphinteractive.testgate.core.json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The content of a file as it was read once. What is parsed and what is hashed are then the same bytes, also if
 * something replaces the file in between.
 */
public final class Snapshot {

    private final Path file;
    private final byte[] content;

    private Snapshot(Path file, byte[] content) {
        this.file = file;
        this.content = content;
    }

    public static Snapshot read(Path file) throws IOException {
        try {
            return new Snapshot(file, Files.readAllBytes(file));
        } catch (IOException e) {
            // The message of the operating system can lack the path, for example for a locked file.
            throw new IOException("Cannot read " + file + " (" + e + ").", e);
        }
    }

    public Path file() {
        return file;
    }

    public String sha256() {
        return Digests.sha256(content);
    }

    /** @throws JsonException if the content is not UTF-8 */
    public String text() {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            throw new JsonException("Not valid UTF-8: " + file);
        }
    }

    /** @throws JsonException if the content is not a JSON object */
    public Map<String, Object> json() {
        return CanonicalJson.parseObject(text());
    }
}
