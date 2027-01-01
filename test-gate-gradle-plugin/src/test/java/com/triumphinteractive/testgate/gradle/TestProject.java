package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;

/** A Gradle project in a temporary directory, with the stub engine and recorder in a repository of its own. */
final class TestProject {

    static final String VERSION = System.getProperty("testgate.version");
    static final String JUNIT = """
            repositories { mavenCentral() }
            dependencies {
                testImplementation platform('org.junit:junit-bom:%s')
                testImplementation 'org.junit.jupiter:junit-jupiter'
                testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
            }
            tasks.withType(Test).configureEach { useJUnitPlatform() }
            """.formatted(System.getProperty("testgate.junit"));

    final Path directory;
    private final Map<String, String> environment = childEnvironment(System.getenv());
    private String gradleVersion;
    private boolean configurationCache = true;
    private boolean publishedPlugin;

    TestProject(Path directory) {
        try {
            Files.createDirectories(directory.resolve(".git"));
            // Gradle reports real paths, and the temporary directory of Windows can be a short name.
            this.directory = directory.toRealPath();
            Path repository = Files.createDirectories(directory.resolve("stub/repo"));
            publish(repository, "test-gate-core", System.getProperty("testgate.stubEngine"));
            publish(repository, "test-gate-runtime", System.getProperty("testgate.stubRuntime"));
            Path empty = directory.resolve("stub/empty.jar");
            new java.util.jar.JarOutputStream(Files.newOutputStream(empty)).close();
            publish(repository, "test-gate-spring-boot", empty.toString());
            publish(repository, "test-gate-grails", empty.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        write("gradle.properties", "org.gradle.jvmargs=-Xmx512m\n");
        write("settings.gradle", """
                rootProject.name = 'sample'
                """);
    }

    /** An existing project that resolves the plugin and the real modules from the local repository. */
    static TestProject published(Path directory) throws IOException {
        return new TestProject(directory.toRealPath(), true);
    }

    private TestProject(Path directory, boolean publishedPlugin) {
        this.directory = directory;
        this.publishedPlugin = publishedPlugin;
    }

    /** Java project with two test classes and one production class. */
    static TestProject java(Path directory, String buildScript) {
        TestProject project = new TestProject(directory);
        project.build("id 'java-library'\nid 'com.triumphinteractive.test-gate'", JUNIT + buildScript);
        project.write("src/main/java/demo/Calculator.java", """
                package demo;
                public class Calculator {
                    public int add(int a, int b) { return a + b; }
                }
                """);
        project.test("test", "AlphaTest",
                "org.junit.jupiter.api.Assertions.assertEquals(3, new Calculator().add(1, 2));");
        project.test("test", "BetaTest", "");
        return project;
    }

    void build(String plugins, String script) {
        write("build.gradle", "plugins {\n" + plugins + "\n}\n"
                + "repositories { maven { url = uri(\"${rootDir}/stub/repo\") } }\n" + script);
    }

    void test(String sourceSet, String name, String body) {
        write("src/" + sourceSet + "/java/demo/" + name + ".java", """
                package demo;
                class %s {
                    @org.junit.jupiter.api.Test
                    void works() throws Exception { %s }
                }
                """.formatted(name, body));
    }

    void write(String path, String content) {
        try {
            Path file = directory.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void append(String path, String content) {
        write(path, read(path) + content);
    }

    String read(String path) {
        try {
            return Files.readString(directory.resolve(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    boolean exists(String path) {
        return Files.exists(directory.resolve(path));
    }

    /** Scripts the next plans of the stub engine. */
    void plan(Map<String, List<String>> selected) {
        write("stub/plan.json", CanonicalJson.write(Map.of("decision", "SCOPED", "selectedTests", selected)));
    }

    /** The last request that the engine got for a command. */
    Map<String, Object> request(String command) {
        return CanonicalJson.parseObject(read("build/stub/" + command + ".json"));
    }

    Map<String, Object> json(String path) {
        return CanonicalJson.parseObject(read(path));
    }

    /** Whether there is a receipt of a run that passed. */
    boolean passed() {
        return exists("build/test-gate/receipt.json")
                && "PASSED".equals(json("build/test-gate/receipt.json").get("outcome"));
    }

    /** Test classes with a report of a task. */
    Set<String> reports(String task) {
        Path reports = directory.resolve("build/test-results/" + task);
        Set<String> result = new TreeSet<>();
        if (Files.isDirectory(reports)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(reports, "TEST-*.xml")) {
                files.forEach(file -> result.add(file.getFileName().toString().replaceAll("^TEST-|\\.xml$", "")));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return result;
    }

    TestProject gradleVersion(String version) {
        gradleVersion = version;
        return this;
    }

    TestProject withoutConfigurationCache() {
        configurationCache = false;
        return this;
    }

    static Map<String, String> childEnvironment(Map<String, String> parent) {
        Map<String, String> child = new HashMap<>(parent);
        child.remove("GITHUB_STEP_SUMMARY");
        return child;
    }

    TestProject environment(String name, String value) {
        environment.put(name, value);
        return this;
    }

    BuildResult run(String... arguments) {
        BuildResult result = runner(arguments).build();
        // What is deprecated now is gone in the next major version of Gradle. Each warning names it. The summary that
        // Gradle prints otherwise is not there with --warning-mode=all.
        assertFalse(result.getOutput().contains("in Gradle 10"), result.getOutput());
        return result;
    }

    BuildResult fail(String... arguments) {
        return runner(arguments).buildAndFail();
    }

    /** Runs the build twice and checks that the second one starts from the configuration cache. */
    BuildResult runTwice(String... arguments) {
        run(arguments);
        BuildResult second = run(arguments);
        assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
        return second;
    }

    GradleRunner runner(String... arguments) {
        List<String> all = new ArrayList<>(List.of(arguments));
        // Without --stacktrace: what a test finds in the output is then what the user of a plain build reads.
        all.add("--warning-mode=all");
        if (configurationCache) {
            all.add("--configuration-cache");
        }
        GradleRunner runner = GradleRunner.create().withProjectDir(directory.toFile())
                .withTestKitDir(new File(System.getProperty("testgate.testKitDir")))
                .withArguments(all).withEnvironment(environment);
        if (!publishedPlugin) {
            runner.withPluginClasspath();
        }
        return gradleVersion == null ? runner : runner.withGradleVersion(gradleVersion);
    }

    private static void publish(Path repository, String module, String jar) throws IOException {
        String group = System.getProperty("testgate.group");
        Path target = Files.createDirectories(repository
                .resolve(group.replace('.', '/')).resolve(module).resolve(VERSION));
        Files.copy(Path.of(jar), target.resolve(module + "-" + VERSION + ".jar"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(target.resolve(module + "-" + VERSION + ".pom"), """
                <project><modelVersion>4.0.0</modelVersion>
                <groupId>%s</groupId><artifactId>%s</artifactId><version>%s</version></project>
                """.formatted(group, module, VERSION));
    }

    /** What Gradle says went wrong, for each failure of the build. A build without --stacktrace shows no more. */
    static String failure(BuildResult result) {
        String output = result.getOutput();
        StringBuilder failures = new StringBuilder();
        for (int start = output.indexOf("* What went wrong:"); start >= 0;
                start = output.indexOf("* What went wrong:", start + 1)) {
            int end = output.indexOf("* Try:", start);
            failures.append(output, start, end < 0 ? output.length() : end);
        }
        return failures.toString();
    }

    static List<String> names(List<?> paths) {
        return paths.stream().map(path -> ((String) path).replaceAll(".*/", "")).collect(Collectors.toList());
    }
}
