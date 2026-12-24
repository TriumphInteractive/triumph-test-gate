package sample;

import org.junit.jupiter.api.Test;

/** Starts a hot loop that goes on during the next test class. */
class LoopFirstTest {

    static volatile boolean stop;
    static volatile long rounds;

    @Test
    void test() throws InterruptedException {
        Thread loop = new Thread(() -> {
            long value = 0;
            while (!stop) {
                for (int i = 0; i < 100_000; i++) {
                    value = InLoop.next(value);
                }
                rounds++;
            }
        });
        loop.setDaemon(true);
        loop.start();
        while (rounds < 2_000) {
            Thread.sleep(1);
        }
    }
}

final class InLoop {
    static long next(long value) {
        return value * 31 + 7;
    }
}
