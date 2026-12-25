package com.example.teashop.club;

public class MemberJoined extends ClubEvent {

    private static final long serialVersionUID = 1;

    public MemberJoined(String member) {
        super(member);
    }
}
