package com.triumphinteractive.testgate.gradle;

import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

/** Changes that escalate to a full run, in addition to the built-in rules. */
public abstract class AlwaysFullRunSpec {

    /** Globs relative to the root of the Git repository. */
    public abstract SetProperty<String> getPaths();

    /** Whether a change to code that ran while a framework context started escalates. Default: {@code true}. */
    public abstract Property<Boolean> getEscalateOnBootSetTouch();

    /**
     * Whether an edit to an existing test that does more than add tests escalates. Default: {@code false}: the tests that
     * the edit can affect run, and the gate warns about the edit.
     */
    public abstract Property<Boolean> getEnforceAppendOnlyTestEdits();

    public void paths(String... globs) {
        getPaths().addAll(globs);
    }
}
