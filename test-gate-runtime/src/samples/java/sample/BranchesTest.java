package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.function.IntSupplier;

import org.junit.jupiter.api.Test;

/** The forms of control flow at which JaCoCo changes more than one instruction. */
class BranchesTest {

    interface WithInitializer {
        List<String> NAMES = List.of("a", "b");

        static int size() {
            return NAMES.size();
        }
    }

    interface OnlyInitializer {
        List<String> NAMES = List.of("a", "b");
    }

    interface WithDefault {
        default int half(int value) {
            return value % 2 == 0 ? value / 2 : -1;
        }
    }

    enum Color { RED, GREEN }

    record Point(long x, double y) implements WithDefault {
        Point {
            if (x < 0 || y < 0 && x != 5) {
                throw new IllegalArgumentException("negative");
            }
        }
    }

    static String describe(Object value) {
        String text = null;
        synchronized (BranchesTest.class) {
            try {
                text = switch (value) {
                    case Color color when color == Color.RED -> "red";
                    case Color color -> color.name();
                    case Point(long x, double y) -> x + "," + (long) y;
                    case String string -> switch (string) {
                        case "one", "two" -> string.trim();
                        default -> throw new IllegalStateException(string);
                    };
                    default -> null;
                };
            } catch (IllegalStateException e) {
                text = "caught " + e.getMessage();
            } finally {
                if (text == null) {
                    text = "nothing";
                }
            }
        }
        return text;
    }

    static int loops(int limit) {
        int sum = 0;
        outer:
        for (int i = 0; i < limit; i++) {
            int j = i;
            do {
                if (j == 3) {
                    continue outer;
                }
                sum += j;
            } while (--j > 0);
            while (true) {
                if (sum++ > i) {
                    break;
                }
            }
        }
        IntSupplier supplier = () -> limit > 2 ? 1 : 0;
        return sum + supplier.getAsInt();
    }

    @Test
    void test() {
        assertEquals("red GREEN 1,2 two caught x nothing", String.join(" ", describe(Color.RED), describe(Color.GREEN),
                describe(new Point(1, 2)), describe("two"), describe("x"), describe(3)));
        assertEquals(2, WithInitializer.size());
        assertEquals(2, OnlyInitializer.NAMES.size());
        assertEquals(2, new Point(1, 1).half(4));
        assertEquals(13, loops(5));
    }
}
