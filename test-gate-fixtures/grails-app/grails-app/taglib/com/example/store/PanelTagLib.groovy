package com.example.store

class PanelTagLib {

    static defaultEncodeAs = [taglib: 'none']

    /**
     * @attr title REQUIRED
     */
    def panel(Map attrs, Closure body) {
        out << render(template: '/shared/panel', model: [title: attrs.title, content: body()])
    }
}
