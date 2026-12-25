package com.triumphinteractive.testgate.core.coverage;

import java.util.List;

/** The test owners of a task are missing, malformed, of another run, or do not agree with its reports. */
public final class TestOwnersException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> problems;

    public TestOwnersException(List<String> problems) {
        super(String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    /** One sentence or more for each problem, with the remedy. */
    public List<String> problems() {
        return problems;
    }
}
