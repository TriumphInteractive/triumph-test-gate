package sample;

import groovy.lang.GroovyClassLoader;
import org.junit.jupiter.api.Test;

/** Compiles an old version of a project class, as a test of an upgrade does, and a class that the project has not. */
class OldVersionTest {

    @Test
    void test() throws Exception {
        try (GroovyClassLoader old = new GroovyClassLoader(getClass().getClassLoader())) {
            Class<?> type = old.parseClass("""
                    package sample
                    class InSecond {
                        String name
                        List<String> parts = ['a']
                        static void old() { new InSecond(name: 'x').text() }
                        String text() { parts.collect { it + name }.join(',') }
                    }
                    """);
            type.getMethod("old").invoke(null);
            if (Boolean.getBoolean("sample.callback")) {
                old.parseClass("""
                        package sample
                        class InSecond implements Writable {
                            Writer writeTo(Writer out) { out }
                        }
                        """);
            }
        }
    }
}

/** Compiles only a class that the project has not, which uses one that it has. */
class OtherNameTest {

    @Test
    void test() throws Exception {
        try (GroovyClassLoader other = new GroovyClassLoader(getClass().getClassLoader())) {
            other.parseClass("package sample; class Unknown { InSecond field }").getDeclaredField("field");
        }
    }
}
