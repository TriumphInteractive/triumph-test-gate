package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Compare with the launcher of this test worker, without relying on the JVM that runs Gradle. */
class JunitOptionsLauncherTest {

    @Test
    void sameLogicalArgumentsAsTheLauncher(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("launcher.args"),
                "# -Djunit.ignored=no\n\"-Djunit.list=one, \\\r\n    two\" -Dsecret='-Djunit.hidden=no'\n"
                + "-Djunit.partial=left' and 'right -Djunit.escaped=\"one\\ttwo\\\"\" \n");
        Files.writeString(directory.resolve("vm.args"), "-Djunit.vm='one two' -Dtoken=private");
        List<String> options = List.of("@launcher.args", "-XX:VMOptionsFile=vm.args", "-Djunit.direct=one two");
        Map<String, String> variables = Map.of(
                "JAVA_TOOL_OPTIONS", "-Dsecret='a -Djunit.private=no' \"-Djunit.tool=one two\"",
                "JDK_JAVA_OPTIONS", "-Djunit.jdk='three four' -Dother=private",
                "_JAVA_OPTIONS", "-Djunit.last=left\" and \"right");

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(options);
        command.add("-cp");
        command.add(Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        command.add(Probe.class.getName());
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().putAll(variables);
        Process child = builder.start();
        String output = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, child.waitFor(), output);

        Properties actual = new Properties();
        try (var input = Files.newInputStream(directory.resolve("seen.properties"))) {
            actual.load(input);
        }
        Properties expected = new Properties();
        for (String option : JunitOptions.read(":test", Map.of(), options, directory.toFile(), directory.toFile(),
                variables::get, false)) {
            String[] pair = option.substring(option.indexOf(": -D") + 4).split("=", 2);
            expected.setProperty(pair[0], pair[1]);
        }
        assertEquals(actual, expected);
    }

    public static class Probe {
        public static void main(String[] args) throws IOException {
            Properties seen = new Properties();
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("junit.")) {
                    seen.setProperty(name, System.getProperty(name));
                }
            }
            try (var output = Files.newOutputStream(Path.of("seen.properties"))) {
                seen.store(output, null);
            }
        }
    }
}
