package com.example.reviews

import grails.plugins.Plugin

class ReviewsGrailsPlugin extends Plugin {

    def grailsVersion = '8.0.0 > *'
    def title = 'Reviews'
    def description = 'Reviews of products'
    def profiles = ['web']

    @Override
    Closure doWithSpring() {
        { ->
            reviewStamp(ReviewStamp, 'checked')
        }
    }
}
