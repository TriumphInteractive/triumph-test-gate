package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.policy.ConfigurationException;

/** What decides about the tests for a class of which only method bodies changed ({@code policy.bodyChanges}). */
public enum BodyChanges {
    /** The tests that ran the class in the recording, or that refer to it themselves. See {@link RecordedUse}. */
    RECORDED("recorded"),
    /** Also every test that the static graph connects with the class, however long the chain is. */
    GRAPH("graph");

    public static final String OPTION = "policy.bodyChanges";

    private final String value;

    BodyChanges(String value) {
        this.value = value;
    }

    /** As the policy and {@code selection.json} write it. */
    public String value() {
        return value;
    }

    /** @throws ConfigurationException if there is no such value */
    public static BodyChanges of(String value) {
        for (BodyChanges choice : values()) {
            if (choice.value.equals(value)) {
                return choice;
            }
        }
        throw new ConfigurationException(OPTION, "'" + value + "' must be 'recorded' or 'graph'.");
    }
}
