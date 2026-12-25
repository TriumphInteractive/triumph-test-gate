package com.example.store

import grails.gorm.services.Service

/** A data service: GORM writes the query, the project writes the rule. */
@Service(Product)
abstract class StockService {

    abstract Product findBySku(String sku)

    boolean low(String sku) {
        findBySku(sku).stock < 5
    }
}
