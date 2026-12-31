package com.example.shop

class UrlMappings {

    static mappings = {
        "/$controller/$action?/$id?(.$format)?" {
        }
        '/'(controller: 'shop', action: 'index')
        "/products/$name"(controller: 'shop', action: 'show')
        '500'(view: '/error')
    }
}
