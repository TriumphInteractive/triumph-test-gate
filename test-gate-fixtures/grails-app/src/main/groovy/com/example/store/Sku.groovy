package com.example.store

import groovy.transform.CompileStatic

@CompileStatic
class Sku {

    static String normalize(String sku) {
        sku?.trim()?.toUpperCase(Locale.ROOT)
    }
}
