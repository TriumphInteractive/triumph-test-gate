package com.example.store

import groovy.transform.CompileStatic

import java.math.RoundingMode

@CompileStatic
class Money {

    static BigDecimal round(BigDecimal amount) {
        amount.setScale(2, RoundingMode.HALF_UP)
    }

    static String format(BigDecimal amount) {
        '$' + round(amount).toPlainString()
    }
}
