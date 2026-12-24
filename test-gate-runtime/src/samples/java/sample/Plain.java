package sample;

import java.io.Serializable;

/** Has no {@code serialVersionUID}: its value depends on every member. */
@SuppressWarnings("serial")
public class Plain implements Serializable, Comparable<Plain> {

    private int value;
    transient Runnable action = () -> value++;

    static {
        System.getProperty("nothing");
    }

    int loop() {
        while (true) {
            if (value++ > 3) {
                return value;
            }
        }
    }

    @Override
    public int compareTo(Plain other) {
        return Integer.compare(value, other.value);
    }
}
