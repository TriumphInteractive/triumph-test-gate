package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the templates that a template includes. A name that is computed becomes a pattern, in the worst case
 * {@link ViewPattern#ANY}. The scan does not know comments, so an include that is commented out still counts.
 */
final class TemplateReferences {

    private static final char WILDCARD = ViewPattern.WILDCARD;
    private static final String ANY = String.valueOf(WILDCARD);

    private static final Pattern THYMELEAF_ATTRIBUTE = Pattern.compile(
            "\\b(?:th[:-](?:replace|insert|include|substituteby)"
                    + "|layout[:-](?:decorate|decorator|replace|insert|include))"
                    + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|(\\S))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PREPROCESSED = Pattern.compile("__.*?__", Pattern.DOTALL);
    private static final Pattern BARE_NAME = Pattern.compile("[\\w./\\-" + WILDCARD + "]+");
    private static final Pattern FRAGMENT_DECLARATION = Pattern.compile(
            "\\bth[:-]fragment\\s*=\\s*[\"']\\s*([\\w\\-]+)\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRAGMENT_CALL = Pattern.compile("::\\s*([\\w\\-]+)\\s*\\(");
    private static final Pattern FREEMARKER_DIRECTIVE = Pattern.compile("[<\\[]#(?:include|import)\\b([^>\\]]*)");
    private static final Pattern FREEMARKER_OPTIONAL = Pattern.compile("\\.get_?optional_?template\\s*\\(([^)]*)\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FREEMARKER_PART = Pattern.compile(
            "\\s*(?:\"([^\"]*)\"|'([^']*)'|[A-Za-z_][\\w.]*(?!\\s*[(?!\\w.]))\\s*");
    private static final Pattern MUSTACHE_TAG = Pattern.compile("\\{\\{\\s*([><=])\\s*([^}]*?)\\s*}}");

    /**
     * A layout receives its content as a parameter: {@code th:fragment="page(title, content)"} and
     * {@code th:replace="${content}"}. The callers know the template then, not the layout.
     */
    private static final class Thymeleaf {

        private final String raw;
        private final String content;
        private final Map<String, List<String>> fragments = new TreeMap<>();

        Thymeleaf(String raw) {
            this.raw = raw;
            content = decode(raw);
            Matcher declaration = FRAGMENT_DECLARATION.matcher(raw);
            while (declaration.find()) {
                fragments.put(declaration.group(1), Stream.of(declaration.group(2).split(",")).map(String::strip).toList());
            }
        }

        private static String decode(String text) {
            return text.replace("&quot;", "\"").replace("&#34;", "\"").replace("&apos;", "'").replace("&#39;", "'")
                    .replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&");
        }

        /** Contents of all <code>~{...}</code>; {@code null} stands for one that does not end. */
        private List<String> fragmentExpressions() {
            List<String> expressions = new ArrayList<>();
            for (int start = content.indexOf("~{"); start >= 0; start = content.indexOf("~{", start + 2)) {
                int end = closing(content, start + 2);
                expressions.add(end < 0 ? null : content.substring(start + 2, end));
            }
            return expressions;
        }

        /** Values of all attributes that include something; {@code null} stands for one without quotes. */
        private List<String> attributes() {
            List<String> values = new ArrayList<>();
            // Entities are decoded afterwards, because a decoded quote would end the value early.
            Matcher attribute = THYMELEAF_ATTRIBUTE.matcher(raw);
            while (attribute.find()) {
                String value = attribute.group(1) != null ? attribute.group(1) : attribute.group(2);
                values.add(value == null ? null : decode(value).strip());
            }
            return values;
        }

        /** Fragment name to the positions and names of the parameters that may decide which template is included. */
        void collectTemplateParameters(Map<String, Set<String>> parameters) {
            String expressions = String.join("\n", fragmentExpressions().toString(), attributes().toString());
            fragments.forEach((fragment, names) -> {
                for (int i = 0; i < names.size(); i++) {
                    if (Pattern.compile("\\$\\{\\s*" + Pattern.quote(names.get(i)) + "\\b").matcher(expressions).find()) {
                        parameters.computeIfAbsent(fragment, ignored -> new HashSet<>())
                                .addAll(List.of(String.valueOf(i), names.get(i)));
                    }
                }
            });
        }

        Set<ViewPattern> references(Map<String, Set<String>> templateParameters) {
            Set<ViewPattern> found = new LinkedHashSet<>();
            List<String> expressions = new ArrayList<>(fragmentExpressions());
            for (String expression : expressions) {
                add(found, expression == null ? ANY : fragmentTemplate(replaceParameters(expression)));
            }
            for (String value : attributes()) {
                add(found, value == null ? ANY : attributeTemplate(replaceParameters(value)));
                if (value != null) {
                    expressions.add(value);
                }
            }
            for (String expression : expressions) {
                Matcher call = FRAGMENT_CALL.matcher(expression == null ? "" : expression);
                while (call.find()) {
                    Set<String> relevant = templateParameters.getOrDefault(call.group(1), Set.of());
                    int end = closing(expression, call.end());
                    List<String> arguments = split(expression.substring(call.end(), end < 0 ? expression.length() : end));
                    for (int i = 0; i < arguments.size(); i++) {
                        Matcher named = Pattern.compile("(?s)\\s*([\\w\\-]+)\\s*=(?!=)(.*)").matcher(arguments.get(i));
                        String position = named.matches() ? named.group(1) : String.valueOf(i);
                        if (relevant.contains(position)) {
                            String argument = named.matches() ? named.group(2) : arguments.get(i);
                            add(found, attributeTemplate(replaceParameters(argument.strip())));
                        }
                    }
                }
            }
            return found;
        }

        /** A parameter behaves like a fragment expression that somebody else already looked at. */
        private String replaceParameters(String expression) {
            String result = expression;
            for (List<String> names : fragments.values()) {
                for (String name : names) {
                    result = result.replaceAll("\\$\\{\\s*" + Pattern.quote(name) + "\\s*}", "~{}");
                }
            }
            return result;
        }

        private static List<String> split(String arguments) {
            List<String> parts = new ArrayList<>();
            int depth = 0;
            boolean quoted = false;
            int start = 0;
            for (int i = 0; i < arguments.length(); i++) {
                char c = arguments.charAt(i);
                quoted ^= c == '\'';
                depth += quoted ? 0 : c == '{' || c == '(' ? 1 : c == '}' || c == ')' ? -1 : 0;
                if (c == ',' && depth == 0 && !quoted) {
                    parts.add(arguments.substring(start, i));
                    start = i + 1;
                }
            }
            parts.add(arguments.substring(start));
            return parts;
        }
    }

    private TemplateReferences() {
    }

    /** Thymeleaf fragments of all templates whose parameters decide what is included. */
    static Map<String, Set<String>> templateParameters(Collection<String> thymeleafContents) {
        Map<String, Set<String>> parameters = new TreeMap<>();
        thymeleafContents.forEach(content -> new Thymeleaf(content).collectTemplateParameters(parameters));
        return parameters;
    }

    /**
     * @param name               path of the template below the template directory, including its extension
     * @param templateParameters result of {@link #templateParameters}
     */
    static Set<ViewPattern> find(TemplateSettings.Engine engine, String name, String content,
                                 Map<String, Set<String>> templateParameters) {
        return switch (engine) {
            case THYMELEAF -> new Thymeleaf(content).references(templateParameters);
            case FREEMARKER -> freemarker(name, content);
            case MUSTACHE -> mustache(content);
        };
    }

    private static void add(Set<ViewPattern> found, String name) {
        ViewPattern pattern = name == null ? null : ViewPattern.ofViewName(name);
        if (pattern != null) {
            found.add(pattern);
        }
    }

    /** Position of the brace or parenthesis that closes the one before {@code from}, or -1. */
    private static int closing(String text, int from) {
        int depth = 1;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            depth += c == '{' || c == '(' ? 1 : c == '}' || c == ')' ? -1 : 0;
            if (depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The fragment expressions in the value are handled on their own; this looks at what is around them. */
    private static String attributeTemplate(String value) {
        if (!value.contains("~{")) {
            return fragmentTemplate(value);
        }
        StringBuilder outside = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            int end = value.startsWith("~{", i) ? closing(value, i + 2) : -1;
            if (end >= 0) {
                outside.append('F');
                i = end;
            } else {
                outside.append(value.charAt(i));
            }
        }
        String rest = outside.toString();
        return rest.matches("(?s)F(\\s*(::|\\?:\\s*[F_]).*)?|[^?]*\\?\\s*\\(?[F_]\\)?\\s*(:\\s*\\(?[F_]\\)?\\s*)?")
                ? null : ANY;
    }

    /** Template part of {@code template :: selector}, or {@code null} for the current template. */
    private static String fragmentTemplate(String expression) {
        int separator = topLevelSeparator(expression);
        String name = (separator < 0 ? expression : expression.substring(0, separator)).strip();
        if (name.isEmpty() || name.equals("this") || name.equals("~{}")) {
            return null;
        }
        name = PREPROCESSED.matcher(name).replaceAll(ANY).strip();
        Matcher parameters = Pattern.compile("(?s)([\\w./\\-" + WILDCARD + "]+)\\s*\\(.*\\)").matcher(name);
        if (parameters.matches()) {
            name = parameters.group(1);
        }
        return BARE_NAME.matcher(name).matches() ? name : concatenation(name);
    }

    private static int topLevelSeparator(String expression) {
        int depth = 0;
        for (int i = 0; i < expression.length() - 1; i++) {
            char c = expression.charAt(i);
            depth += c == '{' || c == '(' ? 1 : c == '}' || c == ')' ? -1 : 0;
            if (depth == 0 && expression.startsWith("::", i)) {
                return i;
            }
        }
        return -1;
    }

    /** Understands {@code 'a/' + ${b} + '/c'} and {@code |a/${b}/c|}; every other expression could be anything. */
    private static String concatenation(String expression) {
        if (expression.matches("\\|[^|]*\\|")) {
            return variablesToWildcards(expression.substring(1, expression.length() - 1));
        }
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\'') {
                int end = expression.indexOf('\'', i + 1);
                if (end < 0) {
                    return ANY;
                }
                name.append(expression, i + 1, end);
                i = end;
            } else if (c == '$' || c == '*' || c == '#' || c == '@') {
                int end = expression.startsWith("{", i + 1) ? closing(expression, i + 2) : -1;
                if (end < 0) {
                    return ANY;
                }
                name.append(WILDCARD);
                i = end;
            } else if (c != '+' && !Character.isWhitespace(c)) {
                return ANY;
            }
        }
        return name.toString();
    }

    private static String variablesToWildcards(String text) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if ("$*#@".indexOf(text.charAt(i)) >= 0 && text.startsWith("{", i + 1)) {
                int end = closing(text, i + 2);
                if (end < 0) {
                    return ANY;
                }
                name.append(WILDCARD);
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
                found.add(new ViewPattern(relativeTo(template, freemarkerName(expression))));
            }
        }
        if (content.contains("?interpret") || content.contains("?eval")) {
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
        if (name.charAt(0) == WILDCARD) {
            return name;
        }
        List<String> path = new ArrayList<>();
        if (!name.startsWith("/") && !name.contains("://")) {
            path.addAll(List.of(template.split("/")));
            path.removeLast();
        }
        for (String segment : name.replaceFirst("^.*://", "").split("/")) {
            if (segment.equals("..") && !path.isEmpty()) {
                path.removeLast();
            } else if (!segment.isEmpty() && !segment.equals(".")) {
                path.add(segment);
            }
        }
        return String.join("/", path);
    }

    private static Set<ViewPattern> mustache(String content) {
        Set<ViewPattern> found = new LinkedHashSet<>();
        Matcher tag = MUSTACHE_TAG.matcher(content);
        while (tag.find()) {
            // Other delimiters hide every following tag from this scan.
            boolean known = !tag.group(1).equals("=") && tag.group(2).matches("[\\w./\\-]+");
            add(found, known ? tag.group(2) : ANY);
        }
        return found;
    }
}
