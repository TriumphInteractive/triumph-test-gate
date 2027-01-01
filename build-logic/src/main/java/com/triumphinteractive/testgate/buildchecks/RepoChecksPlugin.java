package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.UntrackedTask;

/** Registers cross-platform Gradle repository check tasks (dashes, languages, and Maven Central availability). */
public final class RepoChecksPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        TaskProvider<CheckDashesTask> checkDashes = project.getTasks().register("checkDashes", CheckDashesTask.class,
                task -> {
                    task.setGroup("verification");
                    task.setDescription("Rejects em dashes, en dashes, and HTML dash entities across the repository.");
                    task.getRepository().set(project.getLayout().getProjectDirectory());
                });

        TaskProvider<CheckLanguagesTask> checkLanguages = project.getTasks().register("checkLanguages",
                CheckLanguagesTask.class, task -> {
                    task.setGroup("verification");
                    task.setDescription("Rejects non-JVM/Groovy/Gradle files below test-gate-*/ and build-logic/.");
                    task.getRepository().set(project.getLayout().getProjectDirectory());
                });

        project.getTasks().register("checkCentral", CheckCentralTask.class, task -> {
            task.setGroup("publishing");
            task.setDescription("Checks that all published modules and plugin POM dependencies resolve on Maven Central.");
            task.getRepositoryUrl().convention(CentralChecker.DEFAULT_REPOSITORY_URL);
        });

        TaskProvider<?> checkBuildLogic = project.getTasks().register("checkBuildLogic", task -> {
            task.setGroup("verification");
            task.setDescription("Runs the unit tests for the repository check tasks in build-logic.");
            task.dependsOn(project.getGradle().includedBuild("build-logic").task(":check"));
        });

        TaskProvider<?> checkRepo = project.getTasks().register("checkRepo", task -> {
            task.setGroup("verification");
            task.setDescription("Runs all repository checks (checkBuildLogic, checkDashes, checkLanguages).");
            task.dependsOn(checkBuildLogic, checkDashes, checkLanguages);
        });

        project.getPlugins().withId("base", ignored ->
                project.getTasks().named("check").configure(check -> check.dependsOn(checkRepo)));
    }

    /** Fails when any tracked or unignored text file contains a prohibited dash or HTML dash entity. */
    @UntrackedTask(because = "Scans tracked and unignored files in the Git working tree")
    public abstract static class CheckDashesTask extends DefaultTask {

        @Internal
        public abstract DirectoryProperty getRepository();

        @TaskAction
        public void check() {
            try {
                getLogger().lifecycle(DashChecker.check(getRepository().get().getAsFile().toPath()));
            } catch (IOException | IllegalStateException e) {
                throw new GradleException(e.getMessage(), e);
            }
        }
    }

    /** Fails when any module, fixture, or build-logic directory contains a forbidden language file. */
    @UntrackedTask(because = "Scans tracked and unignored files in the Git working tree")
    public abstract static class CheckLanguagesTask extends DefaultTask {

        @Internal
        public abstract DirectoryProperty getRepository();

        @TaskAction
        public void check() {
            try {
                getLogger().lifecycle(LanguageChecker.check(getRepository().get().getAsFile().toPath()));
            } catch (IOException | IllegalStateException e) {
                throw new GradleException(e.getMessage(), e);
            }
        }
    }

    /** Fails when any published module or plugin POM dependency is missing from Maven Central. */
    @UntrackedTask(because = "Queries Maven Central over the network")
    public abstract static class CheckCentralTask extends DefaultTask {

        @Input
        public abstract Property<String> getGroupId();

        @Input
        public abstract Property<String> getPublishedVersion();

        @Input
        public abstract SetProperty<String> getModules();

        @InputFile
        @PathSensitive(PathSensitivity.NONE)
        public abstract RegularFileProperty getPluginPom();

        @Input
        public abstract Property<String> getRepositoryUrl();

        @TaskAction
        public void check() {
            try {
                List<String> lines = CentralChecker.checkPlugin(
                        getGroupId().get(),
                        getPublishedVersion().get(),
                        getModules().get(),
                        getPluginPom().get().getAsFile().toPath(),
                        getRepositoryUrl().get());
                lines.forEach(line -> getLogger().lifecycle(line));
            } catch (IOException | IllegalStateException e) {
                throw new GradleException(e.getMessage(), e);
            }
        }
    }
}
