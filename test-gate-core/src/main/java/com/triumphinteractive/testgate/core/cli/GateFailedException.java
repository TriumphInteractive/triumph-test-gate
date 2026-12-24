package com.triumphinteractive.testgate.core.cli;

import java.util.List;

/** The engine worked, and the answer is no. */
final class GateFailedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> reasons;

    GateFailedException(List<String> reasons) {
        super(String.join("\n", reasons));
        this.reasons = List.copyOf(reasons);
    }

    List<String> reasons() {
        return reasons;
    }
}
