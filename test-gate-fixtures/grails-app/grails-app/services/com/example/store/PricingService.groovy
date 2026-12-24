package com.example.store

class PricingService {

    BigDecimal lineTotal(BigDecimal unitPrice, int quantity) {
        PricingPolicy policy = new BulkPricingPolicy()
        Money.round(unitPrice * quantity * (1.0G - policy.discount(quantity)))
    }
}
