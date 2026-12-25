package com.example.store

import grails.testing.services.ServiceUnitTest
import spock.lang.Specification

class ShippingServiceSpec extends Specification implements ServiceUnitTest<ShippingService> {

    void 'reads the cost of a zone'() {
        given:
        service.shippingRates = [moon: 99.00G]

        expect:
        service.cost('moon') == 99.00G
    }
}
