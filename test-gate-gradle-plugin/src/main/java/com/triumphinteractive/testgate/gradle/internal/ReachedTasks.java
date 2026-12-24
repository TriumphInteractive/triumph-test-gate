package com.triumphinteractive.testgate.gradle.internal;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.specs.Spec;

/**
 * The tasks of this build that no condition skipped. Gradle asks the conditions of a task in order and stops at the first
 * one that skips it, and {@code enabled} is always the first. A condition that is added last is thus asked if and only
 * if the task runs, is up to date, comes from the build cache, or has no source.
 */
public abstract class ReachedTasks implements BuildService<BuildServiceParameters.None> {

    private final Set<String> paths = ConcurrentHashMap.newKeySet();

    public static void observe(Task task, Provider<ReachedTasks> service) {
        task.usesService(service);
        task.onlyIf("the test gate observes this task", new Observer(task.getPath(), service));
    }

    public boolean contains(String path) {
        return paths.contains(path);
    }

    private static final class Observer implements Spec<Task> {

        private final String path;
        private final Provider<ReachedTasks> service;

        Observer(String path, Provider<ReachedTasks> service) {
            this.path = path;
            this.service = service;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            service.get().paths.add(path);
            return true;
        }
    }
}
