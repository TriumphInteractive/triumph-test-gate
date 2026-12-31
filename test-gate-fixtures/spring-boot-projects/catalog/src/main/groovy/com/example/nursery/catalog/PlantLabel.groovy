package com.example.nursery.catalog

class PlantLabel {

    String text(Plant plant) {
        "${plant.name()} (${plant.height()} cm)"
    }
}
