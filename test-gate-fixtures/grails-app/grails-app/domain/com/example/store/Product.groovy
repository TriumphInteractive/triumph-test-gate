package com.example.store

class Product {

    String sku
    String name
    BigDecimal price
    Integer stock = 0

    static constraints = {
        sku nullable: false, blank: false, maxSize: 20, unique: true
        name nullable: false, blank: false, maxSize: 80
        price min: 0.01G
        stock min: 0
    }

    boolean isAvailable() {
        stock > 0
    }
}
