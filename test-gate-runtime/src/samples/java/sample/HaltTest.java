package sample;

import org.junit.jupiter.api.Test;

class HaltTest {

    @Test
    void test() {
        Runtime.getRuntime().halt(3);
    }
}
