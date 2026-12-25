package com.example.teashop.club;

import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/** An ordinary listener: it runs for every event of its type. */
@Component
class WelcomeListener implements ApplicationListener<MemberJoined> {

    private final ClubNotes notes;

    WelcomeListener(ClubNotes notes) {
        this.notes = notes;
    }

    @Override
    public void onApplicationEvent(MemberJoined event) {
        notes.add(event.member(), "Welcome");
    }
}
