package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.gradle.api.Project;
import org.gradle.api.file.SourceDirectorySet;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.compile.AbstractCompile;
import org.gradle.api.tasks.testing.Test;

/** Finds class, source, and resource directories. Use only while Gradle configures the build. */
public final class SourceLayout {

    private static final String TEST_FIXTURES = "testFixtures";
    private static final String GRAILS_VIEW_PACKAGE = "org.grails.gradle.plugin.views.";

    private final Project project;
    private final Supplier<List<Test>> testTasks;
    private final Supplier<Boolean> grails;

    /** @param grails whether the project is a Grails project for the test gate */
    public SourceLayout(Project project, Supplier<List<Test>> testTasks, Supplier<Boolean> grails) {
        this.project = project;
        this.testTasks = testTasks;
        this.grails = grails;
    }

    public List<Object> mainClassesDirs() {
        List<Object> result = new ArrayList<>();
        for (SourceSet sourceSet : mainSourceSets()) {
            result.add(sourceSet.getOutput().getClassesDirs());
        }
        // Precompiled Grails views are not part of any source set. Their compilers are found by name, so that no
        // other compile task of the project is created for this: compileGroovyPages, compileWebappGroovyPages, and
        // one for each kind of view, such as compileGsonViews.
        if (grails.get()) {
            for (String name : new TreeSet<>(project.getTasks().withType(AbstractCompile.class).getNames())) {
                if (name.startsWith("compile") && (name.endsWith("GroovyPages") || name.endsWith("Views"))
                        && project.getTasks().getByName(name) instanceof AbstractCompile task
                        && isGrailsViewCompiler(task.getClass())) {
                    result.add(project.files(task.getDestinationDirectory()).builtBy(task));
                }
            }
        }
        return result;
    }

    public Set<File> mainSourceDirs() {
        return sourceDirs(mainSourceSets());
    }

    public Set<File> testSourceDirs() {
        return sourceDirs(testSourceSets());
    }

    public Set<File> mainResourceDirs() {
        return resourceDirs(mainSourceSets());
    }

    public Set<File> testResourceDirs() {
        return resourceDirs(testSourceSets());
    }

    /** {@code main}, and test fixtures: they contain no tests, but tests depend on them. */
    public List<SourceSet> mainSourceSets() {
        List<SourceSet> result = new ArrayList<>();
        for (SourceSet sourceSet : sourceSets()) {
            if (sourceSet.getName().equals(SourceSet.MAIN_SOURCE_SET_NAME)
                    || sourceSet.getName().equals(TEST_FIXTURES)) {
                result.add(sourceSet);
            }
        }
        return result;
    }

    public List<SourceSet> sourceSetsWithTests() {
        List<SourceSet> result = mainSourceSets();
        result.addAll(testSourceSets());
        return result;
    }

    // A source set is a test source set if a controlled task runs its classes. Files of other source sets are not
    // mapped, so the engine escalates when they change.
    private List<SourceSet> testSourceSets() {
        Set<File> testClasses = new TreeSet<>();
        for (Test task : testTasks.get()) {
            testClasses.addAll(task.getTestClassesDirs().getFiles());
        }
        List<SourceSet> main = mainSourceSets();
        List<SourceSet> result = new ArrayList<>();
        for (SourceSet sourceSet : sourceSets()) {
            if (!main.contains(sourceSet)
                    && sourceSet.getOutput().getClassesDirs().getFiles().stream().anyMatch(testClasses::contains)) {
                result.add(sourceSet);
            }
        }
        return result;
    }

    private Iterable<SourceSet> sourceSets() {
        SourceSetContainer sourceSets = project.getExtensions().findByType(SourceSetContainer.class);
        return sourceSets == null ? List.of() : sourceSets;
    }

    private static Set<File> sourceDirs(List<SourceSet> sourceSets) {
        Set<File> result = new TreeSet<>();
        for (SourceSet sourceSet : sourceSets) {
            result.addAll(sourceSet.getAllSource().getSrcDirs());
            if (sourceSet.getExtensions().findByName("kotlin") instanceof SourceDirectorySet kotlin) {
                result.addAll(kotlin.getSrcDirs());
            }
            result.removeAll(sourceSet.getResources().getSrcDirs());
        }
        return result;
    }

    private static Set<File> resourceDirs(List<SourceSet> sourceSets) {
        Set<File> result = new TreeSet<>();
        for (SourceSet sourceSet : sourceSets) {
            result.addAll(sourceSet.getResources().getSrcDirs());
        }
        return result;
    }

    // By name: the plugin must work without the Grails plugins on its class path.
    private static boolean isGrailsViewCompiler(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().startsWith(GRAILS_VIEW_PACKAGE)) {
                return true;
            }
        }
        return false;
    }
}
