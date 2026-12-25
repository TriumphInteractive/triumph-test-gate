package com.example.store

class ShippingService {

    def shippingRates

    BigDecimal cost(String zone) {
        shippingRates[zone]
    }
}
