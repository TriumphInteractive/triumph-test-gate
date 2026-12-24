package com.example.store

class ProductController {

    CatalogService catalogService

    def index() {
        [products: catalogService.all()]
    }

    def show(String sku) {
        Product product = catalogService.find(sku)
        if (product == null) {
            render(status: 404, text: 'No such product')
            return
        }
        respond(product, view: 'show', model: [product: product])
    }

    def search(String q) {
        render(template: 'row', collection: catalogService.search(q ?: ''), var: 'product')
    }
}
