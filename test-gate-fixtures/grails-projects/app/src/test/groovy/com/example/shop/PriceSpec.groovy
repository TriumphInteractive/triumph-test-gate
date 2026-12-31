package com.example.shop

import spock.lang.Specification

class PriceSpec extends Specification {

    void 'a lamp is cheaper'() {
        expect:
        new PriceService().price('lamp') == 12
    }
}
