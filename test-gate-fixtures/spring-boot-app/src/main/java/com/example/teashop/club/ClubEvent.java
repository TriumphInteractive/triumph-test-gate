package com.example.teashop.club;

import org.springframework.context.ApplicationEvent;

public abstract class ClubEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1;

    protected ClubEvent(String member) {
        super(member);
    }

    public String member() {
        return (String) getSource();
    }
}
