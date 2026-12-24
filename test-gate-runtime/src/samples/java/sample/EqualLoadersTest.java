package sample;

import java.lang.ref.Reference;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;

/** Two loaders that are equal, but only the first one can see the recorder. */
class EqualLoadersTest {

    static final class Loader extends ClassLoader {

        Loader(ClassLoader parent) {
            super(parent);
        }

        void hit(byte[] bytes) throws Exception {
            Method method = defineClass("sample.InSecond", bytes, 0, bytes.length).getDeclaredMethod("hit");
            method.setAccessible(true);
            method.invoke(null);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Loader;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    @Test
    void test() throws Exception {
        ClassLoader parent = getClass().getClassLoader();
        byte[] bytes = parent.getResourceAsStream("sample/InSecond.class").readAllBytes();
        Loader first = new Loader(parent);
        first.hit(bytes);
        new Loader(null).hit(bytes);
        Reference.reachabilityFence(first);
    }
}
