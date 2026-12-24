package com.example.teashop.pricing

import spock.lang.Specification

class PriceCalculatorSpec extends Specification {

    def "only the best discount counts"() {
        given:
        def policies = [{ quantity, loyal -> 10 } as DiscountPolicy, { quantity, loyal -> 25 } as DiscountPolicy]

        expect:
        new PriceCalculator(policies).totalCents(200, 2, false) == 300
    }

    def "costs the full price without a discount"() {
        expect:
        new PriceCalculator([]).totalCents(199, 3, true) == 597
    }
}
