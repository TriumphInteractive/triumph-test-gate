package com.example.store

import grails.testing.services.ServiceUnitTest
import spock.lang.Specification

class OrderServiceSpec extends Specification implements ServiceUnitTest<OrderService> {

    CatalogService catalog = Mock()

    void setup() {
        service.catalogService = catalog
        service.pricingService = new PricingService()
    }

    void 'reserves the stock and totals the order'() {
        given:
        catalog.find('TEA-1') >> new Product(sku: 'TEA-1', name: 'Green tea', price: 4.50G, stock: 5)

        when:
        Map order = service.place('TEA-1', 2)

        then:
        1 * catalog.reserve('TEA-1', 2)
        order.total == 9.00G
    }

    void 'rejects an unknown product'() {
        when:
        service.place('NONE', 1)

        then:
        thrown(IllegalArgumentException)
    }
}
