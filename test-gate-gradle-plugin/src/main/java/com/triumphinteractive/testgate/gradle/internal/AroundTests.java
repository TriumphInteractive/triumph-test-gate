package com.triumphinteractive.testgate.gradle.internal;

import java.util.List;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.tasks.testing.Test;

/**
 * Puts actions of the test gate directly around the action of Gradle that runs the tests. A {@code doFirst} and a
 * {@code doLast} of ours would be the outermost actions only until someone else adds one: a plugin can then narrow the
 * task after our first look and widen it again before our last one. By their place in the list, nothing runs between
 * our checks and the tests.
 */
final class AroundTests {

    // Actions of doFirst and doLast are classes of AbstractTask. What Gradle makes of a @TaskAction method is here.
    private static final String OWN_ACTIONS = "org.gradle.api.internal.project.taskfactory.";

    private AroundTests() {
    }

    static void add(Test test, Action<Task> before, Action<Task> after) {
        List<Action<? super Task>> actions = test.getActions();
        int own = -1;
        for (int i = 0; i < actions.size(); i++) {
            if (actions.get(i).getClass().getName().startsWith(OWN_ACTIONS)) {
                if (own >= 0) {
                    own = -1;
                    break;
                }
                own = i;
            }
        }
        if (own < 0) {
            // Rather no gate than one that cannot tell what ran between its checks and the tests.
            throw new GradleException("The test gate cannot find the one action of Gradle that runs the tests of "
                    + test.getPath() + ". This version of Gradle, or a plugin that replaces the actions of the task, "
                    + "is not supported.");
        }
        actions.add(own + 1, after);
        actions.add(own, before);
    }
}
