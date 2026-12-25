package com.triumphinteractive.testgate.core.json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonical JSON: object keys in UTF-16 order, two-space indentation, LF line ends, a final LF, and no floating
 * point numbers. Equal values always produce equal bytes, on every operating system.
 *
 * <p>Values are {@code Map<String, ?>}, {@code Collection<?>}, {@code String}, {@code Boolean}, {@code Integer},
 * {@code Long}, and {@code null}. Collections keep their iteration order: callers sort whatever has no meaningful
 * order. The parser returns {@code TreeMap}, {@code ArrayList}, {@code String}, {@code Boolean}, {@code Long}, and
 * {@code null}, and rejects duplicate keys, trailing content, and non-integer numbers.
 */
public final class CanonicalJson {

    private static final int MAX_DEPTH = 200;

    private CanonicalJson() {
    }

    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, 0);
        return out.append('\n').toString();
    }

    /** Writes through a temporary sibling file, so that a reader never sees a partial document. */
    public static void writeFile(Path file, Object value) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, write(value));
            replace(temporary, file);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Moves {@code source} over {@code target} in one step where the file system can. A plain move with replacement may
     * delete the target first, and a reader or a crash in that moment would find no file.
     */
    public static void replace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static Object parse(String text) {
        Parser parser = new Parser(text);
        Object value = parser.value(0);
        parser.end();
        return value;
    }

    public static Map<String, Object> parseObject(String text) {
        return object(parse(text), "document");
    }

    public static Map<String, Object> readFile(Path file) throws IOException {
        try {
            return parseObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(file)))
                    .toString());
        } catch (CharacterCodingException e) {
            throw new JsonException("Not valid UTF-8: " + file);
        }
    }

    // Typed access. Each method fails with a JsonException that names the field.

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value, String name) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw new JsonException("Expected an object for '" + name + "'");
    }

    @SuppressWarnings("unchecked")
    public static List<Object> array(Object value, String name) {
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        throw new JsonException("Expected an array for '" + name + "'");
    }

    public static String string(Object value, String name) {
        if (value instanceof String string) {
            return string;
        }
        throw new JsonException("Expected a string for '" + name + "'");
    }

    public static List<String> strings(Object value, String name) {
        List<String> result = new ArrayList<>();
        for (Object item : array(value, name)) {
            result.add(string(item, name));
        }
        return result;
    }

    public static boolean bool(Object value, String name) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new JsonException("Expected a boolean for '" + name + "'");
    }

    public static long number(Object value, String name) {
        if (value instanceof Long number) {
            return number;
        }
        throw new JsonException("Expected an integer for '" + name + "'");
    }

    private static void write(Object value, StringBuilder out, int depth) {
        switch (value) {
            case null -> out.append("null");
            case String string -> quote(string, out);
            case Boolean bool -> out.append(bool.booleanValue());
            case Integer number -> out.append(number.intValue());
            case Long number -> out.append(number.longValue());
            case Map<?, ?> map -> {
                TreeMap<String, Object> sorted = new TreeMap<>();
                map.forEach((key, item) -> sorted.put((String) key, item));
                if (sorted.isEmpty()) {
                    out.append("{}");
                    return;
                }
                out.append('{');
                String separator = "";
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    out.append(separator);
                    line(out, depth + 1);
                    quote(entry.getKey(), out);
                    out.append(": ");
                    write(entry.getValue(), out, depth + 1);
                    separator = ",";
                }
                line(out, depth);
                out.append('}');
            }
            case Collection<?> items -> {
                if (items.isEmpty()) {
                    out.append("[]");
                    return;
                }
                out.append('[');
                String separator = "";
                for (Object item : items) {
                    out.append(separator);
                    line(out, depth + 1);
                    write(item, out, depth + 1);
                    separator = ",";
                }
                line(out, depth);
                out.append(']');
            }
            default -> throw new IllegalArgumentException("Not a canonical JSON value: " + value.getClass().getName());
        }
    }

    private static void line(StringBuilder out, int depth) {
        out.append('\n').append("  ".repeat(depth));
    }

    private static void quote(String string, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c == 0x7f || Character.isSurrogate(c)) {
                        out.append("\\u").append("0123456789abcdef".charAt(c >> 12))
                                .append("0123456789abcdef".charAt((c >> 8) & 15))
                                .append("0123456789abcdef".charAt((c >> 4) & 15))
                                .append("0123456789abcdef".charAt(c & 15));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static final class Parser {

        private final String text;
        private int at;

        Parser(String text) {
            this.text = text;
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH) {
                throw error("Nesting is too deep");
            }
            skipSpace();
            char c = peek();
            return switch (c) {
                case '{' -> object(depth);
                case '[' -> array(depth);
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        void end() {
            skipSpace();
            if (at != text.length()) {
                throw error("Unexpected content after the document");
            }
        }

        private Map<String, Object> object(int depth) {
            Map<String, Object> result = new TreeMap<>();
            at++;
            skipSpace();
            if (peek() == '}') {
                at++;
                return result;
            }
            while (true) {
                skipSpace();
                if (peek() != '"') {
                    throw error("Expected a key");
                }
                String key = string();
                skipSpace();
                expect(':');
                Object value = value(depth + 1);
                if (result.containsKey(key)) {
                    throw error("Duplicate key '" + key + "'");
                }
                result.put(key, value);
                skipSpace();
                if (peek() == ',') {
                    at++;
                } else {
                    expect('}');
                    return result;
                }
            }
        }

        private List<Object> array(int depth) {
            List<Object> result = new ArrayList<>();
            at++;
            skipSpace();
            if (peek() == ']') {
                at++;
                return result;
            }
            while (true) {
                result.add(value(depth + 1));
                skipSpace();
                if (peek() == ',') {
                    at++;
                } else {
                    expect(']');
                    return result;
                }
            }
        }

        private String string() {
            StringBuilder out = new StringBuilder();
            at++;
            while (true) {
                char c = peek();
                at++;
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw error("Unescaped control character");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char escape = peek();
                at++;
                switch (escape) {
                    case '"', '\\', '/' -> out.append(escape);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = peek();
                            int digit = hex < 128 ? Character.digit(hex, 16) : -1;
                            if (digit < 0) {
                                throw error("Bad unicode escape");
                            }
                            code = code * 16 + digit;
                            at++;
                        }
                        out.append((char) code);
                    }
                    default -> throw error("Bad escape");
                }
            }
        }

        private Object literal(String word, Object value) {
            if (!text.startsWith(word, at)) {
                throw error("Unexpected token");
            }
            at += word.length();
            return value;
        }

        private Long number() {
            int start = at;
            if (peek() == '-') {
                at++;
            }
            int digits = at;
            while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
                at++;
            }
            if (at == digits || (at - digits > 1 && text.charAt(digits) == '0')) {
                throw error("Unexpected token");
            }
            if (at < text.length() && ".eE".indexOf(text.charAt(at)) >= 0) {
                throw error("Only integers are supported");
            }
            try {
                return Long.valueOf(text.substring(start, at));
            } catch (NumberFormatException e) {
                throw error("Integer is out of range");
            }
        }

        private void skipSpace() {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
        }

        private char peek() {
            if (at >= text.length()) {
                throw error("Unexpected end");
            }
            return text.charAt(at);
        }

        private void expect(char c) {
            if (peek() != c) {
                throw error("Expected '" + c + "'");
            }
            at++;
        }

        private JsonException error(String message) {
            return new JsonException(message + " at offset " + at);
        }
    }
}
