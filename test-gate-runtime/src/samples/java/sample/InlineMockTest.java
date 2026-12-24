package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** Mocks a final class with inline mocks, which retransform the class, its superclass, and its interfaces. */
class InlineMockTest {

    interface Named {
        String name();
    }

    interface Greeting extends Named {
        default String greet() {
            return "Hello " + name();
        }
    }

    abstract static class Base implements Greeting {
        int count(int limit) {
            int sum = 0;
            for (int i = 0; i < limit; i++) {
                sum += i % 2 == 0 ? i : 1;
            }
            return sum;
        }
    }

    static final class Person extends Base {
        @Override
        public String name() {
            return "Person";
        }

        static String kind() {
            return "real";
        }
    }

    @Test
    void test() {
        assertEquals("Hello Person", new Person().greet());
        Person mock = mock(Person.class);
        when(mock.greet()).thenReturn("mocked");
        assertEquals("mocked", mock.greet());
        assertEquals(0, mock.count(3));
        Named named = mock(Named.class);
        when(named.name()).thenReturn("other");
        assertEquals("other", named.name());
        try (var statics = mockStatic(Person.class)) {
            statics.when(Person::kind).thenReturn("mocked");
            assertEquals("mocked", Person.kind());
        }
        assertEquals("real", Person.kind());
        assertEquals("Hello Person", new Person().greet());
        assertEquals(3, new Person().count(3));
    }
}
