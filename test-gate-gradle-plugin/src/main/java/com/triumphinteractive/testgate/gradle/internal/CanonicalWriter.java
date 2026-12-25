package com.triumphinteractive.testgate.gradle.internal;

import java.io.IOException;

/**
 * Writes canonical JSON (section 11 of the contract) as the engine does, without a tree of the document: two spaces for
 * a level, a line feed at the end, and the escapes of the engine. The caller names the members in their order; a
 * member out of order is an error, because the engine would not call the text canonical.
 */
final class CanonicalWriter {

    private static final String HEX = "0123456789abcdef";

    private final Appendable out;
    private int depth;
    /** The last member of the innermost open object, or null before its first one. */
    private String last;
    private boolean empty;

    CanonicalWriter(Appendable out) {
        this.out = out;
    }

    /** Writes the content of an object or of an element. */
    interface Content {

        void write() throws IOException;
    }

    /** Writes one element of an array. */
    interface Element<T> {

        void write(T element) throws IOException;
    }

    void object(Content members) throws IOException {
        String outer = last;
        last = null;
        block('{', '}', members);
        last = outer;
    }

    <T> void array(Iterable<T> elements, Element<T> element) throws IOException {
        String outer = last;
        block('[', ']', () -> {
            for (T each : elements) {
                next();
                element.write(each);
                empty = false;
            }
        });
        last = outer;
    }

    private void block(char start, char end, Content content) throws IOException {
        out.append(start);
        depth++;
        empty = true;
        content.write();
        depth--;
        if (!empty) {
            line();
        }
        out.append(end);
        // What contains this block has something now.
        empty = false;
    }

    /** Begins a member of the open object. Its value comes next. */
    CanonicalWriter member(String name) throws IOException {
        if (last != null && last.compareTo(name) >= 0) {
            throw new IllegalStateException("The member " + name + " comes after " + last);
        }
        next();
        string(name);
        out.append(": ");
        last = name;
        return this;
    }

    void number(int value) throws IOException {
        out.append(Integer.toString(value));
        empty = false;
    }

    void string(String value) throws IOException {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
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
        empty = false;
    }

    /** Ends the document. */
    void end() throws IOException {
        out.append('\n');
    }

    private void next() throws IOException {
        if (!empty) {
            out.append(',');
        }
        line();
    }

    private void line() throws IOException {
        out.append('\n');
        for (int i = 0; i < depth; i++) {
            out.append("  ");
        }
    }
}
