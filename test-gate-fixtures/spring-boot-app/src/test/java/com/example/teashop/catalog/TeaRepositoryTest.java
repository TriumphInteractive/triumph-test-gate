package com.example.teashop.catalog;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
class TeaRepositoryTest {

    @Autowired
    TeaRepository teas;

    @Test
    void sortsAllTeasByName() {
        assertEquals(List.of("Assam", "Dragon Well", "Gunpowder", "Sencha", "Silver Needle"),
                teas.findAll().stream().map(Tea::name).toList());
    }

    @Test
    void labelsEachTea() {
        assertEquals(List.of("Assam (black)", "Dragon Well (green)", "Gunpowder (green)", "Sencha (green)",
                "Silver Needle (white)"), teas.labels());
    }

    @Test
    void sortsAKindByPrice() {
        assertEquals(List.of(480, 850, 1200), teas.findByKind("green").stream().map(Tea::priceCents).toList());
    }
}
