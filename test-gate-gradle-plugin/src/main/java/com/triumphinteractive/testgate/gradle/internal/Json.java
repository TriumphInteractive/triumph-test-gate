package com.triumphinteractive.testgate.gradle.internal;

import groovy.json.JsonException;
import groovy.json.JsonOutput;
import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.gradle.api.GradleException;

/** JSON with the parser that Gradle ships. */
public final class Json {

    private Json() {
    }

    public static void write(Path file, Map<String, ?> document) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JsonOutput.prettyPrint(JsonOutput.toJson(document)) + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    public static Map<?, ?> read(File file) {
        try {
            if (new JsonSlurper().parseText(Files.readString(file.toPath())) instanceof Map<?, ?> map) {
                return map;
            }
        } catch (IOException | JsonException | IllegalArgumentException e) {
            throw new GradleException("The test gate cannot read " + file, e);
        }
        throw new GradleException("Not a JSON object: " + file);
    }

    public static String path(File file) {
        return file.toPath().toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
    }
}
