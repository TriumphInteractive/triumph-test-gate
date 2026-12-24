package com.triumphinteractive.testgate.proof;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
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
        boolean grails = app.equals("grails-app");
        SortedMap<String, String> result = new TreeMap<>();
        // A Grails application takes all other versions from the Grails BOM.
        for (String name : grails ? List.of("grails") : List.of("groovy", "spock", "junit", "springBoot")) {
            String value = lanes.getProperty(lane + "." + name);
            if (value == null) {
                throw new IllegalArgumentException("Missing in lanes.properties: " + lane + "." + name);
            }
            result.put(name + "Version", value);
        }
        return result;
    }
}
