package sample

import spock.lang.Specification

class SecondSpec extends Specification {

    def "another feature"() {
        expect:
        InSecondSpec.hit() == null
    }
}
