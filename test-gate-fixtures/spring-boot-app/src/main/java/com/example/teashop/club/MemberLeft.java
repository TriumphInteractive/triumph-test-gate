package com.example.teashop.club;

public class MemberLeft extends ClubEvent {

    private static final long serialVersionUID = 1;

    public MemberLeft(String member) {
        super(member);
    }
}
