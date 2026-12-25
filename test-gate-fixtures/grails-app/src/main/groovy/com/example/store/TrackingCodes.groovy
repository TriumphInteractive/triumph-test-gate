package com.example.store

import groovy.transform.CompileStatic

/** Says which texts are tracking codes. The URL mappings ask it, and Grails remembers the answer for an address. */
@CompileStatic
class TrackingCodes {

    static boolean isCode(String text) {
        text ==~ /[A-Z]{2}\d{4}/
    }
}
