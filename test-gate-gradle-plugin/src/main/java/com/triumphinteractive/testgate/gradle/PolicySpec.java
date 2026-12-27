package com.triumphinteractive.testgate.gradle;

import java.util.List;
import org.gradle.api.Action;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Nested;

/** What is always run, and what may be ignored. */
public abstract class PolicySpec {

    @Nested
    public abstract AlwaysFullRunSpec getAlwaysFullRun();

    /**
     * What selects tests for a class of which only method bodies changed. {@code recorded}: the tests that ran the class
     * in the recording or refer to it themselves. {@code graph}: also every test that the static graph connects with it.
     * Default: {@code recorded}.
     */
    public abstract Property<String> getBodyChanges();

    /** Test classes that are part of every selection. */
    public abstract SetProperty<String> getCanaries();

    /**
     * Library contracts that call back on every use and never reuse the answer. Each entry is the binary
     * type name followed by a method name or *, for example a.b.Type.method or a.b.Type.*. Default: none.
     * Declaring a cached callback here can hide an affected test.
     */
    public abstract SetProperty<String> getPerCallCallbacks();

    /** Ids of built-in policy rules to turn off. */
    public abstract SetProperty<String> getDisabledRules();

    /** Globs of files that cannot affect any test, in addition to the built-in ones. */
    public abstract SetProperty<String> getIgnored();

    /** Test class to globs of the files that it reads. A change to one of them selects the test. */
    public abstract MapProperty<String, List<String>> getSourceReadingTests();

    public void alwaysFullRun(Action<? super AlwaysFullRunSpec> action) {
        action.execute(getAlwaysFullRun());
    }
}
