package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.SortedMap;

/** Conversions that several commands need when they read their request. */
final class Request {

    static final int SCHEMA_VERSION = 1;

    private Request() {
    }

    static ProjectLayout project(StrictObject request) {
        StrictObject in = request.object("project");
        ProjectLayout layout = new ProjectLayout(path(in, "repoRoot"), path(in, "projectDir"),
                paths(in, "mainClassDirs"), in.map("testClassDirs", Request::paths), paths(in, "mainSourceDirs"),
                paths(in, "testSourceDirs"), paths(in, "mainResourceDirs"), paths(in, "testResourceDirs"),
                in.set("adapters"), optionalPaths(in, "dependencyClassDirs"));
        in.end();
        return layout;
    }

    static Path path(StrictObject in, String member) {
        return path(in.string(member), member);
    }

    static Path nullablePath(StrictObject in, String member) {
        String value = in.nullableString(member);
        return value == null ? null : path(value, member);
    }

    static List<Path> paths(StrictObject in, String member) {
        return paths(in.take(member), member);
    }

    /** Empty if the member is missing. */
    static List<Path> optionalPaths(StrictObject in, String member) {
        return in.has(member) ? paths(in, member) : List.of();
    }

    static SortedMap<String, Path> pathMap(StrictObject in, String member) {
        return in.map(member, (value, key) -> path(CanonicalJson.string(value, key), member));
    }

    static List<Path> paths(Object value, String name) {
        return CanonicalJson.strings(value, name).stream().map(item -> path(item, name)).toList();
    }

    private static Path path(String value, String name) {
        try {
            Path path = Path.of(value);
            if (path.isAbsolute()) {
                return path.normalize();
            }
        } catch (InvalidPathException e) {
            throw new JsonException("'" + name + "' is not a valid path: " + value);
        }
        throw new JsonException("'" + name + "' must be an absolute path: " + value);
    }
}
