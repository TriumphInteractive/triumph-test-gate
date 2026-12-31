package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Everything that can change what the tests of a fixture do in a run without the gate, apart from the mutant and the
 * tasks. The libraries are not listed one by one: the build files name fixed versions from repositories that never
 * change a release. Neither is the plugin, which does nothing in such a run, nor the number of processors, because
 * {@link Workspace#BUILD_OPTIONS} fixes the workers. The live controls of a proof watch all three.
 */
final class Influences {

    /** A snapshot, {@code latest.release}, {@code 1.+}, or a range: the same text can mean another library tomorrow. */
    private static final Pattern MOVING_VERSION = Pattern.compile("-SNAPSHOT|latest\\.|[.:=]\\+"
            + "|[\\[\\](]\\h*(\\d[\\w.-]*)?\\h*,\\h*(\\d[\\w.-]*)?\\h*[\\[\\])]");
    /** Only names a file, and each proof has its own. Any other option for the daemons counts. */
    private static final Pattern CRASH_FILE = Pattern.compile("(?m)^(org\\.gradle\\.jvmargs=.*?) -XX:ErrorFile=\\S+");

    private Influences() {
    }

    /**
     * @param template    the prepared copy of the fixture, with the versions of the lane in its build files
     * @param environment all variables of the complete runs
     */
    static SortedMap<String, Object> of(Path root, Path template, String pluginVersion,
            Map<String, String> environment) throws IOException {
        // Gradle runs the tests of the fixtures with its own JVM if that has the version that they ask for.
        Path release = Path.of(environment.get("JAVA_HOME"), "release");
        if (!Files.exists(release) || !Files.readString(release).contains("JAVA_VERSION=\"21")) {
            throw new IllegalStateException("-PproofArchive needs a JAVA_HOME with Java 21, or nothing says which Java "
                    + "runs the tests of the fixture");
        }
        SortedMap<String, Object> result = new TreeMap<>();
        result.put("fixture", fixture(root, template, pluginVersion));
        result.put("buildOptions", Workspace.BUILD_OPTIONS);
        result.put("java", Files.readString(release));
        result.put("gradle", Digests.sha256(root.resolve("gradle/wrapper/gradle-wrapper.properties")));
        result.put("gradleOfTheUser", settingsOfTheUser(Path.of(environment.get("GRADLE_USER_HOME"))));
        result.put("system", List.of(System.getProperty("os.name"), System.getProperty("os.version"),
                System.getProperty("os.arch"), Locale.getDefault().toString(), System.getProperty("native.encoding")));
        result.put("environment", environment);
        return result;
    }

    /** Digests of all files of the fixture as it is built. The place of the checkout and our version do not matter. */
    private static SortedMap<String, Object> fixture(Path root, Path template, String pluginVersion)
            throws IOException {
        SortedMap<String, Object> result = new TreeMap<>();
        List<String> output = List.of(".git", "build", ".gradle", ".test-gate");
        try (Stream<Path> files = Files.walk(template)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = template.relativize(file);
                String name = relative.toString().replace('\\', '/');
                if (Stream.iterate(relative, Objects::nonNull, Path::getParent)
                        .anyMatch(path -> output.contains(path.getFileName().toString()))) {
                    continue;
                }
                if (!name.endsWith(".gradle") && !name.endsWith("gradle.properties")) {
                    result.put(name, Digests.sha256(file));
                    continue;
                }
                String text = Files.readString(file).replace(root.toUri().toString(), "<checkout>/")
                        .replace("' version '" + pluginVersion + "'", "' version '<plugin>'");
                text = CRASH_FILE.matcher(text).replaceAll("$1");
                if (MOVING_VERSION.matcher(text).find()) {
                    throw new IllegalStateException("-PproofArchive needs fixed versions, but " + name
                            + " has a snapshot, a dynamic version, or a range");
                }
                result.put(name, Digests.sha256(text));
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
