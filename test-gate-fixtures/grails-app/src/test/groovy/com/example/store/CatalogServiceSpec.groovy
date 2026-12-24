package com.example.store

import grails.testing.gorm.DataTest
import grails.testing.services.ServiceUnitTest
import spock.lang.Specification

class CatalogServiceSpec extends Specification implements ServiceUnitTest<CatalogService>, DataTest {

    void setupSpec() {
        mockDomain(Product)
    }

    void setup() {
        new Product(sku: 'TEA-1', name: 'Green tea', price: 4.50G, stock: 5).save(flush: true, failOnError: true)
        new Product(sku: 'MUG-1', name: 'Blue mug', price: 9G, stock: 1).save(flush: true, failOnError: true)
    }

    void 'finds by sku'() {
        expect:
        service.find('tea-1').name == 'Green tea'
        service.find('none') == null
    }

    void 'searches by part of the name'() {
        expect:
        service.search(' MUG ')*.sku == ['MUG-1']
    }

    void 'reserving reduces the stock'() {
        when:
        service.reserve('TEA-1', 2)

        then:
        Product.findBySku('TEA-1').stock == 3
    }

    void 'reserving too much fails'() {
        when:
        service.reserve('MUG-1', 2)

        then:
        thrown(IllegalStateException)
    }
}
