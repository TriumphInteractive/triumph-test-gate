package com.triumphinteractive.testgate.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** Enables the {@code spring-boot} adapter. */
public abstract class TestGateSpringBootPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(TestGatePlugin.class);
        project.getExtensions().getByType(TestGateExtension.class).getAdapters().add("spring-boot");
    }
}
