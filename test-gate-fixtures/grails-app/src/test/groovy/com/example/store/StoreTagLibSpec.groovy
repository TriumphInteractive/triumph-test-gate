package com.example.store

import grails.testing.web.taglib.TagLibUnitTest
import spock.lang.Specification

class StoreTagLibSpec extends Specification implements TagLibUnitTest<StoreTagLib> {

    void 'renders a price'() {
        expect:
        applyTemplate('<store:price amount="${4.5G}"/>') == '<span class="price">$4.50</span>'
    }

    void 'renders the availability'() {
        expect:
        applyTemplate('<store:availability product="${product}"/>', [product: new Product(stock: stock)]).contains(text)

        where:
        stock || text
        1     || 'in stock'
        0     || 'sold out'
    }
}
