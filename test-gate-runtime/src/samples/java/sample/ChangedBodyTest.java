package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** Defines a project class with another body, while the class loader still finds the original file as a resource. */
class ChangedBodyTest extends ClassLoader {

    public static class Value {
        public static String read() {
            return "first";
        }
    }

    @Test
    void test() throws Exception {
        byte[] bytes;
        try (var resource = getResourceAsStream("sample/ChangedBodyTest$Value.class")) {
            bytes = new String(resource.readAllBytes(), StandardCharsets.ISO_8859_1).replace("first", "other")
                    .getBytes(StandardCharsets.ISO_8859_1);
        }
        // Neither the resource nor the code source says which bytes are defined.
        var domain = Boolean.getBoolean("sample.domain") ? ChangedBodyTest.class.getProtectionDomain() : null;
        Class<?> changed = defineClass(null, bytes, 0, bytes.length, domain);
        assertEquals("other", changed.getMethod("read").invoke(null));
        assertEquals("first", Value.read());
    }
}
