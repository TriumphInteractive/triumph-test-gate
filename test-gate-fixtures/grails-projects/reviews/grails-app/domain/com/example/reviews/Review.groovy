package com.example.reviews

class Review {

    String product
    Integer stars
    String text

    static constraints = {
        product nullable: false, blank: false
        stars min: 1, max: 5
        text nullable: false, maxSize: 200
    }

    boolean isPraise() {
        stars >= 4
    }
}
