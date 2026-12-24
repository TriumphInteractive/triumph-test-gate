package sample

import spock.lang.Specification

abstract class BaseSpec extends Specification {

    def setupSpec() {
        InBaseSetupSpec.hit()
    }
}
