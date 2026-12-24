package sample;

import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

/** Leaves a thread behind that runs project code after this class has finished and before the next one starts. */
class GapFirstTest {

    static final CountDownLatch RELEASE = new CountDownLatch(1);
    static Thread background;

    @Test
    void test() throws InterruptedException {
        InGapFirst.hit();
        CountDownLatch entered = new CountDownLatch(1);
        // The lambda is a method of this class. Entered late, it would rightly count for the next class as well.
        background = new Thread(() -> {
            entered.countDown();
            try {
                RELEASE.await();
                InGap.hit();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        background.start();
        entered.await();
    }
}
