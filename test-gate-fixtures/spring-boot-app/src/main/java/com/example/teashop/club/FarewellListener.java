package com.example.teashop.club;

import org.springframework.context.ApplicationEvent;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.stereotype.Component;

/** Says goodbye to a member who leaves. */
@Component
class FarewellListener implements SmartApplicationListener {

    private final ClubNotes notes;

    FarewellListener(ClubNotes notes) {
        this.notes = notes;
    }

    /** Spring asks once for each type of event and remembers the answer. */
    @Override
    public boolean supportsEventType(Class<? extends ApplicationEvent> type) {
        return ClubEvent.class.isAssignableFrom(type) && ClubEvents.isFarewell(type);
    }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        notes.add(((ClubEvent) event).member(), "Goodbye");
    }
}
