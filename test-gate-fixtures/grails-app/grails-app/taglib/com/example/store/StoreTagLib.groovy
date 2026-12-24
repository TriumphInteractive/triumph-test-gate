package com.example.store

class StoreTagLib {

    static namespace = 'store'
    static defaultEncodeAs = [taglib: 'none']

    /**
     * @attr amount REQUIRED
     */
    def price = { attrs ->
        out << '<span class="price">' << Money.format(attrs.amount as BigDecimal) << '</span>'
    }

    /**
     * @attr product REQUIRED
     */
    def availability(Map attrs) {
        out << store.badge(kind: attrs.product.available ? 'in-stock' : 'sold-out')
    }

    /**
     * @attr kind REQUIRED
     */
    def badge(Map attrs) {
        out << "<b class=\"badge ${attrs.kind}\">${attrs.kind.replace('-', ' ')}</b>"
    }
}
