package com.triumphinteractive.testgate.gradle.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/** Coordinates of the other modules, which are released together with the plugin. */
public record PluginInfo(String group, String version) {

    public static PluginInfo load() {
        Properties properties = new Properties();
        try (InputStream in = PluginInfo.class.getResourceAsStream("plugin.properties")) {
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new PluginInfo(properties.getProperty("group"), properties.getProperty("version"));
    }

    public String module(String name) {
        return group + ":" + name + ":" + version;
    }
}
