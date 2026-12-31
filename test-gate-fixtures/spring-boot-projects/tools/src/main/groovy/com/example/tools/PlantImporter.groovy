package com.example.tools

/** Nothing in the application uses this project. */
class PlantImporter {

    List<String> columns(String line) {
        line.split(';').collect { it.trim() }
    }
}
