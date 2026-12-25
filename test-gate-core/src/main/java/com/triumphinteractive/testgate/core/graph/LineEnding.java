package com.triumphinteractive.testgate.core.graph;

/** The one kind of line ending that a text file has. */
public enum LineEnding {
    LF("lf"),
    CRLF("crlf");

    private final String label;

    LineEnding(String label) {
        this.label = label;
    }

    /** As Git and the documents of the gate write it. */
    public String label() {
        return label;
    }

    public LineEnding other() {
        return this == LF ? CRLF : LF;
    }
}
