package com.example.reviews

/** The plugin makes one while the application starts. */
class ReviewStamp {

    final String word

    ReviewStamp(String word) {
        this.word = word.toUpperCase()
    }

    String mark(String text) {
        "${text} [${word}]"
    }
}
