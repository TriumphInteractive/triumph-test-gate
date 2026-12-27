package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The table of SQL error codes that a project can add to the one of Spring: a file with bean definitions. */
final class ErrorCodeTable {

    static final String FILE = "sql-error-codes.xml";
    /** A row of the table. */
    static final String ROW = "org.springframework.jdbc.support.SQLErrorCodes";

    private static final int MAX_BYTES = 1 << 20;
    private static final Pattern PROLOG = Pattern.compile("(?s)<!--.*?-->|<[?].*?[?]>|<!DOCTYPE[^>\\[]*>");
    private static final Pattern TAG = Pattern.compile(
            "<(/?)([\\w:.-]+)((?:\\s+[\\w:.-]+\\s*=\\s*(?:\"[^\"<]*\"|'[^'<]*'))*)\\s*/?>");
    private static final Pattern ATTRIBUTE = Pattern.compile("([\\w:.-]+)\\s*=\\s*[\"']([^\"']*)[\"']");
    /** The elements with their attributes. */
    private static final Map<String, Set<String>> TAGS = Map.of(
            "beans", Set.of("xmlns", "xmlns:xsi", "xsi:schemaLocation"),
            "bean", Set.of("id", "name", "class"),
            "property", Set.of("name", "value"),
            "list", Set.of(),
            "value", Set.of(),
            "description", Set.of());
    /** Properties of a row that hold texts, and the class of a translator. A nested property would call its setters. */
    private static final Pattern PROPERTIES = Pattern.compile("[a-zA-Z]+Codes|databaseProductNames?"
            + "|useSqlStateForTranslation|customSqlExceptionTranslatorClass");
    /** Another one can have a handler that makes beans from the same elements. */
    private static final String BEANS = "http://www.springframework.org/schema/beans";

    private ErrorCodeTable() {
    }

    /**
     * Whether the file has only rows with codes and names of translators. Then the only code of the project that can run
     * for it is the constructor of a translator. Anything else, such as a factory method, can compute the codes.
     */
    static boolean hasOnlyRows(URL file) {
        try (InputStream in = file.openStream()) {
            byte[] bytes = in.readNBytes(MAX_BYTES + 1);
            return bytes.length <= MAX_BYTES && hasOnlyRows(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    static boolean hasOnlyRows(String xml) {
        String text = PROLOG.matcher(xml).replaceAll("");
        // An expression, a placeholder, or an entity stands for something else.
        if (text.contains("#{") || text.contains("${") || text.contains("&")) {
            return false;
        }
        boolean found = false;
        Matcher tags = TAG.matcher(text);
        while (tags.find()) {
            String tag = tags.group(2);
            if (!TAGS.containsKey(tag)) {
                return false;
            }
            boolean row = false;
            Matcher attributes = ATTRIBUTE.matcher(tags.group(3));
            while (attributes.find()) {
                String name = attributes.group(1);
                String value = attributes.group(2);
                if (!TAGS.get(tag).contains(name) || name.equals("xmlns") && !value.equals(BEANS)
                        || tag.equals("property") && name.equals("name") && !PROPERTIES.matcher(value).matches()) {
                    return false;
                }
                row |= name.equals("class") && value.equals(ROW);
            }
            if (tag.equals("bean") && tags.group(1).isEmpty() && !row) {
                return false;
            }
            found |= row;
        }
        return found && tags.replaceAll("").indexOf('<') < 0;
    }
}
