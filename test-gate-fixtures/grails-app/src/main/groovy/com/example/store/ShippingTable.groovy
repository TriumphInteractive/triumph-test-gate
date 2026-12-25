package com.example.store

/** Makes the bean that resources.groovy names. Its users see a map and never enter this class. */
class ShippingTable {

    static Map<String, BigDecimal> standard() {
        [home: 3.00G, abroad: 12.00G]
    }
}
