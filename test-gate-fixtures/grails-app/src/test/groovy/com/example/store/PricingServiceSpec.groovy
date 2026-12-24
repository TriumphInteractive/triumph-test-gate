package com.example.store

import grails.testing.services.ServiceUnitTest
import spock.lang.Specification

class PricingServiceSpec extends Specification implements ServiceUnitTest<PricingService> {

    void 'multiplies and applies the bulk discount'() {
        expect:
        service.lineTotal(4.50G, 2) == 9.00G
        service.lineTotal(4.50G, 10) == 40.50G
    }
}
