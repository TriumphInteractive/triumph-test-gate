package sample;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** Defines a project class again: under its name, without telling the name, or with a renamed method. */
class LoaderTest extends ClassLoader {

    @Test
    void test() throws Exception {
        String mode = System.getProperty("sample.mode");
        boolean changed = mode.equals("changed");
        byte[] bytes = getResourceAsStream("sample/InSecond.class").readAllBytes();
        if (changed) {
            bytes = new String(bytes, StandardCharsets.ISO_8859_1).replace("hit", "run")
                    .getBytes(StandardCharsets.ISO_8859_1);
        }
        Class<?> type = defineClass(mode.equals("unnamed") ? null : "sample.InSecond", bytes, 0, bytes.length);
        Method method = type.getDeclaredMethod(changed ? "run" : "hit");
        method.setAccessible(true);
        method.invoke(null);
    }
}
