package com.example.store

class UrlMappings {

    static mappings = {
        "/$controller/$action?/$id?(.$format)?" {
            constraints {
                // apply constraints here
            }
        }
        '/'(controller: 'home', action: 'index')
        "/products/$sku"(controller: 'product', action: 'show')
        '/orders'(controller: 'order', action: 'place', method: 'POST')
        "/api/status"(controller: 'status', action: 'index')
        "/tracking/$code"(controller: 'shipping', action: 'track') {
            constraints {
                code(validator: { String code -> TrackingCodes.isCode(code) })
            }
        }
        '/about'(view: '/shared/about')
        '500'(view: '/error')
        '404'(view: '/notFound')
    }
}
