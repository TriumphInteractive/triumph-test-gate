package com.triumphinteractive.testgate.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;

/** What happens when a complete run finds a failure that the selection would have missed. */
public abstract class ShadowSpec {

    /** Default: {@code .test-gate/killswitch.json}. A file in the build directory would not survive {@code clean}. */
    public abstract RegularFileProperty getKillSwitchFile();

    /**
     * Default: next to the kill-switch, for example {@code .test-gate/killswitch-audit.log}. Under another name, the log
     * counts as a changed file that nothing knows, and escalates.
     */
    public abstract RegularFileProperty getAuditLogFile();

    /** Default: {@code true}. */
    public abstract Property<Boolean> getTripOnMissedFailure();

    /** Test classes whose failures are known to come from the environment and do not trip the kill-switch. */
    public abstract SetProperty<String> getInfrastructureFailures();
}
