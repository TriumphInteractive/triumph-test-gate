package com.example.store

import spock.lang.Specification

class BulkPricingPolicySpec extends Specification {

    void 'large orders get a discount'() {
        given:
        PricingPolicy policy = new BulkPricingPolicy()

        expect:
        policy.discount(9) == 0.0G
        policy.discount(10) == 0.1G
    }
}
