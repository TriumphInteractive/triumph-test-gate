package com.example.reviews

class ReviewText {

    static String shorten(String text) {
        text.length() > 20 ? text.take(20) + '...' : text
    }
}
