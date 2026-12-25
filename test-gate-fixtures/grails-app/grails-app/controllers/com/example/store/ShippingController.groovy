package com.example.store

class ShippingController {

    def shippingService

    def show(String zone) {
        render(text: "Shipping: ${shippingService.cost(zone)}")
    }

    def track(String code) {
        render(text: "Parcel ${code} is on its way")
    }
}
