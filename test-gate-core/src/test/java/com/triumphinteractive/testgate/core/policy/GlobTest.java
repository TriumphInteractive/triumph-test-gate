package com.triumphinteractive.testgate.core.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GlobTest {

    @ParameterizedTest
    @CsvSource({
        "build.gradle, build.gradle, true",
        "build.gradle, sub/build.gradle, false",
        "build.gradle, buildXgradle, false",
        "*.gradle, a.gradle, true",
        "*.gradle, a/b.gradle, false",
        "**/*.md, README.md, true",
        "**/*.md, a/b/c.md, true",
        "gradle/**, gradle/wrapper/x.jar, true",
        "gradle/**, gradle, true",
        "gradle/**, gradles/x, false",
        "a/**/b, a/b, true",
        "a/**/b, a/x/y/b, true",
        "a/**/b, a/xb, false",
        "**/db/**, src/db/V1.sql, true",
        "**/db/**, src/mydb/V1.sql, false",
        "src/**.sql, src/a/b.sql, true",
        "**/application*.yml, x/application-test.yml, true",
        "**/application*.yml, x/Application.yml, false",
        "**, any/thing, true"
    })
    void matches(String glob, String path, boolean expected) {
        assertEquals(expected, Glob.of(glob).matches(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "/abs", "./x", "dir/", "a//b", "*.{yml,yaml}", "a?", "[ab]", "a\\b", "!x"})
    void rejectsPatternsThatWouldSilentlyMatchNothing(String glob) {
        assertThrows(IllegalArgumentException.class, () -> Glob.of(glob));
    }
}
