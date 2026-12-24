package sample;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.Extension;

@ExtendWith(GapSecondTest.Release.class)
class GapSecondTest {

    @Test
    void test() {
        InGapSecond.hit();
    }

    /** Jupiter creates it before it reports the start of the class: this is the gap. */
    static class Release implements Extension {
        Release() throws InterruptedException {
            InExtension.hit();
            GapFirstTest.RELEASE.countDown();
            GapFirstTest.background.join();
        }
    }
}
