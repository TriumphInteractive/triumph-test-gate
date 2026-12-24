package com.example.store

import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification

class OrderControllerSpec extends Specification implements ControllerUnitTest<OrderController> {

    OrderService orders = Mock()

    void setup() {
        controller.orderService = orders
    }

    void 'one is the default quantity'() {
        given:
        request.method = 'POST'

        when:
        controller.place('TEA-1', null)

        then:
        1 * orders.place('TEA-1', 1) >> [sku: 'TEA-1']
        view == '/order/confirmation'
        model.order.sku == 'TEA-1'
    }

    void 'a rejected order is unprocessable'() {
        given:
        request.method = 'POST'
        orders.place(_, _) >> { throw new IllegalStateException('Not enough stock') }

        when:
        controller.place('TEA-1', 3)

        then:
        response.status == 422
        response.text == 'Not enough stock'
    }
}
