package com.example.teashop.pricing

import spock.lang.Specification

class CurrenciesSpec extends Specification {

    def "falls back to the code"() {
        expect:
        Currencies.symbol(code) == symbol

        where:
        code  || symbol
        'USD' || '$'
        'CHF' || 'CHF'
    }
}
