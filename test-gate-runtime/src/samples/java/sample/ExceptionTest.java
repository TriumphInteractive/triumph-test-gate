package sample;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ExceptionTest {

    @Test
    void test() {
        assertThrows(NumberFormatException.class, LeftByCallee::read);
        assertThrows(NullPointerException.class, () -> LeftByNull.length(null));
        assertThrows(NumberFormatException.class, LeftInConstructor::new);
        assertThrows(ExceptionInInitializerError.class, LeftInInitializer::hit);
    }
}

final class LeftByCallee {
    static int read() {
        return Integer.parseInt("bad");
    }
}

final class LeftByNull {
    static int length(String value) {
        return value.length();
    }
}

final class LeftInConstructor extends Number {
    private static final long serialVersionUID = 1L;

    LeftInConstructor() {
        this(Integer.parseInt("bad"));
    }

    LeftInConstructor(int value) {
        throw new AssertionError(value);
    }

    @Override
    public int intValue() {
        return 0;
    }

    @Override
    public long longValue() {
        return 0;
    }

    @Override
    public float floatValue() {
        return 0;
    }

    @Override
    public double doubleValue() {
        return 0;
    }
}

final class LeftInInitializer {
    static int value = Integer.parseInt("bad");

    static void hit() {
    }
}
