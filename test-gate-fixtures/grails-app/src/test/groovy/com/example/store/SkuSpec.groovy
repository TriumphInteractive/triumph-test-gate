package com.example.store

import spock.lang.Specification

class SkuSpec extends Specification {

    void 'normalizes case and white space'() {
        expect:
        Sku.normalize(' tea-1 ') == 'TEA-1'
        Sku.normalize(null) == null
    }
}
