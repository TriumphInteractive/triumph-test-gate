package com.example.teashop.club;

final class ClubEvents {

    private ClubEvents() {
    }

    static boolean isFarewell(Class<?> type) {
        return type == MemberLeft.class;
    }
}
