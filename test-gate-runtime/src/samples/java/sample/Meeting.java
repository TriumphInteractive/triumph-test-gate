package sample;

import java.util.concurrent.CyclicBarrier;

final class Meeting {

    static final CyclicBarrier POINT = new CyclicBarrier(2);

    private Meeting() {
    }
}
