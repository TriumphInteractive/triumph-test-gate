package com.example.store

import grails.converters.JSON

class StatusController {

    CatalogService catalogService

    def index() {
        render([status: 'UP', products: catalogService.all().size()] as JSON)
    }
}
