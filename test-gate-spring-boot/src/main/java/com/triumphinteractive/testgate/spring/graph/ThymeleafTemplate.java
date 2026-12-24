package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The includes of one Thymeleaf template.
 *
 * <p>A layout receives its content as a parameter: {@code th:fragment="page(title, content)"} and
 * {@code th:replace="${content}"}. The callers know the template then, not the layout. That holds only inside the element
 * that declares the parameter, and only if nobody renders the element without passing parameters. In every other case
 * {@code ${content}} is a variable of unknown origin.
 */
final class ThymeleafTemplate {

    private static final String ANY = ViewPattern.ANY.text();
    /** Stands for a parameter whose value comes from a caller. Not part of any valid expression. */
    private static final String PARAMETER = "\u0002";
    private static final Pattern INCLUDE = Pattern.compile(
            "\\b(?:th[:-](?:replace|insert|include|substituteby)"
                    + "|layout[:-](?:decorate|decorator|replace|insert|include))"
                    + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|(\\S))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCAL_VARIABLES = Pattern.compile(
            "\\bth[:-](?:with|each)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRAGMENT = Pattern.compile(
            "\\bth[:-]fragment\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|(\\S))", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIGNATURE = Pattern.compile("(?s)\\s*([\\w\\-]+)\\s*(?:\\(([^)]*)\\))?\\s*");
    private static final Pattern MARKUP = Pattern.compile("(?s)<!--.*?-->|<(/?)([a-zA-Z][\\w:.\\-]*)"
            + "((?:[^>\"'/]++|/(?!>)|\"[^\"]*+\"|'[^']*+')*+)(/?)>");
    private static final Pattern PREPROCESSED = Pattern.compile("__.*?__", Pattern.DOTALL);
    private static final Pattern BARE_NAME = Pattern.compile("[\\w./\\-" + ViewPattern.WILDCARD + "]+");
    private static final Pattern CALL = Pattern.compile("::\\s*([\\w\\-]+)\\s*\\(");
    private static final Set<String> VOID = Set.of("area", "base", "br", "col", "embed", "hr", "img", "input", "link",
            "meta", "param", "source", "track", "wbr");
    /** HTML closes these implicitly, so the text does not show where they end. */
    private static final Set<String> CLOSED_IMPLICITLY = Set.of("p", "li", "dt", "dd", "option", "optgroup", "tr", "td",
            "th", "thead", "tbody", "tfoot", "colgroup", "caption", "rt", "rp");

    /** @param text {@code null} if the expression does not end */
    private record Expression(String text, int position) {
    }

    /** @param end -1 if the scope is unclear */
    private record Fragment(String name, List<String> parameters, int start, int end, Set<String> ancestors) {

        boolean contains(int position) {
            return end < 0 || start <= position && position < end;
        }
    }

    private final String raw;
    private final List<Fragment> fragments = new ArrayList<>();
    private final List<Expression> expressions = new ArrayList<>();
    private final List<Expression> attributes = new ArrayList<>();
    private final Set<String> shadowed = new HashSet<>();
    private boolean calledWithoutParameters;

    ThymeleafTemplate(String raw) {
        this.raw = raw;
        readFragments();
        readExpressions();
        Matcher variables = LOCAL_VARIABLES.matcher(raw);
        while (variables.find()) {
            Matcher name = Pattern.compile("([\\w\\-]+)\\s*[=:,]").matcher(decode(value(variables)));
            while (name.find()) {
                shadowed.add(name.group(1));
            }
        }
    }

    private static String value(Matcher attribute) {
        return attribute.group(1) != null ? attribute.group(1) : attribute.group(2);
    }

    private static String decode(String text) {
        return text.replace("&quot;", "\"").replace("&#34;", "\"").replace("&apos;", "'").replace("&#39;", "'")
                .replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&");
    }

    private void readFragments() {
        record Element(String tag, int start, List<Fragment> declared) {
        }

        Deque<Element> open = new ArrayDeque<>();
        Set<Integer> seen = new HashSet<>();
        Matcher markup = MARKUP.matcher(raw);
        for (int from = 0; markup.find(from); from = markup.end()) {
            if (markup.group(2) == null) {
                continue;
            }
            String tag = markup.group(2).toLowerCase(Locale.ROOT);
            if (markup.group(1).isEmpty()) {
                Set<String> ancestors = new TreeSet<>(open.stream().map(Element::tag).toList());
                List<Fragment> declared = new ArrayList<>();
                Matcher declaration = FRAGMENT.matcher(raw).region(markup.start(3), markup.end(3));
                while (declaration.find()) {
                    seen.add(declaration.start());
                    declared.add(fragment(declaration, markup.start(), ancestors));
                }
                if (VOID.contains(tag) || !markup.group(4).isEmpty()) {
                    declared.forEach(fragment -> close(fragment, markup.end()));
                } else {
                    open.addLast(new Element(tag, markup.start(), declared));
                }
                if (markup.group(4).isEmpty() && (tag.equals("script") || tag.equals("style"))) {
                    // Searches the text as it is: changing its case can change its length.
                    Matcher end = Pattern.compile("</" + tag + "\\s*>", Pattern.CASE_INSENSITIVE).matcher(raw);
                    if (!end.find(markup.end()) || !markup.find(end.start()) || markup.end() != end.end()) {
                        break;
                    }
                    declared.forEach(fragment -> close(fragment, markup.end()));
                    open.removeLast();
                }
            } else if (!open.isEmpty() && open.peekLast().tag().equals(tag)) {
                boolean clear = !CLOSED_IMPLICITLY.contains(tag);
                open.removeLast().declared().forEach(fragment -> close(fragment, clear ? markup.end() : -1));
            } else {
                // Not balanced: the elements that are open now have no reliable end.
                open.forEach(element -> element.declared().forEach(fragment -> close(fragment, -1)));
                open.clear();
            }
        }
        open.forEach(element -> element.declared().forEach(fragment -> close(fragment, -1)));
        // Declarations in comments, scripts, or broken markup.
        Matcher declaration = FRAGMENT.matcher(raw);
        while (declaration.find()) {
            if (!seen.contains(declaration.start())) {
                close(fragment(declaration, declaration.start(), Set.of()), -1);
            }
        }
    }

    private static Fragment fragment(Matcher declaration, int start, Set<String> ancestors) {
        String value = value(declaration);
        Matcher signature = SIGNATURE.matcher(value == null ? "" : decode(value));
        if (!signature.matches()) {
            return new Fragment("", List.of(), start, -1, ancestors);
        }
        List<String> parameters = signature.group(2) == null || signature.group(2).isBlank() ? List.of()
                : Arrays.stream(signature.group(2).split(",")).map(String::strip).toList();
        return new Fragment(signature.group(1), parameters, start, -1, ancestors);
    }

    private void close(Fragment fragment, int end) {
        fragments.add(new Fragment(fragment.name(), fragment.parameters(), fragment.start(), end, fragment.ancestors()));
    }

    private void readExpressions() {
        for (int start = raw.indexOf("~{"); start >= 0; start = raw.indexOf("~{", start + 2)) {
            String rest = decode(raw.substring(start + 2));
            int end = TemplateReferences.closing(rest, 0);
            expressions.add(new Expression(end < 0 ? null : rest.substring(0, end), start));
        }
        Matcher attribute = INCLUDE.matcher(raw);
        while (attribute.find()) {
            String value = value(attribute);
            attributes.add(new Expression(value == null ? null : decode(value).strip(), attribute.start()));
        }
    }

    /** Parameters whose value at this position must come from a caller. */
    private List<String> parametersAt(int position) {
        List<Fragment> around = fragments.stream().filter(fragment -> fragment.contains(position)).toList();
        if (calledWithoutParameters || around.size() != 1 || around.getFirst().end() < 0) {
            return List.of();
        }
        return around.getFirst().parameters().stream().filter(name -> !shadowed.contains(name)).toList();
    }

    /** Marks the parameters, see {@link #PARAMETER}. */
    private String replaceParameters(Expression expression) {
        String result = expression.text();
        for (String name : parametersAt(expression.position())) {
            result = result.replaceAll("\\$\\{\\s*" + Pattern.quote(name) + "\\s*}", PARAMETER);
        }
        return result;
    }

    /** All expressions of the form {@code template :: selector}, with and without the surrounding braces. */
    private List<Expression> references() {
        List<Expression> references = new ArrayList<>(expressions);
        attributes.stream().filter(value -> value.text() == null || !value.text().contains("~{")).forEach(references::add);
        return references.stream().filter(reference -> reference.text() != null).toList();
    }

    /**
     * Looks at how this template uses another one, or itself.
     *
     * @param names names of the other template
     */
    void checkCallsOf(ThymeleafTemplate other, Set<String> names) {
        for (Expression reference : references()) {
            if (reference.text().isBlank()) {
                continue;
            }
            int separator = topLevelSeparator(reference.text());
            String template = templateName(reference.text());
            ViewPattern pattern = template == null ? null : ViewPattern.ofViewName(template);
            boolean concerned = pattern == null ? other == this
                    : !pattern.any() && names.stream().anyMatch(pattern::matches);
            if (concerned && !(separator >= 0 && other.passesParameters(reference.text().substring(separator + 2)))) {
                other.calledWithoutParameters = true;
            }
        }
    }

    /** Something outside the templates renders this one, so its parameters are variables of the model. */
    void renderedAsAView() {
        calledWithoutParameters = true;
    }

    private boolean passesParameters(String selector) {
        Matcher call = Pattern.compile("(?s)\\s*([\\w\\-]+)\\s*(\\(.*\\))?\\s*").matcher(selector);
        if (!call.matches()) {
            return false;
        }
        for (Fragment fragment : fragments) {
            if (!fragment.parameters().isEmpty() && fragment.end() >= 0) {
                boolean itself = fragment.name().equals(call.group(1));
                if (itself ? call.group(2) == null : selectsPartOf(fragment, call.group(1))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** A plain word also selects elements by their tag name: around the fragment, the fragment itself, or inside. */
    private boolean selectsPartOf(Fragment fragment, String word) {
        return fragment.ancestors().contains(word.toLowerCase(Locale.ROOT))
                || Pattern.compile("<" + Pattern.quote(word) + "\\b", Pattern.CASE_INSENSITIVE).matcher(raw)
                        .region(fragment.start(), fragment.end()).find()
                || fragments.stream().anyMatch(other -> other.name().equals(word)
                        && other.start() < fragment.end() && (other.end() < 0 || other.end() > fragment.start()));
    }

    /** Fragment name to the positions and names of the parameters that decide which template is included. */
    void collectTemplateParameters(Map<String, Set<String>> parameters) {
        List<Expression> all = new ArrayList<>(expressions);
        all.addAll(attributes);
        for (Fragment fragment : fragments) {
            for (int i = 0; i < fragment.parameters().size(); i++) {
                Pattern use = Pattern.compile("\\$\\{\\s*" + Pattern.quote(fragment.parameters().get(i)) + "\\b");
                if (all.stream().anyMatch(expression -> expression.text() != null
                        && fragment.contains(expression.position()) && use.matcher(expression.text()).find())) {
                    parameters.computeIfAbsent(fragment.name(), ignored -> new HashSet<>())
                            .addAll(List.of(String.valueOf(i), fragment.parameters().get(i)));
                }
            }
        }
    }

    Set<ViewPattern> includes(Map<String, Set<String>> templateParameters) {
        Set<ViewPattern> found = new LinkedHashSet<>();
        for (Expression expression : expressions) {
            add(found, expression.text() == null ? ANY : templateName(replaceParameters(expression)));
        }
        for (Expression attribute : attributes) {
            add(found, attribute.text() == null ? ANY : attributeTemplate(replaceParameters(attribute)));
        }
        List<Expression> callers = new ArrayList<>(expressions);
        callers.addAll(attributes);
        for (Expression expression : callers) {
            if (expression.text() != null) {
                addArguments(found, replaceParameters(expression), templateParameters);
            }
        }
        return found;
    }

    private static void addArguments(Set<ViewPattern> found, String expression,
                                     Map<String, Set<String>> templateParameters) {
        Matcher call = CALL.matcher(expression);
        while (call.find()) {
            Set<String> relevant = templateParameters.getOrDefault(call.group(1), Set.of());
            int end = TemplateReferences.closing(expression, call.end());
            List<String> arguments = split(expression.substring(call.end(), end < 0 ? expression.length() : end));
            if (arguments == null) {
                // It is not clear which text belongs to which parameter.
                add(found, relevant.isEmpty() ? null : ANY);
                continue;
            }
            for (int i = 0; i < arguments.size(); i++) {
                Matcher named = Pattern.compile("(?s)\\s*([\\w\\-]+)\\s*=(?!=)(.*)").matcher(arguments.get(i));
                boolean byName = named.matches();
                if (relevant.contains(byName ? named.group(1) : String.valueOf(i))) {
                    add(found, attributeTemplate((byName ? named.group(2) : arguments.get(i)).strip()));
                }
            }
        }
    }

    /** @return the arguments between top-level commas, or {@code null} if quotes or brackets are not balanced */
    private static List<String> split(String arguments) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < arguments.length(); i++) {
            char c = arguments.charAt(i);
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
            } else if (c == '\'' || c == '"' || c == '|') {
                quote = c;
            } else if (c == ',' && depth == 0) {
                parts.add(arguments.substring(start, i));
                start = i + 1;
            } else {
                depth += c == '{' || c == '(' ? 1 : c == '}' || c == ')' ? -1 : 0;
            }
        }
        parts.add(arguments.substring(start));
        return quote == 0 && depth == 0 ? parts : null;
    }

    private static void add(Set<ViewPattern> found, String name) {
        ViewPattern pattern = name == null ? null : ViewPattern.ofViewName(name);
        if (pattern != null) {
            found.add(pattern);
        }
    }

    /** The fragment expressions in the value are handled on their own; this looks at what is around them. */
    private static String attributeTemplate(String value) {
        if (!value.contains("~{") && !value.contains(PARAMETER)) {
            return templateName(value);
        }
        StringBuilder outside = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            int end = value.startsWith("~{", i) ? TemplateReferences.closing(value, i + 2) : -1;
            if (end >= 0) {
                outside.append('F');
                i = end;
            } else {
                outside.append(value.startsWith(PARAMETER, i) ? 'F' : value.charAt(i));
            }
        }
        String rest = outside.toString();
        if (rest.matches("(?s)F(\\s*::.*)?|F\\s*\\?:\\s*[F_]|[^?]*\\?\\s*\\(?[F_]\\)?\\s*(:\\s*\\(?[F_]\\)?\\s*)?")) {
            return null;
        }
        return value.contains("~{") ? ANY : templateName(value);
    }

    /** Template part of {@code template :: selector}, or {@code null} for the current template. */
    private static String templateName(String expression) {
        int separator = topLevelSeparator(expression);
        String name = (separator < 0 ? expression : expression.substring(0, separator)).strip();
        if (name.isEmpty() || name.equals("this") || name.equals(PARAMETER)) {
            return null;
        }
        // As a part of the name, it leads to a template that the callers do not know either.
        name = PREPROCESSED.matcher(name.replace(PARAMETER, "${parameter}")).replaceAll(ANY).strip();
        Matcher parameters = Pattern.compile("(?s)([\\w./\\-" + ViewPattern.WILDCARD + "]+)\\s*\\(.*\\)").matcher(name);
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
            return TemplateReferences.variablesToWildcards(expression.substring(1, expression.length() - 1));
        }
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\'') {
                int end = expression.indexOf('\'', i + 1);
                if (end < 0 || expression.substring(i, end).contains("\\")) {
                    return ANY;
                }
                name.append(expression, i + 1, end);
                i = end;
            } else if (c == '$' || c == '*' || c == '#' || c == '@') {
                int end = expression.startsWith("{", i + 1) ? TemplateReferences.closing(expression, i + 2) : -1;
                if (end < 0) {
                    return ANY;
                }
                name.append(ViewPattern.WILDCARD);
                i = end;
            } else if (c != '+' && !Character.isWhitespace(c)) {
                return ANY;
            }
        }
        return name.toString();
    }
}
