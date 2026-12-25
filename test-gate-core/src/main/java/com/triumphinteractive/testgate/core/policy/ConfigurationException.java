package com.triumphinteractive.testgate.core.policy;

/** The build or the repository is set up in a way that the gate cannot work with. The user can correct it. */
public final class ConfigurationException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final String option;

    /** @param option the setting as the build script names it, for example {@code policy.canaries} */
    public ConfigurationException(String option, String message) {
        super(message);
        this.option = option;
    }

    public String option() {
        return option;
    }
}
