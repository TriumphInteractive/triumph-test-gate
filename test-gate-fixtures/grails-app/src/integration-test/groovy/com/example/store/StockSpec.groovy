package com.example.store

import grails.testing.mixin.integration.Integration
import spock.lang.Specification

@Integration
class StockSpec extends Specification {

    StockService stockService

    void 'three mugs are few and the pot is gone'() {
        expect:
        stockService.low('MUG-1')
        stockService.low('POT-1')
    }
}
