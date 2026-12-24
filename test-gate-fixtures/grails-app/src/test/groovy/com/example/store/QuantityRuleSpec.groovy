package com.example.store

import spock.lang.Specification

class QuantityRuleSpec extends Specification {

    void 'accepts #quantity'() {
        when:
        QuantityRule.check(quantity)

        then:
        noExceptionThrown()

        where:
        quantity << [1, 50]
    }

    void 'rejects #quantity'() {
        when:
        QuantityRule.check(quantity)

        then:
        thrown(IllegalArgumentException)

        where:
        quantity << [0, 51]
    }
}
