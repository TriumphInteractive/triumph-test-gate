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
        writeText(file, text(document));
    }

    static String text(Map<String, ?> document) {
        return JsonOutput.prettyPrint(JsonOutput.toJson(document)) + "\n";
    }

    static void writeText(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    public static Map<?, ?> read(File file) {
        return parse(file, readText(file));
    }

    static String readText(File file) {
        try {
            return Files.readString(file.toPath());
        } catch (IOException e) {
            throw new GradleException("The test gate cannot read " + file, e);
        }
    }

    /** @param file where the text is from, for the message */
    static Map<?, ?> parse(File file, String text) {
        try {
            if (new JsonSlurper().parseText(text) instanceof Map<?, ?> map) {
                return map;
            }
        } catch (JsonException | IllegalArgumentException e) {
            throw new GradleException("The test gate cannot read " + file, e);
        }
        throw new GradleException("Not a JSON object: " + file);
    }

    public static String path(File file) {
        return file.toPath().toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
    }
}
