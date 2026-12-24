package com.triumphinteractive.testgate.gradle;

import java.util.List;
import org.gradle.api.Action;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Nested;

/** What is always run, and what may be ignored. */
public abstract class PolicySpec {

    @Nested
    public abstract AlwaysFullRunSpec getAlwaysFullRun();

    /** Test classes that are part of every selection. */
    public abstract SetProperty<String> getCanaries();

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
