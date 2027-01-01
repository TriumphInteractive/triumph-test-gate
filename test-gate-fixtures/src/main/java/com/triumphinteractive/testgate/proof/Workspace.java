package com.triumphinteractive.testgate.proof;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * A standalone copy of a fixture in its own Git repository. The gate is on the only project of the fixture, or on the
 * project {@code app} of one with several projects.
 */
final class Workspace {

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final long TIMEOUT_MINUTES = 15;
    /** For each build of a fixture. */
    static final List<String> BUILD_OPTIONS = List.of("--console=plain", "--stacktrace", "--max-workers=2");

    private final Path root;
    private final Path dir;
    /** With the gate. */
    private final Path project;

    Workspace(Path root, Path dir) {
        this.root = root;
        this.dir = dir;
        this.project = Files.exists(dir.resolve("app/build.gradle")) ? dir.resolve("app") : dir;
    }

    Path file(String path) {
        return dir.resolve(path);
    }

    /** A file of the project with the gate, for example one that the gate or a test task writes. */
    Path projectFile(String path) {
        return project.resolve(path);
    }

    /** The path of a task of the project with the gate. */
    String task(String name) {
        return (project.equals(dir) ? ":" : ":app:") + name;
    }

    static Workspace fromFixture(Path root, String app, Path dir, Map<String, String> versions, String pluginVersion)
            throws IOException, InterruptedException {
        copy(root.resolve("test-gate-fixtures").resolve(app), dir, path -> {
            String name = path.getFileName().toString();
            return !name.equals("build") && !name.equals(".gradle");
        });
        Workspace workspace = new Workspace(root, dir);
        String adapter = app.startsWith("grails-") ? ".grails" : app.startsWith("spring-boot-") ? ".spring-boot" : "";
        String repository = "maven { url = '" + root.resolve("build/test-maven-repo").toUri() + "' }";

        Path settings = dir.resolve("settings.gradle");
        replaceFirst(settings, "repositories {", "repositories {\n        " + repository);
        Path build = workspace.projectFile("build.gradle");
        replaceFirst(build, "\nplugins {", "\nplugins {\n    id 'com.triumphinteractive.test-gate" + adapter + "' version '"
                + pluginVersion + "'");
        Files.writeString(build, "\nrepositories {\n    " + repository + "\n}\n", StandardOpenOption.APPEND);

        List<String> properties = new ArrayList<>(Files.readAllLines(dir.resolve("gradle.properties")));
        versions.forEach((key, value) -> properties.replaceAll(
                line -> line.startsWith(key + "=") ? key + "=" + value : line));
        properties.removeIf(line -> line.startsWith("org.gradle.jvmargs"));
        // Builds with equal options share their daemons, across checkouts too, and a daemon can end together with the
        // program that started it. An option of its own keeps a proof apart, for example -XX:ErrorFile=<file>. A system
        // property does not, because Gradle does not compare it.
        String options = System.getenv("TESTGATE_DAEMON_OPTIONS");
        properties.add("org.gradle.jvmargs=-Xmx1g" + (options == null ? "" : " " + options));
        properties.add("org.gradle.configuration-cache=true");
        Files.write(dir.resolve("gradle.properties"), properties);
        Files.writeString(dir.resolve(".gitignore"), "build/\n.gradle/\n.test-gate/\n");

        ThrowawayGit.init(dir);
        workspace.commit("Baseline");
        return workspace;
    }

    Workspace copyTo(Path target) throws IOException {
        copy(dir, target, path -> !path.getFileName().toString().equals(".gradle"));
        return new Workspace(root, target);
    }

    void reset() throws IOException, InterruptedException {
        git("reset", "-q", "--hard");
        git("clean", "-q", "-f", "-d");
        Files.deleteIfExists(projectFile(".test-gate/killswitch.json"));
    }

    void git(String... arguments) throws IOException, InterruptedException {
        ThrowawayGit.run(dir, arguments);
    }

    void commit(String message) throws IOException, InterruptedException {
        ThrowawayGit.commitAll(dir, message);
    }

    /** Runs Gradle and returns its exit code. The output goes to {@code log}. */
    int gradle(Path log, String... arguments) throws IOException, InterruptedException {
        return gradle(log, null, arguments);
    }

    /** @param environment all variables of the build, or null to inherit those of this process except its job summary */
    int gradle(Path log, Map<String, String> environment, String... arguments)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(
                root.resolve(WINDOWS ? "gradlew.bat" : "gradlew").toString(), "-p", dir.toString()));
        command.addAll(BUILD_OPTIONS);
        command.addAll(List.of(arguments));
        Files.createDirectories(log.getParent());
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        if (environment != null) {
            builder.environment().clear();
            builder.environment().putAll(environment);
        } else {
            builder.environment().remove("GITHUB_STEP_SUMMARY");
        }
        Process process = builder.start();
        process.getOutputStream().close();
        if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new IllegalStateException("Timed out, see " + log);
        }
        return process.exitValue();
    }

    /**
     * A small environment that is the same in every session of a user on a machine. Spring reads each variable as a
     * property, so an archived run must say which ones there were, and most of a session have no part in a build.
     *
     * @param variable finds the value of a variable, or null
     */
    static SortedMap<String, String> environment(UnaryOperator<String> variable) {
        String java = Objects.requireNonNull(variable.apply("JAVA_HOME"), "-PproofArchive needs JAVA_HOME");
        String gradle = variable.apply("GRADLE_USER_HOME");
        Path home = Path.of(System.getProperty("user.home"));
        SortedMap<String, String> result = new TreeMap<>();
        result.put("JAVA_HOME", java);
        result.put("GRADLE_USER_HOME", gradle == null ? home.resolve(".gradle").toString() : gradle);
        result.put("TZ", TimeZone.getDefault().getID());
        if (WINDOWS) {
            String system = Objects.requireNonNull(variable.apply("SystemRoot"), "SystemRoot is not set");
            String local = home + "\\AppData\\Local";
            result.put("SystemRoot", system);
            result.put("SystemDrive", system.substring(0, 2));
            result.put("ComSpec", system + "\\System32\\cmd.exe");
            result.put("PATH", java + "\\bin;" + system + "\\System32;" + system);
            result.put("PATHEXT", ".COM;.EXE;.BAT;.CMD");
            result.put("USERPROFILE", home.toString());
            result.put("APPDATA", home + "\\AppData\\Roaming");
            result.put("LOCALAPPDATA", local);
            result.put("TEMP", local + "\\Temp");
            result.put("TMP", local + "\\Temp");
        } else {
            result.put("PATH", java + "/bin:/usr/bin:/bin");
            result.put("HOME", home.toString());
            result.put("LANG", "C.UTF-8");
            result.put("TMPDIR", "/tmp");
        }
        return result;
    }

    private static void replaceFirst(Path file, String find, String replacement) throws IOException {
        String text = "\n" + Files.readString(file);
        int at = text.indexOf(find);
        if (at < 0) {
            throw new IllegalStateException("No '" + find.strip() + "' in " + file);
        }
        Files.writeString(file, (text.substring(0, at) + replacement + text.substring(at + find.length())).substring(1));
    }

    private static void copy(Path source, Path target, Predicate<Path> filter) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
                if (!filter.test(path)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(target.resolve(source.relativize(path).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                Files.copy(path, target.resolve(source.relativize(path).toString()));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void delete(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                try {
                    // Git marks its objects read-only, which blocks deletion on Windows.
                    path.toFile().setWritable(true);
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
