package com.triumphinteractive.testgate.proof;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.SortedMap;
import java.util.TreeMap;

/** The library versions of a lane, from {@code lanes.properties}. */
final class Lanes {

    private Lanes() {
    }

    static SortedMap<String, String> versions(Path root, String lane, String app) throws IOException {
        Properties lanes = new Properties();
        try (InputStream in = Files.newInputStream(root.resolve("test-gate-fixtures/lanes.properties"))) {
            lanes.load(in);
        }
        List<String> names = new ArrayList<>(List.of("groovy", "spock", "junit"));
        if (app.startsWith("grails-")) {
            names.add("grails");
        }
        SortedMap<String, String> result = new TreeMap<>();
        for (String name : names) {
            result.put(name + "Version", required(lanes, lane + "." + name));
        }
        result.put("springBootVersion",
                required(lanes, lane + (app.startsWith("grails-") ? ".grailsSpringBoot" : ".springBoot")));
        return result;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing in lanes.properties: " + key);
        }
        return value;
    }
}
