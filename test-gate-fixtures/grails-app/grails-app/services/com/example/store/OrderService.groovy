package com.example.store

class OrderService {

    // Untyped on purpose: the only link to these beans is the property name.
    def catalogService
    def pricingService

    Map place(String sku, int quantity) {
        QuantityRule.check(quantity)
        def product = catalogService.find(sku)
        if (product == null) {
            throw new IllegalArgumentException("Unknown product ${sku}")
        }
        catalogService.reserve(sku, quantity)
        [sku: product.sku, name: product.name, quantity: quantity,
         total: pricingService.lineTotal(product.price, quantity)]
    }
}
