package com.example.store

class BootStrap {

    PageShellService pageShellService

    def init = {
        Product.withTransaction {
            new Product(sku: 'TEA-1', name: 'Green tea', price: 4.50G, stock: 12).save(failOnError: true)
            new Product(sku: 'MUG-1', name: 'Blue mug', price: 9.00G, stock: 3).save(failOnError: true)
            new Product(sku: 'POT-1', name: 'Tea pot', price: 25.00G, stock: 0).save(failOnError: true)
        }
        pageShellService.warm()
    }
}
