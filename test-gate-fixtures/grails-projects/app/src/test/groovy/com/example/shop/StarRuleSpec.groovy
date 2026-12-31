package com.example.shop

import spock.lang.Specification

class StarRuleSpec extends Specification {

    void 'five stars are the most'() {
        expect:
        new StarRule().accepts(5)
        !new StarRule().accepts(6)
    }
}
