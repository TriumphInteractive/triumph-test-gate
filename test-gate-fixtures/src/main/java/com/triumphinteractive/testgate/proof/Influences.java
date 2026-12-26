package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Everything that can change what the tests of a fixture do in a run without the gate, apart from the mutant and the
 * tasks. The libraries are not listed one by one: the build files name fixed versions from repositories that never
 * change a release. Neither is the plugin, which does nothing in such a run. The live controls of a proof watch both.
 */
final class Influences {

    private Influences() {
    }

    /**
     * @param template    the prepared copy of the fixture, with the versions of the lane in its build files
     * @param environment the environment of the builds
     */
    static SortedMap<String, Object> of(Path root, Path template, String pluginVersion,
            Map<String, String> environment) throws IOException {
        String javaHome = environment.get("JAVA_HOME");
        Path release = javaHome == null ? null : Path.of(javaHome, "release");
        // Gradle runs the tests of the fixtures with its own JVM if that has the version that they ask for.
        if (release == null || !Files.exists(release)
                || !Files.readString(release).contains("JAVA_VERSION=\"21")) {
            throw new IllegalStateException("-PproofArchive needs a JAVA_HOME with Java 21, or nothing says which Java "
                    + "runs the tests of the fixture");
        }
        String gradleHome = environment.get("GRADLE_USER_HOME");
        Path user = gradleHome == null ? Path.of(System.getProperty("user.home"), ".gradle") : Path.of(gradleHome);

        SortedMap<String, Object> result = new TreeMap<>();
        result.put("fixture", fixture(root, template, pluginVersion));
        result.put("buildOptions", Workspace.BUILD_OPTIONS);
        result.put("java", Files.readString(release));
        result.put("gradle", Digests.sha256(root.resolve("gradle/wrapper/gradle-wrapper.properties")));
        result.put("gradleOfTheUser", settingsOfTheUser(user));
        result.put("system", new TreeMap<>(Map.of(
                "os", String.join(" ", System.getProperty("os.name"), System.getProperty("os.version"),
                        System.getProperty("os.arch")),
                "processors", Runtime.getRuntime().availableProcessors(),
                "locale", Locale.getDefault().toString(),
                "timeZone", TimeZone.getDefault().getID(),
                "encoding", System.getProperty("native.encoding"))));
        // Spring reads every variable as a property. Only digests, because a value can be a secret.
        SortedMap<String, Object> variables = new TreeMap<>();
        environment.forEach((name, value) -> {
            if (!name.startsWith("=") && !name.equals(Workspace.DAEMON_OPTIONS)) {
                variables.put(name, Digests.sha256(value.replace(root.toString(), "<checkout>")));
            }
        });
        result.put("environment", variables);
        return result;
    }

    /** Digests of all files of the fixture as it is built. The place of the checkout and our version do not matter. */
    private static SortedMap<String, Object> fixture(Path root, Path template, String pluginVersion)
            throws IOException {
        SortedMap<String, Object> result = new TreeMap<>();
        List<String> output = List.of(".git", "build", ".gradle", ".test-gate");
        List<String> prepared = List.of("settings.gradle", "build.gradle", "gradle.properties");
        String daemon = System.getenv(Workspace.DAEMON_OPTIONS);
        try (Stream<Path> files = Files.walk(template)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = template.relativize(file);
                String name = relative.toString().replace('\\', '/');
                if (output.contains(relative.getName(0).toString())) {
                    continue;
                }
                if (prepared.contains(name)) {
                    String text = Files.readString(file).replace(root.toUri().toString(), "<checkout>/")
                            .replace("' version '" + pluginVersion + "'", "' version '<plugin>'");
                    result.put(name, Digests.sha256(daemon == null ? text : text.replace(" " + daemon, "")));
                } else {
                    result.put(name, Digests.sha256(file));
                }
            }
        }
        return result;
    }

    private static SortedMap<String, Object> settingsOfTheUser(Path directory) throws IOException {
        SortedMap<String, Object> result = new TreeMap<>();
        for (String name : List.of("gradle.properties", "init.gradle", "init.gradle.kts", "init.d")) {
            Path start = directory.resolve(name);
            if (Files.exists(start)) {
                try (Stream<Path> files = Files.walk(start)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        result.put(directory.relativize(file).toString().replace('\\', '/'), Digests.sha256(file));
                    }
                }
            }
        }
        return result;
    }
}
