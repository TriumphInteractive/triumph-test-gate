package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildInfoTest {

    @TempDir
    Path temp;

    private static String withoutTime(String content) {
        return new String(BuildInfo.withoutTime(content.getBytes(StandardCharsets.ISO_8859_1)),
                StandardCharsets.ISO_8859_1);
    }

    @Test
    void onlyTheFileWithThisNameInThisDirectoryIsOne() {
        assertTrue(BuildInfo.is(Path.of("build", "bootBuildInfo", "META-INF", "build-info.properties")));
        assertTrue(BuildInfo.is(Path.of("META-INF", "build-info.properties")));
        assertFalse(BuildInfo.is(Path.of("build-info.properties")));
        assertFalse(BuildInfo.is(Path.of("a", "build-info.properties")));
        assertFalse(BuildInfo.is(Path.of("a", "meta-inf", "build-info.properties")), "also where case is ignored");
        assertFalse(BuildInfo.is(Path.of("a", "META-INF", "Build-Info.properties")));
        assertFalse(BuildInfo.is(Path.of("a", "META-INF", "b", "build-info.properties")));
        assertFalse(BuildInfo.is(Path.of("a", "META-INF", "build-info.properties", "b")));
        assertFalse(BuildInfo.is(Path.of("a", "META-INF", "git.properties")));
    }

    private static final String FIRST = "build.time=2026-01-01T10\\:00\\:00Z\n";
    private static final String SECOND = "build.time=2026-01-02T11\\:30\\:00.123456Z\n";

    @Test
    void onlyTheValueOfAStandaloneWriterTimestampIsNormalized() {
        for (String ending : new String[] {"\r\n", "\n"}) {
            String file = "build.name=demo\n" + FIRST + "build.version=1\n";
            assertEquals(withoutTime(file.replace("\n", ending)),
                    withoutTime(file.replace(FIRST, SECOND).replace("\n", ending)));
            assertNotEquals(withoutTime(file), withoutTime(file.replace(FIRST, "")));
            assertNotEquals(withoutTime(file), withoutTime(file.replace(FIRST, "build.time=\n")));
        }
    }

    @Test
    void fileOfAWriterCountsWithLineFeedsWhateverItsLineEndingIs() {
        String file = "build.name=demo\n" + FIRST + "build.version=1\n";
        String kept = "build.name=demo\nbuild.time=1970-01-01T00\\:00\\:00Z\nbuild.version=1\n";
        assertEquals(kept, withoutTime(file));
        assertEquals(kept, withoutTime(file.replace("\n", "\r\n")));
        assertEquals(kept, withoutTime(file.replace(FIRST, SECOND).replace("\n", "\r\n")));
        // Also without a time, as with excludes = ['time'].
        assertEquals("build.name=demo\n", withoutTime("build.name=demo\r\n"));
        // One line with another ending, and the file is none that a writer made.
        for (String mixed : new String[] {file.replaceFirst("\n", "\r\n"), file.replace("\n", "\r\n") + "a=1\n",
                file.replace("\n", "\r\n").replaceFirst("\r\n", "\r"), file.replace("\n", "\r\n") + "\r"}) {
            assertEquals(mixed, withoutTime(mixed), mixed);
        }
    }

    @Test
    void ambiguousFilesKeepEveryByte() {
        for (String file : new String[] {FIRST.strip(), FIRST + SECOND, FIRST.replace("\\:", ":"),
                FIRST.replace("01-01", "02-30"), FIRST.replace("Z", "Z "), FIRST.replace("Z", "Z\\uZZZZ"),
                FIRST.replace("Z", "Z\\") + "build.version=1\n", FIRST.replace("Z", "Z\rbuild.version=2\r#"),
                FIRST.replace("\n", "\r"), "a=1\\\n" + FIRST, FIRST + "b=2\\\nc=3\n", FIRST + "b=\\uZ\n",
                FIRST + "b=\\q\n", FIRST + "a=1\r\n", "build.time=1\n", "build.time=\n", "build.time:1\n",
                " " + FIRST, "#" + FIRST, "other." + FIRST, ""}) {
            assertEquals(file, withoutTime(file), file);
        }
        String manyEscapes = "build.name=" + "\\:".repeat(20000) + "\n";
        assertEquals(withoutTime(manyEscapes + FIRST), withoutTime(manyEscapes + SECOND));
    }

    @Test
    void commentWithTheDateOfPropertiesIsLeftOut() {
        String date = "#" + new Date(0);
        assertEquals("#Properties\na=1\n", withoutTime("#Properties\n" + date + "\na=1\n"));
        assertEquals("#Properties\na=1\n", withoutTime("#Properties\r\n" + date + "\r\na=1\r\n"));
        assertEquals("a=1\n", withoutTime("#Fri Dec 25 12:40:17 GMT+01:00 2026\na=1\n"));
        for (String line : new String[] {"#Properties", date + " ", " " + date, date.substring(1),
                "!" + date.substring(1), "#Fri Dec 25 2026", "#fri dec 25 12:40:17 CET 2026",
                "#2026-12-25T12:40:17Z"}) {
            assertEquals(line + "\na=1\n", withoutTime(line + "\na=1\n"), line);
        }
    }

    @Test
    void sizeLimitAppliesBeforeNormalization() throws IOException {
        Path info = Files.createDirectories(temp.resolve("META-INF")).resolve("build-info.properties");
        Path other = temp.resolve("META-INF/other.properties");
        String second = FIRST.replace("2026", "2027");
        String large = "build.name=" + "x".repeat(BuildInfo.MAX_SIZE - FIRST.length() - 12) + "\n";
        assertEquals(BuildInfo.MAX_SIZE, (large + FIRST).length());
        assertEquals(FileContent.of(Files.writeString(info, large + FIRST)),
                FileContent.of(Files.writeString(info, large + second)));
        assertNotEquals(FileContent.of(Files.writeString(info, large + FIRST + "\n")),
                FileContent.of(Files.writeString(info, large + second + "\n")));
        assertNotEquals(FileContent.of(Files.writeString(other, FIRST)), FileContent.of(Files.writeString(other, second)));
        assertEquals(FileContent.of(Files.writeString(other, FIRST.replace("2026-01-01T10", "1970-01-01T00"))),
                FileContent.of(Files.writeString(info, FIRST.replace("\n", "\r\n"))));
    }
}
