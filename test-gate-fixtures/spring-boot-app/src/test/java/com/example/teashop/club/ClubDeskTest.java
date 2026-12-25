package com.example.teashop.club;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

/**
 * Shares its context with {@link ClubPageTest}. Whichever of the two runs later gets what the context has kept: which
 * resolver and which converter to use, the rate, the count of samples, the wish for a member, the offer, and which
 * listeners hear a new member.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ClubDeskTest {

    @Autowired
    MockMvc mvc;

    @Test
    void servesAVisitorAtTheDesk() throws Exception {
        mvc.perform(get("/club/visit").param("name", "Di")).andExpect(content().string("Welcome, Di"));
        mvc.perform(get("/club/courier")).andExpect(content().string("Parcel for nobody"));
        mvc.perform(get("/club/rate")).andExpect(content().string("Members save 5%"));
        mvc.perform(get("/club/samples").param("tea", "mint")).andExpect(content().string("Samples of mint: 3"));
        mvc.perform(get("/club/quote").param("member", "Di")).andExpect(content().string("Steep well, Di"));
        mvc.perform(get("/club/offer")).andExpect(content().string("Today: Oolong"));
        mvc.perform(get("/club/coupon").param("code", "mint2")).andExpect(content().string("Coupon mint2"));
        mvc.perform(get("/club/printed").param("code", "mint2")).andExpect(content().string("Coupon MINT2"));
        mvc.perform(get("/club/tea").param("code", "9")).andExpect(content().string("Tea T9"));
        mvc.perform(post("/club/members").param("name", "Di")).andExpect(content().string("Welcome, Di"));
    }
}
