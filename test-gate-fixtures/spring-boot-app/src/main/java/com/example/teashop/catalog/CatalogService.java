package com.example.teashop.catalog;

import java.util.List;
import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;

@Service
public class CatalogService {

    private final TeaRepository teas;

    public CatalogService(TeaRepository teas) {
        this.teas = teas;
    }

    /** @param kind {@code null} for all kinds */
    public List<Tea> browse(String kind) {
        List<Tea> found = kind == null ? teas.findAll() : teas.findByKind(kind);
        return found.stream().filter(tea -> !tea.soldOut()).toList();
    }

    public Tea get(long id) {
        return teas.findById(id).orElseThrow(() -> new NoSuchElementException("No tea with number " + id));
    }
}
