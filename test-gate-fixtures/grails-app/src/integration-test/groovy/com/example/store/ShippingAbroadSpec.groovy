package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ShippingAbroadSpec extends Specification implements HttpClientSupport {

    void 'shipping abroad'() {
        expect:
        http('/shipping/show?zone=abroad').body() == 'Shipping: 12.00'
    }

    void 'tracking a parcel'() {
        expect:
        http('/tracking/AB1234').body() == 'Parcel AB1234 is on its way'
    }
}
