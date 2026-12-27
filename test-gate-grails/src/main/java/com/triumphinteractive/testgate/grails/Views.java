package com.triumphinteractive.testgate.grails;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The GSP files below {@code grails-app/views}, by path without the extension, for example {@code order/_summary}.
 *
 * <p>Relative names belong to a context, the view directory of the controller that handles the request.
 */
final class Views {

    /** Context of a page that can be rendered during a request of any controller. */
    static final String ANY_CONTEXT = "*";
    /** Like {@link #ANY_CONTEXT}, for pages rendered outside a request cycle, which never get a layout by convention. */
    static final String DETACHED_CONTEXT = "?";

    private static final String LOCATION = "grails-app/views";

    private final Set<String> paths;

    Views(Collection<String> paths) {
        this.paths = new TreeSet<>(paths);
    }

    Set<String> paths() {
        return paths;
    }

    Set<String> views(Name name, String context) {
        return resolve(name, context, false);
    }

    Set<String> templates(Name name, String context) {
        return resolve(name, context, true);
    }

    Set<String> layouts(Name name) {
        return name.dynamic() || !name.text().isEmpty()
                ? find(normalize("layouts/" + name.text()), name.dynamic()) : Set.of();
    }

    Set<String> below(String directory) {
        return matching(path -> path.startsWith(directory + "/"));
    }

    /**
     * Templates that the fields plugin can choose: below a directory {@code _fields}, and below the directory of the
     * controller, which can be in one of its namespace.
     */
    Set<String> fieldTemplates(String context) {
        boolean any = context.equals(ANY_CONTEXT) || context.equals(DETACHED_CONTEXT);
        List<String> owners = List.of(context.split("/"));
        return matching(path -> {
            String[] segments = path.split("/");
            return isTemplate(path) && segments.length > 1 && (("/" + path).contains("/_fields/")
                    || (any ? segments.length > 2 : owners.contains(segments[0]) || owners.contains(segments[1])));
        });
    }

    static boolean isTemplate(String path) {
        return path.startsWith("_", path.lastIndexOf('/') + 1);
    }

    private Set<String> resolve(Name name, String context, boolean template) {
        String text = withoutLocation(name.text());
        if (text.isEmpty() && !name.dynamic()) {
            return Set.of();
        }
        if (text.isEmpty()) {
            return matching(path -> isTemplate(path) == template);
        }
        Set<String> found = new TreeSet<>(find(file(text, name.dynamic(), template), name.dynamic()));
        if (!text.startsWith("/")) {
            String relative = file(text, name.dynamic(), template);
            if (context.equals(ANY_CONTEXT) || context.equals(DETACHED_CONTEXT)) {
                found.addAll(matching(path -> name.dynamic()
                        ? ("/" + path).contains("/" + relative) : path.endsWith("/" + relative)));
            } else {
                found.addAll(find(normalize(context + "/" + relative), name.dynamic()));
            }
        }
        return found;
    }

    private Set<String> find(String path, boolean prefix) {
        if (prefix) {
            return matching(candidate -> candidate.startsWith(path));
        }
        return paths.contains(path) ? Set.of(path) : Set.of();
    }

    private Set<String> matching(Predicate<String> predicate) {
        Set<String> result = new TreeSet<>();
        paths.stream().filter(predicate).forEach(result::add);
        return result;
    }

    private static String withoutLocation(String text) {
        String result = text.startsWith("/WEB-INF") ? text.substring("/WEB-INF".length()) : text;
        // Also after "./" or the directory of the project.
        int at = ("/" + result).indexOf("/" + LOCATION);
        if (at >= 0) {
            result = result.substring(at + LOCATION.length());
        }
        return result.endsWith(".gsp") ? result.substring(0, result.length() - 4) : result;
    }

    private static String file(String text, boolean dynamic, boolean template) {
        int slash = text.lastIndexOf('/') + 1;
        String last = text.substring(slash);
        String directory = text.substring(0, slash);
        return normalize(directory + (template && !(dynamic && last.isEmpty()) ? "_" : "") + last);
    }

    /** Resolves {@code .} and {@code ..} and removes a leading slash. A trailing slash stays. */
    private static String normalize(String path) {
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : path.split("/")) {
            if (segment.equals("..")) {
                segments.pollLast();
            } else if (!segment.isEmpty() && !segment.equals(".")) {
                segments.addLast(segment);
            }
        }
        return String.join("/", segments) + (path.endsWith("/") && !segments.isEmpty() ? "/" : "");
    }
}
