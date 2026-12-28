package com.triumphinteractive.testgate.gradle;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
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

    /** Settings of the task that decide which tests it finds. */
    @Input
    public abstract MapProperty<String, String> getDiscovery();

    /** Names for the info log only. Never copy their values. */
    @Internal
    public abstract SetProperty<String> getUncomparedSystemProperties();

    /** The system properties of the task for the JUnit Platform. */
    @Input
    public abstract MapProperty<String, String> getJunitSystemProperties();

    /**
     * The JVM arguments of the task that can set a property of the JUnit Platform or that name an argument file. The
     * file is read when a task of the gate runs, not when the build is configured: another task may write it.
     */
    @Input
    public abstract ListProperty<String> getJunitArguments();

    /** Where the test JVM starts. A relative name of an argument file refers to it. */
    @Internal
    public abstract DirectoryProperty getWorkingDirectory();

    /** The setting for which Gradle fails the task if it finds no test, or an empty text. */
    @Internal
    public abstract Property<String> getFailsWithoutTests();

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

    /**
     * The test owners (section 9 of the contract): every result of the task with the test class
     * that ran it. Written after the tests of the task, directly before the marker and with its id.
     */
    @Internal
    public abstract RegularFileProperty getTestOwners();

    /** Written after the task has run. Holds the id of the plan or of the recording that the task followed. */
    @Internal
    public abstract RegularFileProperty getExecutionMarker();

    @Nested
    public abstract Property<JavaLauncher> getJavaLauncher();
}
