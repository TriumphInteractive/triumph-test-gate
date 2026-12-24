package com.triumphinteractive.testgate.core.verify;

/** Ends a verification: the edit is not provably append-only. */
final class Rejection extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Rejection(String reason) {
        super(reason, null, false, false);
    }
}
