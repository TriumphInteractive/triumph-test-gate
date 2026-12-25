package com.triumphinteractive.testgate.gradle;

import org.gradle.api.Action;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Nested;

/** The {@code testGate} block of a build script. */
public abstract class TestGateExtension {

    /** {@code preflight}, {@code shadow}, or {@code authoritative}. Default: {@code authoritative}. */
    public abstract Property<String> getMode();

    /** Recorded for information only. The diff always starts at the baseline commit. Default: {@code origin/main}. */
    public abstract Property<String> getBaseRef();

    /** Names of the {@code Test} tasks that the gate controls. Default: all of them in this project. */
    public abstract SetProperty<String> getTestTasks();

    /**
     * Additional names in each participating Test task's systemProperties to compare with the baseline.
     * Values are stored in clear text and can appear in messages. Never include secrets. Default: none.
     * The gate always compares junit.* properties.
     */
    public abstract SetProperty<String> getComparedSystemProperties();

    /** Enabled framework adapters. The adapter plugins fill this in. */
    public abstract SetProperty<String> getAdapters();

    @Nested
    public abstract BaselineSpec getBaseline();

    @Nested
    public abstract PolicySpec getPolicy();

    @Nested
    public abstract ShadowSpec getShadow();

    public void baseline(Action<? super BaselineSpec> action) {
        action.execute(getBaseline());
    }

    public void policy(Action<? super PolicySpec> action) {
        action.execute(getPolicy());
    }

    public void shadow(Action<? super ShadowSpec> action) {
        action.execute(getShadow());
    }
}
