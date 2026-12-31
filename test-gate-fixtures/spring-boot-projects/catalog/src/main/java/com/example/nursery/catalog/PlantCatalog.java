package com.example.nursery.catalog;

import jakarta.annotation.PostConstruct;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Reads its plants while the application starts. */
@Component
public class PlantCatalog {

    private final List<Plant> plants = new ArrayList<>();

    @PostConstruct
    void load() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                PlantCatalog.class.getResourceAsStream("/catalog/plants.csv"), StandardCharsets.UTF_8))) {
            reader.lines().filter(line -> !line.isBlank()).map(PlantCatalog::parse).forEach(plants::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Plant parse(String line) {
        String[] values = line.split(",");
        return new Plant(values[0], values[1], Integer.parseInt(values[2]), Integer.parseInt(values[3]));
    }

    public List<Plant> all() {
        return List.copyOf(plants);
    }

    public Optional<Plant> find(String code) {
        return plants.stream().filter(plant -> plant.code().equalsIgnoreCase(code)).findFirst();
    }
}
