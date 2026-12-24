package com.triumphinteractive.testgate.gradle.internal;

import java.util.List;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.invocation.Gradle;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * Baselines, kill-switches, and audit logs of all projects in the build. They share one repository, and the files of one
 * project must not count as a change in another one.
 */
public abstract class GateFiles implements BuildService<GateFiles.Parameters> {

    // Projects with different copies of the plugin cannot share the type. Each copy then knows its own projects.
    private static final String NAME = "testGateFiles" + System.identityHashCode(GateFiles.class);

    public interface Parameters extends BuildServiceParameters {

        ConfigurableFileCollection getFiles();
    }

    public static Provider<GateFiles> of(Gradle gradle) {
        return gradle.getSharedServices().registerIfAbsent(NAME, GateFiles.class, spec -> { });
    }

    /** Only while Gradle configures the build. */
    public static void add(Gradle gradle, List<Object> files) {
        // Isolated projects are configured in parallel, and may not call getByName.
        synchronized (GateFiles.class) {
            ((Parameters) gradle.getSharedServices().getRegistrations().findByName(NAME).getParameters())
                    .getFiles().from(files);
        }
    }
}
