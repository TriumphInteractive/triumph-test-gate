package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the templates that a template includes. A name that is computed becomes a pattern, in the worst case
 * {@link ViewPattern#ANY}. The scan does not know comments, so an include that is commented out still counts.
 */
final class TemplateReferences {

    private static final char WILDCARD = ViewPattern.WILDCARD;
    private static final String ANY = ViewPattern.ANY.text();

    private static final Pattern FREEMARKER_DIRECTIVE = Pattern.compile("[<\\[]#(?:include|import)\\b([^>\\]]*)");
    private static final Pattern FREEMARKER_OPTIONAL = Pattern.compile("\\.get_?optional_?template\\s*\\(([^)]*)\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FREEMARKER_PART = Pattern.compile(
            "\\s*(?:\"([^\"]*)\"|'([^']*)'|[A-Za-z_][\\w.]*(?!\\s*[(?!\\w.]))\\s*");
    private static final Pattern MUSTACHE_TAG = Pattern.compile("\\{\\{\\s*([><=])\\s*([^}]*?)\\s*}}");

    /**
     * @param id      any unique key
     * @param name    path of the template below the template directory, including its extension
     * @param names   all names that select the template
     * @param content {@code null} if the file cannot be read as text
     */
    record Source(String id, TemplateSettings.Engine engine, String name, Set<String> names, String content) {
    }

    /** @param problem why the scan gave up, or {@code null}. The template may include anything then */
    record Includes(Set<ViewPattern> patterns, String problem) {
    }

    private TemplateReferences() {
    }

    /** @param rendered whether a class may render the template with one of these names as a view */
    static Map<String, Includes> find(Collection<Source> sources, Predicate<Set<String>> rendered) {
        Map<String, Includes> includes = new TreeMap<>();
        Map<String, ThymeleafTemplate> thymeleaf = new TreeMap<>();
        for (Source source : sources) {
            if (source.content() == null) {
                includes.put(source.id(), new Includes(Set.of(ViewPattern.ANY), "not valid UTF-8"));
            } else if (source.engine() == TemplateSettings.Engine.THYMELEAF) {
                guarded(source.id(), includes, () -> thymeleaf.put(source.id(), new ThymeleafTemplate(source.content())));
            }
        }
        for (Source source : sources) {
            ThymeleafTemplate template = thymeleaf.get(source.id());
            if (template != null) {
                thymeleaf.forEach((id, caller) ->
                        guarded(id, includes, () -> caller.checkCallsOf(template, source.names())));
                if (rendered.test(source.names())) {
                    template.renderedAsAView();
                }
            }
        }
        Map<String, Set<String>> parameters = new TreeMap<>();
        thymeleaf.forEach((id, template) ->
                guarded(id, includes, () -> template.collectTemplateParameters(parameters)));
        Map<String, List<List<String>>> calls = new TreeMap<>();
        thymeleaf.forEach((id, template) -> guarded(id, includes, () -> template.collectCalls(calls)));
        for (Source source : sources) {
            if (!includes.containsKey(source.id())) {
                guarded(source.id(), includes, () -> includes.put(source.id(), new Includes(switch (source.engine()) {
                    case THYMELEAF -> thymeleaf.get(source.id()).includes(parameters, calls);
                    case FREEMARKER -> freemarker(source.name(), source.content());
                    case MUSTACHE -> mustache(source.content());
                }, null)));
            }
        }
        return includes;
    }

    /** A template that the scan stumbles over must not stop the analysis of the project. */
    private static void guarded(String id, Map<String, Includes> includes, Runnable scan) {
        try {
            scan.run();
        } catch (RuntimeException | StackOverflowError e) {
            includes.put(id, new Includes(Set.of(ViewPattern.ANY), "cannot be parsed: " + e));
        }
    }

    /** Position of the brace or parenthesis that closes the one before {@code from}, or -1. */
    static int closing(String text, int from) {
        int depth = 1;
        boolean quoted = false;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            quoted ^= c == '\'';
            depth += quoted ? 0 : c == '{' || c == '(' ? 1 : c == '}' || c == ')' ? -1 : 0;
            if (depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Text for the content of <code>${...}</code>, see {@link ThymeleafTemplate#KNOWN}. */
    static String variable(String expression) {
        return expression.startsWith(ThymeleafTemplate.KNOWN) ? expression.substring(1) : ANY;
    }

    static String variablesToWildcards(String text) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if ("$*#@".indexOf(text.charAt(i)) >= 0 && text.startsWith("{", i + 1)) {
                int end = closing(text, i + 2);
                if (end < 0) {
                    return ANY;
                }
                name.append(variable(text.substring(i + 2, end)));
                i = end;
            } else {
                name.append(text.charAt(i));
            }
        }
        return name.toString();
    }

    private static Set<ViewPattern> freemarker(String template, String content) {
        Set<ViewPattern> found = new LinkedHashSet<>();
        for (Pattern pattern : List.of(FREEMARKER_DIRECTIVE, FREEMARKER_OPTIONAL)) {
            Matcher directive = pattern.matcher(content);
            while (directive.find()) {
                String expression = directive.group(1).strip().replaceAll("/$", "")
                        .replaceAll("\\s+as\\s+\\w+\\s*$", "")
                        .replaceAll("(\\s+(parse|encoding|ignore_missing)\\s*=\\s*[^\\s]+)+\\s*$", "");
                String written = freemarkerName(expression);
                String name = relativeTo(template, written);
                ViewPattern include = new ViewPattern(name.isEmpty() ? ANY : name);
                if (written.indexOf(WILDCARD) >= 0) {
                    include.addTo(found);
                } else {
                    found.add(include);
                }
            }
        }
        if (content.contains("?interpret") || content.contains("?eval") || content.contains("include_page")) {
            found.add(ViewPattern.ANY);
        }
        return found;
    }

    private static String freemarkerName(String expression) {
        StringBuilder name = new StringBuilder();
        Matcher part = FREEMARKER_PART.matcher(expression);
        int position = 0;
        while (part.region(position, expression.length()).lookingAt()) {
            String literal = part.group(1) != null ? part.group(1) : part.group(2);
            if (literal != null && (literal.contains("\\") || literal.contains("[="))) {
                return ANY;
            }
            name.append(literal == null ? ANY : variablesToWildcards(literal));
            position = part.end();
            if (position == expression.length()) {
                return name.toString();
            }
            if (expression.charAt(position++) != '+') {
                return ANY;
            }
        }
        return ANY;
    }

    /** FreeMarker resolves names against the directory of the including template. */
    private static String relativeTo(String template, String name) {
        if (name.indexOf('*') >= 0) {
            // Acquisition: the file may be in any parent directory.
            return WILDCARD + name.substring(name.lastIndexOf('*') + 1).replaceAll("^/", "");
        }
        if (name.isEmpty() || name.charAt(0) == WILDCARD) {
            return name;
        }
        String directory = template.substring(0, template.lastIndexOf('/') + 1);
        return ViewPattern.normalize(name.startsWith("/") ? name
                : name.contains("://") ? name.replaceFirst("^.*://", "") : directory + name);
    }

    private static Set<ViewPattern> mustache(String content) {
        Set<ViewPattern> found = new LinkedHashSet<>();
        Matcher tag = MUSTACHE_TAG.matcher(content);
        while (tag.find()) {
            // Other delimiters hide every following tag from this scan.
            boolean known = !tag.group(1).equals("=") && tag.group(2).matches("[\\w./\\-]+");
            ViewPattern pattern = known ? ViewPattern.ofViewName(tag.group(2)) : ViewPattern.ANY;
            if (pattern != null) {
                found.add(pattern);
            }
        }
        return found;
    }
}
