package com.example.teashop.club;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ClubPageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void welcomesAVisitor() throws Exception {
        mvc.perform(get("/club/visit").param("name", "Ada")).andExpect(content().string("Welcome, Ada"));
        mvc.perform(get("/club/visit").param("name", "Bartholomew the Elder")).andExpect(status().isBadRequest());
    }

    @Test
    void handsAParcelToTheCourier() throws Exception {
        mvc.perform(get("/club/courier").header("X-Courier", "Bo")).andExpect(content().string("Parcel for Bo"));
        mvc.perform(get("/club/courier")).andExpect(content().string("Parcel for nobody"));
    }

    @Test
    void tellsWhatMembersSave() throws Exception {
        mvc.perform(get("/club/rate")).andExpect(content().string("Members save 5%"));
    }

    @Test
    void countsTheSamples() throws Exception {
        mvc.perform(get("/club/samples").param("tea", "mint")).andExpect(content().string("Samples of mint: 3"));
    }

    @Test
    void wishesAMemberWell() throws Exception {
        mvc.perform(get("/club/quote").param("member", "Di")).andExpect(content().string("Steep well, Di"));
    }

    @Test
    void makesTheOfferOfTheShift() throws Exception {
        mvc.perform(get("/club/offer")).andExpect(content().string("Today: Oolong"));
    }

    @Test
    void readsCouponsAndTeaCodes() throws Exception {
        mvc.perform(get("/club/coupon").param("code", "tea5")).andExpect(content().string("Coupon tea5"));
        mvc.perform(get("/club/printed").param("code", "tea5")).andExpect(content().string("Coupon TEA5"));
        mvc.perform(get("/club/tea").param("code", " 7 ")).andExpect(content().string("Tea T7"));
    }

    @Test
    void welcomesANewMember() throws Exception {
        mvc.perform(post("/club/members").param("name", "Cy")).andExpect(content().string("Welcome, Cy"));
    }
}
