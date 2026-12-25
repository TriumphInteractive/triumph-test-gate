package com.example.teashop.club;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;

/** What the club has said to its members. */
@Component
public class ClubNotes {

    private record Note(String member, String text) {
    }

    private final List<Note> notes = new CopyOnWriteArrayList<>();

    void add(String member, String greeting) {
        notes.add(new Note(member, greeting + ", " + member));
    }

    public List<String> about(String member) {
        return notes.stream().filter(note -> note.member().equals(member)).map(Note::text).toList();
    }
}
