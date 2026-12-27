package com.triumphinteractive.testgate.grails;

import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * One entry of a {@code UrlMappings} class.
 *
 * @param method     HTTP method or {@code *}
 * @param pattern    as written, for example {@code /products/$sku}, or a status code
 * @param controller {@code null} if the mapping names none
 * @param view       {@code null} if the mapping names none
 */
record UrlMapping(String method, String pattern, Name controller, Name view) {

    private static final Pattern VARIABLE = Pattern.compile("\\$\\{?\\w+}?");
    private static final Pattern HOST = Pattern.compile("^https?://[^/]+");
    private static final Pattern QUERY = Pattern.compile("[?#].*$");

    boolean hasControllerVariable() {
        return controller == null && pattern.contains("$controller");
    }

    UrlMapping forController(String name) {
        return new UrlMapping(method, pattern.replace("$controller?", name).replace("$controller", name),
                Name.literal(name), view);
    }

    /** Whether a test that mentions this path, or a path that starts with it if it ends with a slash, can get here. */
    boolean matches(String path) {
        String address = address(path);
        return address != null && addresses().test(address);
    }

    /** The part of a string that a mapping matches, or {@code null} if the string is no address. */
    static String address(String text) {
        if (text.indexOf('/') < 0) {
            return null;
        }
        String address = HOST.matcher(text).replaceFirst("");
        address = QUERY.matcher(address).replaceFirst("");
        return address.startsWith("/") ? address : null;
    }

    /** Like {@link #matches} for many results of {@link #address}. */
    Predicate<String> addresses() {
        Pattern regex = regex();
        return address -> regex.matcher(address).matches()
                || address.endsWith("/") && regex.matcher(address + "x").matches();
    }

    private Pattern regex() {
        String text = pattern.replace("(.$format)", "\u0001").replace("(.${format})", "\u0001");
        StringBuilder regex = new StringBuilder();
        for (String segment : text.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            String suffix = "";
            while (segment.endsWith("\u0001?") || segment.endsWith("\u0001")) {
                segment = segment.substring(0, segment.lastIndexOf('\u0001'));
                suffix = "(?:\\.[^/]+)?";
            }
            boolean optional = segment.endsWith("?");
            String body = part(optional ? segment.substring(0, segment.length() - 1) : segment);
            regex.append(optional ? "(?:/" + body + ")?" : "/" + body).append(suffix);
        }
        return Pattern.compile(regex + "/?");
    }

    private static String part(String segment) {
        if (segment.equals("**") || segment.startsWith("$") && segment.endsWith("**")) {
            return ".*";
        }
        StringBuilder regex = new StringBuilder();
        int end = 0;
        var variables = VARIABLE.matcher(segment.replace("*", "$any"));
        String text = segment.replace("*", "$any");
        while (variables.find()) {
            regex.append(Pattern.quote(text.substring(end, variables.start()))).append("[^/]*");
            end = variables.end();
        }
        return regex.append(Pattern.quote(text.substring(end))).toString();
    }
}
