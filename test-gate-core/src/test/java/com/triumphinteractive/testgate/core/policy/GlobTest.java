package com.triumphinteractive.testgate.core.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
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

    /**
     * The plugin checks the globs of the build script before the engine runs, and both must decide alike. The table is
     * the one that both are tested against.
     */
    @Test
    void acceptsAndRejectsWhatTheSharedTableSays() throws IOException {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of("../docs/glob-cases.json"));
        List<String> accepted = CanonicalJson.strings(cases.get("accepted"), "accepted");
        List<String> rejected = CanonicalJson.strings(cases.get("rejected"), "rejected");
        assertFalse(accepted.isEmpty() || rejected.isEmpty());
        for (String glob : accepted) {
            assertEquals(glob, Glob.of(glob).toString());
        }
        for (String glob : rejected) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> Glob.of(glob),
                    () -> "'" + glob + "' is accepted");
            assertTrue(failure.getMessage().startsWith("Glob '" + glob + "' "), failure.getMessage());
        }
    }

    /** Such a character takes two units of a string, and the two must stay together. */
    @Test
    void matchesCharactersOutsideOfTheBasicPlane() {
        String box = new String(Character.toChars(0x1F4E6));
        String other = new String(Character.toChars(0x1F4E7));
        assertTrue(Glob.of("docs/" + box + "/*.md").matches("docs/" + box + "/a.md"));
        assertTrue(Glob.of("**/" + box).matches("a/" + box));
        assertTrue(Glob.of(box + "*" + box).matches(box + "a" + box));
        assertFalse(Glob.of("docs/" + box).matches("docs/" + other));
        assertTrue(Glob.of("a.b/c+d").matches("a.b/c+d"));
        assertFalse(Glob.of("a.b/c+d").matches("axb/c+d"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "/abs", "./x", "dir/", "a//b", "*.{yml,yaml}", "a?", "[ab]", "a\\b", "!x"})
    void rejectsPatternsThatWouldSilentlyMatchNothing(String glob) {
        assertThrows(IllegalArgumentException.class, () -> Glob.of(glob));
    }
}
