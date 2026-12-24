package com.triumphinteractive.testgate.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** Where the recorded baseline is. Defaults to {@code .test-gate/baseline/} in the project directory. */
public abstract class BaselineSpec {

    public abstract RegularFileProperty getCoverageFile();

    public abstract RegularFileProperty getGraphFile();

    public abstract RegularFileProperty getReceiptFile();

    /** Whether a baseline without a valid seal escalates to a full run. Default: {@code true}. */
    public abstract Property<Boolean> getRequireSealed();
}
