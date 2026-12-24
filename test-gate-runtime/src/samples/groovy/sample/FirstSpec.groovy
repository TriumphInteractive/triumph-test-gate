package sample

import spock.lang.Shared

class FirstSpec extends BaseSpec {

    @Shared
    def shared = InShared.hit()

    def setupSpec() {
        InSetupSpec.hit()
    }

    def setup() {
        InSetup.hit()
    }

    def cleanupSpec() {
        InCleanupSpec.hit()
    }

    def "a feature"() {
        when:
        InFeature.hit()

        then:
        true
    }

    def "iteration #value"() {
        when:
        InIteration.hit()

        then:
        value > 0

        where:
        value << [1, 22]
    }
}
