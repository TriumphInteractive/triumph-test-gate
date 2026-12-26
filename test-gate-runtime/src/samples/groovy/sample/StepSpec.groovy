package sample

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Stepwise

@Stepwise
class StepSpec extends Specification {

    @Shared
    def shared = InStepShared.hit()

    def setupSpec() {
        InStepSetupSpec.hit()
    }

    def "first step"() {
        expect:
        InStep.hit() == null
    }

    def "second step"() {
        expect:
        shared == null
    }
}
