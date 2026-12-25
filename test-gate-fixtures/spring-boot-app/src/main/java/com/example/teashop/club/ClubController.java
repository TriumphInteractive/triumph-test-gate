package com.example.teashop.club;

import java.util.function.Supplier;

import jakarta.validation.Valid;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The desk of the tea club. Each feature behind it is something that Spring decides or makes once and then keeps. */
@RestController
@RequestMapping("/club")
public class ClubController {

    private final Supplier<Integer> rate;
    private final ObjectProvider<Offer> offer;
    private final ApplicationEventPublisher events;
    private final ClubNotes notes;
    private final ClubSamples samples;
    private final ClubQuotes quotes;

    public ClubController(@Qualifier("clubRate") Supplier<Integer> rate, ObjectProvider<Offer> offer,
            ApplicationEventPublisher events, ClubNotes notes, ClubSamples samples, ClubQuotes quotes) {
        this.rate = rate;
        this.offer = offer;
        this.events = events;
        this.notes = notes;
        this.samples = samples;
        this.quotes = quotes;
    }

    @GetMapping("/visit")
    public String visit(@Valid Visitor visitor) {
        return "Welcome, " + visitor.name();
    }

    @GetMapping("/courier")
    public String courier(Courier courier) {
        return "Parcel for " + courier.name();
    }

    @GetMapping("/rate")
    public String rate() {
        return "Members save " + rate.get() + "%";
    }

    @GetMapping("/samples")
    public String samples(@RequestParam String tea) {
        return "Samples of " + tea + ": " + samples.left(tea);
    }

    @GetMapping("/quote")
    public String quote(@RequestParam String member) {
        return quotes.quoteFor(member);
    }

    @GetMapping("/offer")
    public String offer() {
        return "Today: " + offer.getObject().tea();
    }

    @GetMapping("/coupon")
    public String coupon(@RequestParam Coupon code) {
        return "Coupon " + code.code();
    }

    @GetMapping("/printed")
    public String printed(@RequestParam @Printed Coupon code) {
        return "Coupon " + code.code();
    }

    @GetMapping("/tea")
    public String tea(@RequestParam TeaCode code) {
        return "Tea " + code.code();
    }

    @PostMapping("/members")
    public String join(@RequestParam String name) {
        events.publishEvent(new MemberJoined(name));
        return String.join("; ", notes.about(name));
    }
}
