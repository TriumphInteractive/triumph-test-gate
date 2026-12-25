package com.example.teashop.club;

import org.springframework.stereotype.Component;

/** Asked by the cache of {@link ClubSamples}, and only when it is about to keep a count. */
@Component("clubRules")
public class ClubRules {

    public boolean runsLow(int left) {
        return left < 3;
    }
}
