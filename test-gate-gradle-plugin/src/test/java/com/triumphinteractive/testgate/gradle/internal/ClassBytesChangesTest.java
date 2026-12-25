package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClassBytesChangesTest {

    @TempDir
    Path directory;

    private Path write(String name, String content) throws IOException {
        Path file = directory.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    @Test
    void namesWhatChangedInEveryDirectory() throws IOException {
        write("main/demo/Kept.class", "kept");
        Path changed = write("main/demo/Changed.class", "before");
        Path gone = write("test/demo/GoneTest.class", "gone");
        // A test may write such a file in every build, and the next build finds it.
        Path other = write("test/written.txt", "one");
        Digests digests = new Digests();
        ClassBytes bytes = new ClassBytes(
                List.of(directory.resolve("main").toFile(), directory.resolve("test").toFile(),
                        directory.resolve("not-there").toFile()), digests);
        assertDoesNotThrow(() -> bytes.requireSame(":test", digests, true));
        Files.writeString(other, "another");
        write("test/new.txt", "new");
        assertDoesNotThrow(() -> bytes.requireSame(":test", digests, true));

        // Another size, so that the time of the file plays no part.
        Files.writeString(changed, "afterwards");
        Files.delete(gone);
        write("test/demo/NewTest.class", "new");
        write("not-there/Other.class", "new");

        String start = "The compiled classes of the project changed after testGateGraph had read them: ";
        assertTrue(assertThrows(GradleException.class, () -> bytes.requireSame(":test", digests, false)).getMessage()
                .startsWith(start + "demo/Changed.class has other content, demo/GoneTest.class is gone. :test cannot "
                        + "go on"));
        assertTrue(assertThrows(GradleException.class, () -> bytes.requireSame("testGatePlan", digests, true))
                .getMessage().startsWith(start + "demo/Changed.class has other content, demo/GoneTest.class is gone, "
                        + "demo/NewTest.class is new, Other.class is new. testGatePlan cannot go on"));
    }

    @Test
    void showsFiveDifferencesAndCountsTheOthers() throws IOException {
        for (int number = 0; number < 8; number++) {
            write("main/demo/Type" + number + ".class", "before");
        }
        Digests digests = new Digests();
        ClassBytes bytes = new ClassBytes(List.of(directory.resolve("main").toFile()), digests);
        for (int number = 0; number < 8; number++) {
            Files.delete(directory.resolve("main/demo/Type" + number + ".class"));
        }

        String message = assertThrows(GradleException.class, () -> bytes.requireSame(":test", digests, false))
                .getMessage();

        assertEquals(5, message.split(" is gone", -1).length - 1, message);
        assertTrue(message.contains("demo/Type4.class is gone, and 3 more. :test cannot go on"), message);
    }
}
