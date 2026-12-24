package com.triumphinteractive.testgate.gradle;

import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/** Removes the kill-switch and records why. */
@UntrackedTask(because = "Changes durable state")
public abstract class TestGateClearKillSwitch extends EngineTask {

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    // Optional for Gradle, so that the message below can say what is missing.
    @Input
    @Optional
    @Option(option = "reason", description = "Why it is safe to select tests again. Goes to the audit log.")
    public abstract Property<String> getReason();

    @TaskAction
    void clear() {
        if (getReason().getOrElse("").isBlank()) {
            throw new GradleException("testGateClearKillSwitch needs --reason \"what was wrong and how it was fixed\".");
        }
        runEngine("clear-killswitch", Map.of(
                "killSwitch", path(getKillSwitch()),
                "reason", getReason().get(),
                "auditLog", path(getAuditLog())));
    }
}
