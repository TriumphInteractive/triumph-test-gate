package com.example.teashop.order

import spock.lang.Specification

class OrderNumbersSpec extends Specification {

    def "pads the sequence so that numbers sort well"() {
        expect:
        OrderNumbers.format(2030, 42) == 'T2030-00042'
    }
}
