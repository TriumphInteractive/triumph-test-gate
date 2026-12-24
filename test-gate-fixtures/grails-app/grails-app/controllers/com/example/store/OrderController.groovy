package com.example.store

class OrderController {

    static allowedMethods = [place: 'POST']

    def orderService

    def index() {
        render(view: 'form')
    }

    def place(String sku, Integer quantity) {
        try {
            render(view: 'confirmation', model: [order: orderService.place(sku, quantity ?: 1)])
        }
        catch (IllegalArgumentException | IllegalStateException e) {
            render(status: 422, text: e.message)
        }
    }
}
