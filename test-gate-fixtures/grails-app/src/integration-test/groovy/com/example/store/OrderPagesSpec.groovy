package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class OrderPagesSpec extends Specification implements HttpClientSupport {

    void 'the order form'() {
        expect:
        http('/order/index').body().contains('Place order')
    }

    void 'placing an order'() {
        when:
        def response = httpPostForm('/orders', [sku: 'TEA-1', quantity: '2'])

        then:
        response.statusCode() == 200
        response.body().contains('Order received')
        response.body().contains('<p id="summary">2 x Green tea: <span class="price">$9.00</span></p>')
    }

    void 'too many'() {
        expect:
        httpPostForm('/orders', [sku: 'TEA-1', quantity: '51']).statusCode() == 422
    }
}
