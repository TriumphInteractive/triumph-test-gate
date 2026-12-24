package sample;

import org.junit.jupiter.api.Test;

class LoopSecondTest {

    @Test
    void test() throws InterruptedException {
        long start = LoopFirstTest.rounds;
        while (LoopFirstTest.rounds < start + 5) {
            Thread.sleep(1);
        }
        LoopFirstTest.stop = true;
    }
}
