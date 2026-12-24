package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
        // Thymeleaf evaluates preprocessing expressions in the names that a controller returns.
        String name = normalize((fragment < 0 ? value : value.substring(0, fragment)).strip()
                .replaceAll("__\\$\\{.*?}__", String.valueOf(WILDCARD)));
        return name.isEmpty() ? null : new ViewPattern(name);
    }

    /** Resolves {@code .}, {@code ..}, and repeated slashes, like the resource loaders do. */
    static String normalize(String name) {
        List<String> path = new ArrayList<>();
        for (String segment : name.split("/")) {
            if (segment.equals("..")) {
                if (path.stream().anyMatch(part -> part.indexOf(WILDCARD) >= 0)) {
                    // The variable part may contain slashes itself.
                    return ANY.text();
                }
                if (!path.isEmpty()) {
                    path.removeLast();
                }
            } else if (!segment.isEmpty() && !segment.equals(".")) {
                path.add(segment);
            }
        }
        return String.join("/", path);
    }

    /**
     * Adds this name of a template that the application really looks up. A variable part can contain {@code ..} or a
     * path of its own, so a computed name can lead to any template: {@code parts/*}{@code /slot} to {@code slot}, for
     * example. The pattern itself stays, because it tells which templates are meant.
     */
    void addTo(Set<ViewPattern> names) {
        names.add(this);
        if (!literal()) {
            names.add(ANY);
        }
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
