package com.triumphinteractive.testgate.spring.graph;

import java.util.regex.Pattern;

/**
 * Name of a view or template in which {@link #WILDCARD} stands for a part that is only known at run time.
 *
 * <p>The wildcard is the character that {@code StringConcatFactory} recipes use for an argument.
 */
record ViewPattern(String text) implements Comparable<ViewPattern> {

    static final char WILDCARD = '\u0001';
    static final ViewPattern ANY = new ViewPattern(String.valueOf(WILDCARD));

    /** Interprets the view name that a handler returned; {@code null} if no template is rendered. */
    static ViewPattern ofViewName(String value) {
        if (value.startsWith("redirect:") || value.startsWith("forward:")) {
            return null;
        }
        int fragment = value.indexOf("::");
        String name = (fragment < 0 ? value : value.substring(0, fragment)).strip();
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name.isEmpty() ? null : new ViewPattern(name);
    }

    /** Nothing about the name is known, so it could be any template. */
    boolean any() {
        return !literal() && text.chars().noneMatch(Character::isLetterOrDigit);
    }

    boolean literal() {
        return text.indexOf(WILDCARD) < 0;
    }

    boolean matches(String name) {
        if (literal()) {
            return text.equals(name);
        }
        if (any()) {
            return true;
        }
        StringBuilder regex = new StringBuilder();
        for (String part : text.split(String.valueOf(WILDCARD), -1)) {
            regex.append(regex.isEmpty() ? "" : ".*").append(part.isEmpty() ? "(?:)" : Pattern.quote(part));
        }
        return Pattern.matches(regex.toString(), name);
    }

    @Override
    public int compareTo(ViewPattern other) {
        return text.compareTo(other.text);
    }
}
