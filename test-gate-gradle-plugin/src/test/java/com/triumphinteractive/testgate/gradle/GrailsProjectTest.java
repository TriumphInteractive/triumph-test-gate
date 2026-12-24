package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The directories that the real Grails Gradle plugins use. */
class GrailsProjectTest {

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(strings = "8.1.1")
    void describesAGrailsApplication(String grails) {
        TestProject project = new TestProject(directory);
        project.write("gradle.properties", "org.gradle.jvmargs=-Xmx1g\ngrailsVersion=" + grails + "\n");
        project.write("build.gradle", """
                buildscript {
                    repositories { gradlePluginPortal(); mavenCentral() }
                    dependencies { classpath "org.apache.grails:grails-gradle-plugins:$grailsVersion" }
                }
                plugins { id 'com.triumphinteractive.test-gate.grails' }
                apply plugin: 'groovy'
                apply plugin: 'org.apache.grails.gradle.grails-app'
                apply plugin: 'org.apache.grails.gradle.grails-gsp'
                repositories {
                    maven { url = uri("${rootDir}/stub/repo") }
                    mavenCentral()
                    maven { url = 'https://repo.gradle.org/gradle/libs-releases' }
                }
                dependencies {
                    implementation platform("org.apache.grails:grails-bom:$grailsVersion")
                    implementation 'org.apache.grails:grails-core-cli'
                    implementation 'org.apache.grails:grails-dependencies-starter-web'
                }
                """);
        project.write("grails-app/conf/application.yml", "grails:\n  profile: web\n");
        project.write("grails-app/init/demo/Application.groovy", """
                package demo
                import grails.boot.GrailsApp
                import grails.boot.config.GrailsAutoConfiguration
                class Application extends GrailsAutoConfiguration {
                    static void main(String[] args) { GrailsApp.run(Application, args) }
                }
                """);
        project.write("grails-app/controllers/demo/OrdersController.groovy", """
                package demo
                class OrdersController { def index() { [name: 'x'] } }
                """);
        project.write("grails-app/views/orders/index.gsp", "<html><body>${name}</body></html>\n");
        project.write("src/integration-test/groovy/demo/OrdersIntegrationSpec.groovy", """
                package demo
                class OrdersIntegrationSpec { }
                """);

        BuildResult result = project.run("testGateGraph");

        assertEquals(SUCCESS, result.task(":compileGroovyPages").getOutcome());
        Map<?, ?> layout = (Map<?, ?>) project.request("graph").get("project");
        String root = project.directory.toString().replace('\\', '/') + "/";
        List<String> mainClasses = relative(root, layout.get("mainClassDirs"));
        assertTrue(mainClasses.containsAll(List.of("build/classes/groovy/main", "build/gsp-classes/main")),
                mainClasses.toString());
        assertTrue(project.exists("build/gsp-classes/main/gsp/views.properties"));
        List<String> sources = relative(root, layout.get("mainSourceDirs"));
        assertTrue(sources.containsAll(List.of("grails-app/controllers", "grails-app/init", "src/main/groovy")),
                sources.toString());
        List<String> resources = relative(root, layout.get("mainResourceDirs"));
        assertTrue(resources.containsAll(List.of("grails-app/conf", "grails-app/views")), resources.toString());
        assertTrue(relative(root, layout.get("testSourceDirs")).contains("src/integration-test/groovy"),
                layout.toString());
        assertEquals(List.of("build/classes/groovy/integrationTest"),
                relative(root, ((Map<?, ?>) layout.get("testClassDirs")).get(":integrationTest")));
    }

    private static List<String> relative(String root, Object paths) {
        return ((List<?>) paths).stream().map(path -> ((String) path).replace(root, "")).toList();
    }
}
