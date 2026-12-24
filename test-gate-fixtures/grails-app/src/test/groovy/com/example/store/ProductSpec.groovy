package com.example.store

import grails.testing.gorm.DomainUnitTest
import spock.lang.Specification

class ProductSpec extends Specification implements DomainUnitTest<Product> {

    void 'accepts a complete product'() {
        expect:
        new Product(sku: 'A', name: 'A', price: 1G, stock: 0).validate()
    }

    void 'rejects #field = #value'() {
        given:
        Product product = new Product([sku: 'A', name: 'A', price: 1G, stock: 0] + [(field): value])

        expect:
        !product.validate()
        product.errors[field]

        where:
        field   | value
        'sku'   | ''
        'sku'   | null
        'name'  | ''
        'price' | 0G
        'stock' | -1
    }

    void 'is available while there is stock'() {
        expect:
        new Product(stock: 1).available
        !new Product(stock: 0).available
    }
}
