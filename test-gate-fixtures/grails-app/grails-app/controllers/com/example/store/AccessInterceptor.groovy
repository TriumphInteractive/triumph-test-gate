package com.example.store

import grails.core.GrailsApplication

class AccessInterceptor {

    GrailsApplication grailsApplication

    AccessInterceptor() {
        match(controller: 'admin')
    }

    boolean before() {
        if (request.getHeader('X-Admin-Token') == grailsApplication.config.getProperty('store.adminToken')) {
            return true
        }
        render(status: 403, text: 'Forbidden')
        false
    }
}
