package com.triumphinteractive.testgate.gradle.internal;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;

/**
 * Removes the receipt of the last gate run when a new one starts. A run that fails early, in a compiler for example,
 * never reaches a task of the gate, and the old receipt would look like the result of this run.
 */
public abstract class EarlierReceipt implements BuildService<EarlierReceipt.Parameters>, OperationCompletionListener {

    public interface Parameters extends BuildServiceParameters {

        RegularFileProperty getReceipt();
    }

    private boolean removed;

    /**
     * The end of the first task of the build, whatever it is and however it ends. A build from the configuration cache
     * has no earlier moment: it skips the code that runs when the task graph is ready.
     */
    @Override
    public void onFinish(FinishEvent event) {
        remove();
    }

    /** Only the first call of a build deletes, so that the receipt that this build writes stays. */
    public synchronized void remove() {
        if (!removed) {
            removed = true;
            RunFiles.delete(getParameters().getReceipt().get().getAsFile());
        }
    }
}
