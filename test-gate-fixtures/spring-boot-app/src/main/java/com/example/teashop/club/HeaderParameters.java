package com.example.teashop.club;

final class HeaderParameters {

    private HeaderParameters() {
    }

    /** Spring MVC asks once for each parameter of a controller method and remembers the answer. */
    static boolean supports(Class<?> type) {
        return type == Courier.class;
    }
}
