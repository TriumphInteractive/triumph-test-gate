package com.example.teashop.order

import com.example.teashop.catalog.CatalogService
import com.example.teashop.catalog.Tea
import com.example.teashop.catalog.TeaRepository
import com.example.teashop.pricing.BulkDiscount
import com.example.teashop.pricing.PriceCalculator
import spock.lang.Specification

class OrderServiceSpec extends Specification {

    def teas = Stub(TeaRepository) {
        findById(1) >> Optional.of(new Tea(1, 'Sencha', 'green', 850, 40))
    }
    def service = new OrderService(new CatalogService(teas), new PriceCalculator([new BulkDiscount()]))

    def "sells everything that is left"() {
        when:
        def order = service.place(new OrderRequest(1, 40, false))

        then:
        order.quantity() == 40
        order.totalCents() == 28900
    }

    def "numbers orders consecutively"() {
        expect:
        (1..2).collect { service.place(new OrderRequest(1, 1, false)).number() } == ['T2030-00001', 'T2030-00002']
    }

    def "refuses an order of #quantity"() {
        when:
        service.place(new OrderRequest(1, quantity, false))

        then:
        def e = thrown(OrderRejectedException)
        e.message == message

        where:
        quantity || message
        0        || 'Order at least one pack'
        41       || 'Only 40 packs of Sencha left'
    }
}
