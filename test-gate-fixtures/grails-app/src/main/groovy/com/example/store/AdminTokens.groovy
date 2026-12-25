package com.example.store

import groovy.transform.CompileStatic

/** What the interceptor of the admin pages asks for every request. */
@CompileStatic
class AdminTokens {

    static boolean matches(String given, String expected) {
        given == expected
    }

    static String checker() {
        'desk'
    }
}
