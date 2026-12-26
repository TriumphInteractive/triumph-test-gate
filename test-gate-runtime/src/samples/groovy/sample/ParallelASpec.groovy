package sample

import java.util.concurrent.TimeUnit

import spock.lang.Shared
import spock.lang.Specification

/** Its initializer waits for that of the other specification, so both run at the same time. */
class ParallelASpec extends Specification {

    @Shared
    def shared = Meeting.POINT.await(30, TimeUnit.SECONDS)

    def "a feature"() {
        expect:
        shared >= 0
    }
}
