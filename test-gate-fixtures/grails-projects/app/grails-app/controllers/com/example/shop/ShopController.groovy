package com.example.shop

class ShopController {

    PriceService priceService

    def index() {
        [greeting: 'Good morning']
    }

    def show(String name) {
        [name: name, price: priceService.price(name)]
    }
}
