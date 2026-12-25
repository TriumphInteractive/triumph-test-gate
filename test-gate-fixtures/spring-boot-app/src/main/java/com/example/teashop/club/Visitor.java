package com.example.teashop.club;

/** A guest of the club. Spring makes it from the parameters of the request. */
public record Visitor(@ShortName(max = 12) String name) {
}
