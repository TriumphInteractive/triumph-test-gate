package com.example.teashop.pricing

import spock.lang.Specification

class BulkDiscountSpec extends Specification {

    def "#quantity packs get #percent percent"() {
        expect:
        new BulkDiscount().percent(quantity, false) == percent

        where:
        quantity || percent
        9        || 0
        10       || 15
        11       || 15
    }
}
