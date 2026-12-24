package sample;

import org.junit.jupiter.api.Test;

class ParallelATest {

    @Test
    void test() throws Exception {
        InParallel.hit();
        Meeting.POINT.await(30, java.util.concurrent.TimeUnit.SECONDS);
    }
}
