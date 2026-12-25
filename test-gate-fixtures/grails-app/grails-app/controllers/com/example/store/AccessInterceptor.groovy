package com.example.store

import grails.core.GrailsApplication

class AccessInterceptor {

    GrailsApplication grailsApplication

    AccessInterceptor() {
        match(controller: 'admin')
    }

    boolean before() {
        String expected = grailsApplication.config.getProperty('store.adminToken')
        if (AdminTokens.matches(request.getHeader('X-Admin-Token'), expected)) {
            return true
        }
        render(status: 403, text: 'Forbidden')
        false
    }

    boolean after() {
        response.setHeader('X-Checked-By', AdminTokens.checker())
        true
    }
}
