package com.triumphinteractive.testgate.core.json;

/** Malformed JSON, or JSON that does not have the expected structure. Callers must fail closed. */
public final class JsonException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JsonException(String message) {
        super(message);
    }
}
