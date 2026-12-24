package sample

import spock.lang.Shared
import spock.lang.Specification

class SharedOnlySpec extends Specification {

    @Shared
    def shared = InShared.hit()

    def "a feature"() {
        expect:
        shared == null
    }
}
