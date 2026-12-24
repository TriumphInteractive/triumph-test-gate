package sample;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.triumphinteractive.testgate.runtime.TestGateRecorder;

/** Does what the Spring adapter does. */
class BootTest {

    @BeforeAll
    static void boot() {
        TestGateRecorder recorder = TestGateRecorder.current();
        recorder.contextUsed("sample.BootTest");
        recorder.bootStarted("one");
        InBoot.hit();
        recorder.bootFinished("one");
    }

    @Test
    void test() {
        InBootTest.hit();
    }
}
