package com.triumphinteractive.testgate.runtime;

import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/** Writes the same canonical JSON as {@code CanonicalJson} of the core module, which must not be on a test class path. */
final class ShardJson {

    private static final String HEX = "0123456789abcdef";

    private ShardJson() {
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, 0);
        return out.append('\n').toString();
    }

    private static void write(Object value, StringBuilder out, int depth) {
        switch (value) {
            case String string -> quote(string, out);
            case Boolean bool -> out.append(bool.booleanValue());
            case Integer number -> out.append(number.intValue());
            case Long number -> out.append(number.longValue());
            case Map<?, ?> map -> {
                if (map.isEmpty()) {
                    out.append("{}");
                    return;
                }
                Map<String, Object> sorted = new TreeMap<>();
                map.forEach((key, item) -> sorted.put((String) key, item));
                char separator = '{';
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    line(out.append(separator), depth + 1);
                    quote(entry.getKey(), out);
                    out.append(": ");
                    write(entry.getValue(), out, depth + 1);
                    separator = ',';
                }
                line(out, depth);
                out.append('}');
            }
            case Collection<?> items -> {
                if (items.isEmpty()) {
                    out.append("[]");
                    return;
                }
                char separator = '[';
                for (Object item : items) {
                    line(out.append(separator), depth + 1);
                    write(item, out, depth + 1);
                    separator = ',';
                }
                line(out, depth);
                out.append(']');
            }
            default -> throw new IllegalArgumentException("Not a JSON value: " + value.getClass().getName());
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
                        out.append("\\u").append(HEX.charAt(c >> 12)).append(HEX.charAt((c >> 8) & 15))
                                .append(HEX.charAt((c >> 4) & 15)).append(HEX.charAt(c & 15));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
