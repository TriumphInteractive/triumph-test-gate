package com.example.store

class AdminController {

    CatalogService catalogService

    def index() {
        [soldOut: catalogService.all().findAll { !it.available }]
    }
}
