package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ShippingSpec extends Specification implements HttpClientSupport {

    void 'shipping at home'() {
        expect:
        http('/shipping/show?zone=home').body() == 'Shipping: 3.00'
    }

    void 'tracking a parcel'() {
        expect:
        http('/tracking/AB1234').body() == 'Parcel AB1234 is on its way'
    }
}
