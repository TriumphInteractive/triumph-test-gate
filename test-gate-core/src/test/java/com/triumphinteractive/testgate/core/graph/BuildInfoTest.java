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

    @Test
    void lineWithTheTimeIsLeftOutWithItsLineEnding() {
        assertEquals("build.artifact=demo\r\nbuild.version=1\r\n",
                withoutTime("build.artifact=demo\r\nbuild.time=2026-01-01T10\\:00\\:00Z\r\nbuild.version=1\r\n"));
        assertEquals("build.artifact=demo\nbuild.version=1\n",
                withoutTime("build.artifact=demo\nbuild.time=2026-01-01T10\\:00\\:00Z\nbuild.version=1\n"));
        assertEquals("build.version=1\n", withoutTime("build.version=1\nbuild.time=1"), "without a line ending");
        assertEquals("", withoutTime("build.time=1\n"));
        assertEquals("", withoutTime(""));
        assertEquals("\n\n", withoutTime("\nbuild.time=\n\n"));
    }

    @Test
    void everyOtherLineStays() {
        for (String line : new String[] {"build.timeout=1", " build.time=1", "build.time:1", "build.time 1",
                "build.time", "Build.time=1", "other.build.time=1", "#build.time=1", "build.time\\=1"}) {
            assertEquals("a=1\n" + line + "\nb=2\n", withoutTime("a=1\n" + line + "\nb=2\n"), line);
        }
        // Only line feeds end a line here. Without one, the file is one line that begins in another way.
        assertEquals("a=1\rbuild.time=1\rb=2", withoutTime("a=1\rbuild.time=1\rb=2"));
    }

    @Test
    void restOfAnotherEntryStays() {
        assertEquals("a=1 \\\nbuild.time=1\nb=2\n", withoutTime("a=1 \\\nbuild.time=1\nb=2\n"));
        assertEquals("a=1 \\\r\nbuild.time=1\r\n", withoutTime("a=1 \\\r\nbuild.time=1\r\n"));
        // Fewer lines are left out than could be: two backslashes are one in the value, and the entry ends there.
        assertEquals("a=1 \\\\\nbuild.time=1\n", withoutTime("a=1 \\\\\nbuild.time=1\n"));
        assertEquals("a=1 \\\n\\\nbuild.time=1\n", withoutTime("a=1 \\\n\\\nbuild.time=1\nbuild.time=2\n"));
    }

    @Test
    void commentWithTheDateOfPropertiesIsLeftOut() {
        String date = "#" + new Date(0);
        assertEquals("#Properties\na=1\n", withoutTime("#Properties\n" + date + "\na=1\n"));
        assertEquals("#Properties\r\na=1\r\n", withoutTime("#Properties\r\n" + date + "\r\na=1\r\n"));
        assertEquals("a=1\n", withoutTime("#Fri Dec 25 12:40:17 GMT+01:00 2026\na=1\n"));
        for (String line : new String[] {"#Properties", date + " ", " " + date, date.substring(1),
                "!" + date.substring(1), "#Fri Dec 25 2026", "#fri dec 25 12:40:17 CET 2026",
                "#2026-12-25T12:40:17Z"}) {
            assertEquals(line + "\na=1\n", withoutTime(line + "\na=1\n"), line);
        }
    }

    @Test
    void contentOfTheFileIsThatOfItsOtherLines() throws IOException {
        String first = "build.name=demo\nbuild.time=1\n";
        String second = "build.name=demo\nbuild.time=2\n";
        Path info = Files.createDirectories(temp.resolve("META-INF")).resolve("build-info.properties");
        Path other = temp.resolve("META-INF/other.properties");
        FileContent infoFirst = FileContent.of(Files.writeString(info, first));
        FileContent otherFirst = FileContent.of(Files.writeString(other, first));
        assertEquals(infoFirst, FileContent.of(Files.writeString(info, second)));
        assertNotEquals(otherFirst, FileContent.of(Files.writeString(other, second)));
        assertEquals(infoFirst, FileContent.of(Files.writeString(other, "build.name=demo\n")));
        assertNotEquals(infoFirst, FileContent.of(Files.writeString(info, "build.name=other\nbuild.time=1\n")));
        // A file of this size is none that a build writes with its time.
        String large = "build.name=" + "x".repeat(BuildInfo.MAX_SIZE - 25) + "\n";
        assertEquals(FileContent.of(Files.writeString(info, large + "build.time=1\n")),
                FileContent.of(Files.writeString(info, large + "build.time=2\n")), "of the largest size");
        assertNotEquals(FileContent.of(Files.writeString(info, large + "build.time=10\n")),
                FileContent.of(Files.writeString(info, large + "build.time=20\n")), "one byte more");
        assertEquals(FileContent.of(Files.writeString(other, large + "build.time=10\n")),
                FileContent.of(Files.writeString(info, large + "build.time=10\n")), "all bytes count");
        // The line ending of the file is that of the lines that count.
        assertEquals(LineEnding.CRLF, FileContent.of(Files.writeString(info, "build.name=demo\r\nbuild.time=1\n"))
                .ending());
    }
}
