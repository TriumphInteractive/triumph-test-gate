package com.example.store

class BulkPricingPolicy extends PricingPolicy {

    @Override
    BigDecimal discount(int quantity) {
        quantity >= 10 ? 0.1G : 0.0G
    }
}
