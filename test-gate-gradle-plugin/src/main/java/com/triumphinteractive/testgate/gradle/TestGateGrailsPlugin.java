package com.triumphinteractive.testgate.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** Enables the {@code grails} adapter. */
public abstract class TestGateGrailsPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(TestGateSpringBootPlugin.class);
        project.getExtensions().getByType(TestGateExtension.class).getAdapters().add("grails");
    }
}
