package com.triumphinteractive.testgate.core.coverage;

import java.util.List;

/** The recording cannot become a baseline. */
public final class CoverageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> problems;

    public CoverageException(List<String> problems) {
        super("The recording is not usable: " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    /** All problems, sorted. */
    public List<String> problems() {
        return problems;
    }
}
