package com.example.store

import grails.testing.mixin.integration.Integration
import spock.lang.Specification

@Integration
class ReceiptSpec extends Specification {

    def receiptService

    void 'the receipt names the product'() {
        expect:
        receiptService.body(quantity: 2, name: 'Green tea').contains('ordering 2 x Green tea')
    }
}
