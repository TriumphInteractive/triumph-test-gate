package com.example.store

/** Renders the page shell once while the application starts. */
class PageShellService {

    def groovyPageRenderer

    private volatile String shell

    void warm() {
        shell = groovyPageRenderer.render(view: '/shell/frame', model: [title: 'Corner Store'])
    }

    String getShell() {
        shell
    }
}
