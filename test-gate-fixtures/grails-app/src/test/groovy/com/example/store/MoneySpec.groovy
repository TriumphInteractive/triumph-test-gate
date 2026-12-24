package com.example.store

import spock.lang.Specification

class MoneySpec extends Specification {

    void 'formats #amount as #text'() {
        expect:
        Money.format(amount) == text

        where:
        amount  || text
        4.5G    || '$4.50'
        10G     || '$10.00'
        1.005G  || '$1.01'
    }
}
