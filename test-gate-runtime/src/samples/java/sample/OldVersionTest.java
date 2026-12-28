package sample;

import groovy.lang.GroovyClassLoader;
import org.junit.jupiter.api.Test;

/** Compiles an old version of a project class, as a test of an upgrade does. */
class OldVersionTest {

    @Test
    void test() throws Exception {
        try (GroovyClassLoader old = new GroovyClassLoader(getClass().getClassLoader())) {
            Class<?> type = old.parseClass("package sample; class InSecond { static void old() { } }");
            type.getMethod("old").invoke(null);
        }
    }
}
