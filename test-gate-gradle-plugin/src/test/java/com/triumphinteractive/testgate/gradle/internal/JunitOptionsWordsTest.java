package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What is kept of an argument file and of a variable that mention a {@code junit.*} property. The list goes into the
 * files of a run and into the baseline, so nothing of another option may be in it, and nothing that a short secret
 * could be guessed from. What can change the meaning of the junit options must still be a difference.
 */
class JunitOptionsWordsTest {

    private static final String OPTION = "-Djunit.jupiter.conditions.deactivate=NoCondition";

    @TempDir
    Path directory;

    private List<String> ofFile(String content) throws IOException {
        Files.writeString(directory.resolve("extra.args"), content);
        return JunitOptions.read(":test", Map.of(), List.of("@extra.args"), directory.toFile(), directory.toFile(),
                name -> null, false);
    }

    private List<String> ofVariable(String value) {
        return JunitOptions.read(":test", Map.of(), List.of(), directory.toFile(), directory.toFile(),
                name -> name.equals("JAVA_TOOL_OPTIONS") ? value : null, false);
    }

    @Test
    void nothingOfAnotherOptionOnTheLineIsKept() throws IOException {
        List<String> kept = ofFile(OPTION + " -Ddemo.password=synthetic-only\n-Dother.password=synthetic-too\n");

        assertEquals(List.of("file extra.args: " + OPTION), kept);
        // Another secret gives the same list, so there is no digest of it either.
        assertEquals(kept, ofFile(OPTION + " -Ddemo.password=another\n"));
        assertEquals(kept, ofFile("-Dfirst=1   " + OPTION + "\n"));
    }

    @Test
    void nothingOfAnotherOptionInAVariableIsKept() {
        List<String> kept = ofVariable("-Ddemo.password=synthetic-only " + OPTION);

        assertEquals(List.of("environment JAVA_TOOL_OPTIONS: " + OPTION), kept);
        assertEquals(kept, ofVariable(OPTION + " -Ddemo.password=another -Xmx1g"));
        assertNotEquals(kept, ofVariable(OPTION + "x"));
    }

    @Test
    void onlyTheCompleteLogicalArgumentCounts() throws IOException {
        String value = OPTION + ",  OtherCondition";
        List<String> expected = List.of("file extra.args: " + value);
        assertEquals(expected, ofFile("\"" + value + "\" -Dsecret=\"-Djunit.x=private\""));
        assertEquals(expected, ofFile("-Dtoken=private" + OPTION + " '" + value + "' # -Djunit.y=private"));
        assertEquals(expected, ofFile("\"" + OPTION + ",  \\\r\n   OtherCondition\""));
        assertNotEquals(expected, ofFile("\"" + OPTION + ", OtherCondition\""));
        assertEquals(List.of("environment JAVA_TOOL_OPTIONS: " + value),
                ofVariable("-Dtoken='a " + OPTION + "' \"" + value + "\""));
        assertEquals(List.of("jvmArgs: " + value), JunitOptions.read(":test", Map.of(),
                List.of("-Dsecret=" + OPTION, value), directory.toFile(), directory.toFile(), name -> null, false));
    }

    @Test
    void onlyAnOpenJ9TestLauncherUsesTheAdditionalVariables() {
        Map<String, String> env = Map.of("OPENJ9_JAVA_OPTIONS", "-Dsecret=private -Djunit.one=1",
                "IBM_JAVA_OPTIONS", "-Djunit.two=2 -Dsecret=private");
        assertEquals(List.of(), JunitOptions.read(":test", Map.of(), List.of(), directory.toFile(),
                directory.toFile(), env::get, false));
        assertEquals(List.of("environment OPENJ9_JAVA_OPTIONS: -Djunit.one=1",
                "environment IBM_JAVA_OPTIONS: -Djunit.two=2"), JunitOptions.read(":test", Map.of(), List.of(),
                directory.toFile(), directory.toFile(), env::get, true));
        for (String text : List.of("-Djunit.one='uncertain private'", "-Xoptionsfile=private")) {
            GradleException failure = assertThrows(GradleException.class, () -> JunitOptions.read(":test", Map.of(),
                    List.of(), directory.toFile(), directory.toFile(),
                    name -> name.equals("OPENJ9_JAVA_OPTIONS") ? text : null, true));
            assertTrue(failure.getMessage().contains("systemProperty"));
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test
    void aQuotedFileNameIsOneArgumentAndOptionsStayInOrder() throws IOException {
        Files.writeString(directory.resolve("extra options"), "-Djunit.x='a b'");
        assertEquals(List.of("file extra.args: -Djunit.x=one", "file extra options: -Djunit.x=a b",
                "file extra.args: -Djunit.x=two"),
                ofFile("-Djunit.x=one -XX:VMOptionsFile=\"extra options\" -Djunit.x=two"));
    }

    @Test
    void unreliableInputIsRefusedWithoutRepeatingIt() {
        for (String text : List.of("\"" + OPTION + "\n-Dtoken=private", OPTION + "#private",
                "-Dsecret=private\0 " + OPTION, "\"" + OPTION + " private\\")) {
            GradleException failure = assertThrows(GradleException.class, () -> ofFile(text));
            assertTrue(failure.getMessage().contains("systemProperty"));
            assertFalse(failure.getMessage().contains("private"));
        }
        GradleException environment = assertThrows(GradleException.class, () -> ofVariable(OPTION + " 'private"));
        assertTrue(environment.getMessage().contains("systemProperty"));
        assertFalse(environment.getMessage().contains("private"));
    }
}
