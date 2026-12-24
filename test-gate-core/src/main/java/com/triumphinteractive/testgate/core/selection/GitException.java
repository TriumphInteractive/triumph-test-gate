package com.triumphinteractive.testgate.core.selection;

/** Git is not available, or failed. */
public final class GitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public GitException(String message) {
        super(message);
    }
}
