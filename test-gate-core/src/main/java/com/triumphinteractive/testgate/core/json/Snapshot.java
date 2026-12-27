package com.triumphinteractive.testgate.core.json;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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

    /**
     * The same content with the line endings that the gate writes. Git may convert them when it checks a file out,
     * and such a file is still the document that was written: a string of JSON never has a line break in it.
     */
    public Snapshot withUnixLineEndings() {
        int first = 0;
        while (first < content.length && content[first] != '\r') {
            first++;
        }
        if (first == content.length) {
            return this;
        }
        int length = 0;
        byte[] converted = new byte[content.length];
        for (int i = 0; i < content.length; i++) {
            if (content[i] != '\r' || i + 1 == content.length || content[i + 1] != '\n') {
                converted[length++] = content[i];
            }
        }
        return length == content.length ? this : new Snapshot(file, Arrays.copyOf(converted, length));
    }

    public Path file() {
        return file;
    }

    public String sha256() {
        return Digests.sha256(content);
    }

    /** Decode only as the parser consumes the same bytes that were hashed. */
    public Reader reader() {
        return new InputStreamReader(new ByteArrayInputStream(content), StandardCharsets.UTF_8.newDecoder());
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
