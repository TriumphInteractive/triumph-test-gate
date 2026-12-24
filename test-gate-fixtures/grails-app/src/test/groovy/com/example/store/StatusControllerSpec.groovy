package com.example.store

import grails.testing.web.controllers.ControllerUnitTest
import spock.lang.Specification

class StatusControllerSpec extends Specification implements ControllerUnitTest<StatusController> {

    void 'reports the number of products'() {
        given:
        controller.catalogService = Stub(CatalogService) {
            all() >> [new Product(), new Product()]
        }

        when:
        controller.index()

        then:
        response.json.status == 'UP'
        response.json.products == 2
    }
}
