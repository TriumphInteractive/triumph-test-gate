package com.example.store

import grails.testing.web.UrlMappingsUnitTest
import spock.lang.Specification

class UrlMappingsSpec extends Specification implements UrlMappingsUnitTest<UrlMappings> {

    void setup() {
        mockController(HomeController)
        mockController(ProductController)
    }

    void 'maps the public pages'() {
        expect:
        verifyForwardUrlMapping('/', controller: 'home', action: 'index')
        verifyForwardUrlMapping('/products/TEA-1', controller: 'product', action: 'show') {
            sku = 'TEA-1'
        }
    }
}
