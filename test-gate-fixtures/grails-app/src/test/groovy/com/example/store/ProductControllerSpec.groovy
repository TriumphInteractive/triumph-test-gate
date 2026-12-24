package com.example.store

import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification

class ProductControllerSpec extends Specification implements ControllerUnitTest<ProductController> {

    CatalogService catalog = Mock()

    void setup() {
        controller.catalogService = catalog
    }

    void 'lists the products'() {
        given:
        catalog.all() >> [new Product(sku: 'TEA-1')]

        expect:
        controller.index().products*.sku == ['TEA-1']
    }

    void 'an unknown product is not found'() {
        when:
        controller.show('NONE')

        then:
        response.status == 404
    }
}
