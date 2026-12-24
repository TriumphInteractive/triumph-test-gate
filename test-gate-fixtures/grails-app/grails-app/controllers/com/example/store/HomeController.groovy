package com.example.store

class HomeController {

    PageShellService pageShellService

    def index() {
        [shell: pageShellService.shell]
    }
}
