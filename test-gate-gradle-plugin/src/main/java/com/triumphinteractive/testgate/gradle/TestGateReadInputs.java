package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.TaskInputs;
import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Tells the plan of another project what the tasks of this project read. The plan cannot look itself: see
 * {@link TaskInputs}.
 */
@UntrackedTask(because = "Its result is for the plan of the same build")
public abstract class TestGateReadInputs extends DefaultTask {

    /** Not present if no task of this project can run before a test. */
    @Internal
    public abstract Property<TaskInputs> getTaskInputs();

    @Internal
    public abstract Property<String> getProjectPath();

    @Internal
    public abstract Property<CurrentBuild> getCurrentBuild();

    @TaskAction
    void look() {
        if (getTaskInputs().isPresent()) {
            CurrentBuild build = getCurrentBuild().get();
            build.inputsSeen(getProjectPath().get(), getTaskInputs().get().look(build.reads()));
        }
    }
}
