package com.triumphinteractive.testgate.spring.graph;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Where a template engine looks for templates, according to the configuration files of the project.
 *
 * @param engine      which syntax applies
 * @param directories class path directories without a leading slash, with a trailing one
 * @param suffixes    file name endings that a view name leaves out
 * @param unresolved  why the configuration cannot be understood statically, or {@code null}
 */
record TemplateSettings(Engine engine, List<String> directories, List<String> suffixes, String unresolved) {

    enum Engine {
        THYMELEAF("spring.thymeleaf.", List.of("prefix"), List.of(".html")),
        FREEMARKER("spring.freemarker.", List.of("templateloaderpath", "prefix"), List.of(".ftlh", ".ftl")),
        MUSTACHE("spring.mustache.", List.of("prefix"), List.of(".mustache"));

        final String keys;
        private final List<String> locationKeys;
        private final List<String> suffixes;

        Engine(String keys, List<String> locationKeys, List<String> suffixes) {
            this.keys = keys;
            this.locationKeys = locationKeys;
            this.suffixes = suffixes;
        }
    }

    private static final Pattern CONFIG_FILE = Pattern.compile("(application|bootstrap).*\\.(properties|ya?ml)");
    private static final Pattern YAML_ENTRY =
            Pattern.compile("( *)(?:- +)?([\"']?)([\\w.\\-\\[\\]]+)\\2 *:(?: +(.*))?");

    /** @param strings all string constants of the project, which may set properties in tests */
    static List<TemplateSettings> read(List<Path> resourceDirs, Set<String> strings) throws IOException {
        Map<String, Set<String>> values = new TreeMap<>();
        for (Path directory : resourceDirs) {
            for (Path parent : List.of(directory, directory.resolve("config"))) {
                if (!Files.isDirectory(parent)) {
                    continue;
                }
                List<Path> files;
                try (Stream<Path> entries = Files.list(parent)) {
                    files = entries.filter(Files::isRegularFile)
                            .filter(file -> CONFIG_FILE.matcher(file.getFileName().toString()).matches())
                            .sorted().toList();
                }
                for (Path file : files) {
                    // Latin 1 accepts every byte. The interesting keys and values are ASCII.
                    String text = Files.readString(file, StandardCharsets.ISO_8859_1);
                    if (file.toString().endsWith(".properties")) {
                        readProperties(text, values);
                    } else {
                        readYaml(text, values);
                    }
                }
            }
        }
        List<TemplateSettings> settings = new ArrayList<>();
        for (Engine engine : Engine.values()) {
            settings.add(resolve(engine, values, strings));
        }
        return settings;
    }

    private static void readProperties(String text, Map<String, Set<String>> values) throws IOException {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(text));
        } catch (IllegalArgumentException e) {
            add(values, "spring", "?" + e.getMessage());
        }
        for (String key : properties.stringPropertyNames()) {
            add(values, key, properties.getProperty(key));
        }
    }

    /**
     * Reads the nested keys and single-line values. Anything else (lists, flow maps, anchors) becomes a value that
     * {@link #resolve} does not accept.
     */
    static void readYaml(String text, Map<String, Set<String>> values) {
        record Level(int indent, String key) {
        }

        Deque<Level> levels = new ArrayDeque<>();
        for (String line : text.lines().toList()) {
            Matcher entry = YAML_ENTRY.matcher(line);
            if (line.isBlank() || line.strip().startsWith("#")) {
                continue;
            }
            if (!entry.matches()) {
                if (!levels.isEmpty()) {
                    add(values, path(levels.stream().map(Level::key).toList()), "?" + line.strip());
                }
                continue;
            }
            int indent = entry.group(1).length();
            while (!levels.isEmpty() && levels.peekLast().indent() >= indent) {
                levels.removeLast();
            }
            levels.addLast(new Level(indent, entry.group(3)));
            String value = entry.group(4) == null ? "" : entry.group(4).strip();
            if (value.matches("([\"']).*\\1( +#.*)?")) {
                value = value.substring(1, value.indexOf(value.charAt(0), 1));
            } else {
                value = value.replaceAll("(^| +)#.*$", "").strip();
            }
            if (!value.isEmpty()) {
                add(values, path(levels.stream().map(Level::key).toList()), value);
            }
        }
    }

    private static String path(List<String> keys) {
        return String.join(".", keys);
    }

    private static void add(Map<String, Set<String>> values, String key, String value) {
        String canonical = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        values.computeIfAbsent(canonical, ignored -> new TreeSet<>()).add(value.strip());
    }

    private static TemplateSettings resolve(Engine engine, Map<String, Set<String>> values, Set<String> strings) {
        String problem = null;
        for (String text : strings) {
            String canonical = text.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
            if (canonical.startsWith(engine.keys) && Stream.concat(Stream.of("suffix", "settings"),
                    engine.locationKeys.stream()).anyMatch(key -> canonical.startsWith(engine.keys + key))) {
                problem = "a class sets " + text;
            }
        }
        Set<String> locations = new TreeSet<>();
        for (Map.Entry<String, Set<String>> entry : values.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue().iterator().next();
            if ((key + ".").equals(engine.keys) || key.equals("spring")
                    || key.startsWith(engine.keys + "settings") && key.contains("auto")) {
                problem = "cannot interpret the configuration of " + key;
            }
            if (engine.locationKeys.stream().anyMatch(name -> key.startsWith(engine.keys + name))) {
                if (entry.getValue().size() > 1 || !value.matches("[^$?*&\\[{]+")) {
                    problem = "cannot resolve " + key;
                } else {
                    locations.add(value);
                }
            }
        }
        List<String> directories = new ArrayList<>();
        if (locations.size() > 1) {
            problem = "several template locations";
        } else if (locations.isEmpty()) {
            directories.add("templates/");
        } else {
            for (String location : locations.iterator().next().split(",")) {
                if (!location.strip().matches("classpath\\*?:.*")) {
                    problem = "templates outside the class path: " + location;
                } else {
                    String directory = location.substring(location.indexOf(':') + 1).strip().replaceAll("^/+|/+$", "");
                    directories.add(directory.isEmpty() ? "" : directory + "/");
                }
            }
        }
        List<String> suffixes = engine.suffixes;
        Set<String> suffix = values.get(engine.keys + "suffix");
        if (suffix != null) {
            if (suffix.size() > 1 || !suffix.iterator().next().matches("\\.[\\w.]+")) {
                problem = "cannot resolve " + engine.keys + "suffix";
            } else {
                suffixes = List.copyOf(suffix);
            }
        }
        return problem == null
                ? new TemplateSettings(engine, directories, suffixes, null)
                : new TemplateSettings(engine, List.of("templates/"), engine.suffixes, problem);
    }
}
