package com.example.store

import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional

class CatalogService {

    @ReadOnly
    List<Product> all() {
        Product.list(sort: 'name')
    }

    @ReadOnly
    Product find(String sku) {
        Product.findBySku(Sku.normalize(sku))
    }

    @ReadOnly
    List<Product> search(String text) {
        Product.findAllByNameIlike("%${text.trim()}%", [sort: 'name'])
    }

    @Transactional
    void reserve(String sku, int quantity) {
        Product product = Product.findBySku(Sku.normalize(sku))
        if (product == null || product.stock < quantity) {
            throw new IllegalStateException("Not enough stock for ${sku}")
        }
        product.stock -= quantity
        product.save(failOnError: true)
    }
}
