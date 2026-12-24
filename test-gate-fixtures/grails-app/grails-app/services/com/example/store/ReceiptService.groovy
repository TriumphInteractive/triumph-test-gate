package com.example.store

/** Renders a mail body without a request or a controller. */
class ReceiptService {

    def groovyPageRenderer

    String body(Map order) {
        groovyPageRenderer.render(template: '/mail/receipt', model: [order: order])
    }
}
