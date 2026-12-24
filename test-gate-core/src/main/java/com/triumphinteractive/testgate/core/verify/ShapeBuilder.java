package com.triumphinteractive.testgate.core.verify;

/** Unambiguous text form of a syntax tree: two trees are equal exactly if their shapes are. */
final class ShapeBuilder {

    private final StringBuilder text = new StringBuilder();

    ShapeBuilder open(String kind) {
        text.append('(').append(kind);
        return this;
    }

    ShapeBuilder close() {
        text.append(')');
        return this;
    }

    ShapeBuilder property(String name) {
        text.append(' ').append(name).append('=');
        return this;
    }

    ShapeBuilder absent() {
        text.append('~');
        return this;
    }

    /** The length prefix keeps source text from imitating structure. */
    ShapeBuilder value(Object value) {
        String string = value.toString();
        text.append(value.getClass().getSimpleName()).append(':').append(string.length()).append(':').append(string);
        return this;
    }

    @Override
    public String toString() {
        return text.toString();
    }
}
