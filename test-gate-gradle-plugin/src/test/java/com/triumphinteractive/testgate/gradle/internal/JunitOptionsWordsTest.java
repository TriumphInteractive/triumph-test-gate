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
                name -> null);
    }

    private List<String> ofVariable(String value) {
        return JunitOptions.read(":test", Map.of(), List.of(), directory.toFile(), directory.toFile(),
                name -> name.equals("JAVA_TOOL_OPTIONS") ? value : null);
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

    /** A comment sign or a quote before the option decides whether the JVM gets it. Their place in a word counts. */
    @Test
    void whatCanChangeTheMeaningOfTheOptionIsKeptWithoutTheTextAroundIt() throws IOException {
        assertEquals(List.of("file extra.args: # " + OPTION), ofFile("# " + OPTION + "\n"));
        assertEquals(List.of("file extra.args: #* " + OPTION), ofFile("#secret " + OPTION + "\n"));
        assertEquals(List.of("file extra.args: *#* " + OPTION), ofFile("sec#ret " + OPTION + "\n"));
        assertEquals(List.of("file extra.args: *\"* " + OPTION + "\""), ofFile("-Dsecret=\"a b " + OPTION + "\"\n"));
        assertEquals(List.of("file extra.args: *'* *\\*'"), ofFile("-Dsecret='a b\\c'\n" + OPTION + "\n").subList(0, 1));
        assertEquals(List.of("environment JAVA_TOOL_OPTIONS: *\"* *\" " + OPTION),
                ofVariable("-Dsecret=\"a b c\" " + OPTION));
    }

    /** A quoted text can go on in the next line, so a line with a quote is listed in a file that has such options. */
    @Test
    void aQuoteInAnotherLineOfTheFileIsADifference() throws IOException {
        assertEquals(List.of("file extra.args: *\"*", "file extra.args: " + OPTION + "\""),
                ofFile("-Dsecret=\"a\n" + OPTION + "\"\n-Dplain=1\n"));
        assertEquals(List.of(), ofFile("-Dsecret=\"a b\"\n# don't\n"));
    }

    @Test
    void anOptionThatGoesOnInTheNextLineIsRefused() throws IOException {
        GradleException refused = assertThrows(GradleException.class,
                () -> ofFile("\"-Dju\\\n  nit.jupiter.conditions.deactivate=* -Ddemo.password=synthetic-only\"\n"));

        assertTrue(refused.getMessage().contains("extra.args, which jvmArgs of :test names, has a junit.* option "
                + "that goes on in the next line"), refused.getMessage());
        assertFalse(refused.getMessage().contains("synthetic"), refused.getMessage());
        assertEquals(List.of(), ofFile("-Dpath=C:\\dir\\\n-Dother=1\n"));
    }
}
