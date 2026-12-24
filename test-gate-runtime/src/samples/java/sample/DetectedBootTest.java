package sample;

import org.junit.jupiter.api.Test;

import com.triumphinteractive.testgate.runtime.TestGateRecorder;

class DetectedBootTest {

    @Test
    void test() {
        TestGateRecorder.current().bootDetected("two");
        InDetectedBoot.hit();
    }
}
