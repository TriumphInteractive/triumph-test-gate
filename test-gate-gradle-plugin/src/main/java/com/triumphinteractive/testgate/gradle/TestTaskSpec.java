package com.triumphinteractive.testgate.gradle;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.jvm.toolchain.JavaLauncher;

/** The facts about one {@code Test} task that the engine needs. */
public abstract class TestTaskSpec {

    @Input
    public abstract Property<String> getPath();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getClassesDirs();

    /** Settings that decide which tests the task finds. */
    @Input
    public abstract MapProperty<String, String> getDiscovery();

    /** The class files that the task looks at. */
    @Internal
    public abstract ConfigurableFileCollection getCandidates();

    /** The class path of the task, in order. */
    @Internal
    public abstract ConfigurableFileCollection getClasspath();

    /** Where the task writes its reports. Other tasks may write there, too. */
    @Internal
    public abstract DirectoryProperty getJunitXml();

    /** Where the task puts copies of the reports of its tests directly after them. Nothing else writes there. */
    @Internal
    public abstract DirectoryProperty getOwnReports();

    /** Written after the task has run. Holds the id of the plan or of the recording that the task followed. */
    @Internal
    public abstract RegularFileProperty getExecutionMarker();

    @Nested
    public abstract Property<JavaLauncher> getJavaLauncher();
}
