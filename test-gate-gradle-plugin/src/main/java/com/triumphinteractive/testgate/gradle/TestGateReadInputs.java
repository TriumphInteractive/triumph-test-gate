package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.TaskInputs;
import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Looks for the plan of another project what tasks of this project read. See {@link TaskInputs} for the reason. */
@UntrackedTask(because = "Its result is for the plan of the same build")
public abstract class TestGateReadInputs extends DefaultTask {

    /** Not present if no task of this project can run before a test. */
    @Internal
    public abstract Property<TaskInputs> getTaskInputs();

    @Internal
    public abstract Property<CurrentBuild> getCurrentBuild();

    @TaskAction
    void look() {
        if (getTaskInputs().isPresent()) {
            getTaskInputs().get().look(getCurrentBuild().get());
        }
    }
}
