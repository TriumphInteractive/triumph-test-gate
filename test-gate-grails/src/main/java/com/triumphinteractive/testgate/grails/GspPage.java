package com.triumphinteractive.testgate.grails;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * References of a GSP to other pages, controllers, and tags.
 *
 * <p>A page is not evaluated. A name that contains an expression becomes a {@link Name} with {@code dynamic} set, which
 * later leads to every page of its kind, so an unknown name leads to too many edges, never to none.
 */
final class GspPage {

    private static final Pattern COMMENT = Pattern.compile("<%--.*?--%>|%\\{--.*?--}%", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<([A-Za-z_]\\w*):([/\\w.-]+)|<(meta)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE = Pattern.compile("<%|[$%!@]\\{");
    private static final Pattern ATTRIBUTE_NAME = Pattern.compile("\\s*([\\w:.@-]+)\\s*(=\\s*)?");
    private static final Pattern MEMBER = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\??\\.\\s*(?:([A-Za-z_]\\w*)|[\"'])");
    private static final Pattern CALL = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*[({]");
    private static final Pattern RENDER_CALL =
            Pattern.compile("(?:\\b([A-Za-z_]\\w*)\\s*\\.\\s*)?\\b(render|include|applyLayout)\\b\\s*(?=[(\\[A-Za-z])");
    private static final Pattern ARGUMENT =
            Pattern.compile("\\b(template|view|name|controller|page)\\s*:\\s*(?:'([^']*)'|\"([^\"]*)\")?");
    private static final Pattern UNNAMED_ARGUMENT = Pattern.compile("\\(\\s*[A-Za-z_][\\w.]*\\s*\\)");
    private static final Pattern TMPL_CALL = Pattern.compile("\\btmpl\\s*\\.\\s*(?:(\\w+)|([\"'])(.*?)\\2)");

    record Tag(String namespace, Name name) {
    }

    final Set<Name> templates = new LinkedHashSet<>();
    final Set<Name> views = new LinkedHashSet<>();
    final Set<Name> layouts = new LinkedHashSet<>();
    final Set<Name> controllers = new LinkedHashSet<>();
    final Set<Tag> tags = new LinkedHashSet<>();
    /** The page could not be parsed, so it may refer to anything. */
    boolean unknown;
    /** The page names its layout, so no layout is chosen by convention. */
    boolean namesLayout;

    private GspPage() {
    }

    /** @throws IllegalArgumentException if a tag cannot be parsed */
    static GspPage parse(String source) {
        GspPage page = new GspPage();
        String text = COMMENT.matcher(source).replaceAll(" ");
        BitSet code = new BitSet(text.length());
        page.readTags(text, code);
        markExpressions(text, code);
        page.readCalls(only(text, code));
        return page;
    }

    static GspPage unknown() {
        GspPage page = new GspPage();
        page.unknown = true;
        return page;
    }

    private void readTags(String text, BitSet code) {
        Matcher matcher = TAG.matcher(text);
        while (matcher.find()) {
            Map<String, String> attributes = new HashMap<>();
            if (matcher.group(3) != null) {
                code.set(matcher.start(), readAttributes(text, matcher.end(), attributes));
                if ("layout".equalsIgnoreCase(attributes.get("name"))) {
                    namesLayout = true;
                    layouts.add(Name.of(attributes.getOrDefault("content", "$")));
                }
                continue;
            }
            String namespace = matcher.group(1);
            String name = matcher.group(2);
            int end = matcher.end();
            while (name.endsWith("/")) {
                name = name.substring(0, name.length() - 1);
                end--;
            }
            code.set(matcher.start(), readAttributes(text, end, attributes));
            readTag(namespace, name, attributes);
        }
    }

    private void readTag(String namespace, String name, Map<String, String> attributes) {
        tags.add(new Tag(namespace, Name.literal(name)));
        if (namespace.equals("tmpl")) {
            templates.add(Name.literal(name));
        } else if (namespace.equals("g")) {
            Map<String, Name> names = new HashMap<>();
            attributes.forEach((key, value) -> names.put(key, Name.of(value)));
            readRendering(name, names);
        }
    }

    private void readRendering(String tag, Map<String, Name> arguments) {
        switch (tag) {
            case "render" -> addIfPresent(templates, arguments.get("template"));
            case "include" -> {
                addIfPresent(views, arguments.get("view"));
                addIfPresent(views, arguments.get("page"));
                addIfPresent(controllers, arguments.get("controller"));
            }
            case "applyLayout" -> {
                addIfPresent(layouts, arguments.get("name"));
                addIfPresent(templates, arguments.get("template"));
                addIfPresent(views, arguments.get("view"));
                addIfPresent(controllers, arguments.get("controller"));
            }
            default -> {
            }
        }
    }

    private static void addIfPresent(Set<Name> names, Name name) {
        if (name != null) {
            names.add(name);
        }
    }

    /**
     * Marks what the page compiler takes for code outside of tags. The rest is text for the browser, for example a
     * script, and {@code grid.render(data)} in it calls no tag. Code without a clear end counts to the end of the page.
     */
    private static void markExpressions(String text, BitSet code) {
        Matcher opening = CODE.matcher(text);
        while (opening.find()) {
            int end = expressionEnd(text, opening.start());
            code.set(opening.start(), end);
            if (end == text.length()) {
                return;
            }
        }
    }

    private static int expressionEnd(String text, int start) {
        if (text.charAt(start) == '<') {
            int end = text.indexOf("%>", start);
            return end < 0 ? text.length() : end + 2;
        }
        if (text.charAt(start) != '$') {
            return text.length();
        }
        try {
            return closing(text, start + 1, '{', '}');
        } catch (IllegalArgumentException unclear) {
            return text.length();
        }
    }

    private static String only(String text, BitSet code) {
        StringBuilder result = new StringBuilder();
        for (int start = code.nextSetBit(0); start >= 0; ) {
            int end = code.nextClearBit(start);
            result.append(text, start, end).append("\n;\n");
            start = code.nextSetBit(end);
        }
        return result.toString();
    }

    /** Tags can be called as methods wherever Groovy code is allowed, attribute values included. */
    private void readCalls(String text) {
        Matcher member = MEMBER.matcher(text);
        while (member.find()) {
            tags.add(new Tag(member.group(1), member.group(2) == null ? Name.ANY : Name.literal(member.group(2))));
        }
        Matcher call = CALL.matcher(text);
        while (call.find()) {
            tags.add(new Tag("g", Name.literal(call.group(1))));
        }
        Matcher tmpl = TMPL_CALL.matcher(text);
        while (tmpl.find()) {
            templates.add(tmpl.group(1) != null ? Name.literal(tmpl.group(1)) : Name.of(tmpl.group(3)));
        }
        Matcher rendering = RENDER_CALL.matcher(text);
        while (rendering.find()) {
            String arguments = arguments(text, rendering.end());
            Map<String, Name> names = new HashMap<>();
            Matcher argument = ARGUMENT.matcher(arguments);
            while (argument.find()) {
                names.put(argument.group(1), argument.group(2) != null && isWholeExpression(arguments, argument.end())
                        ? Name.literal(argument.group(2))
                        : argument.group(3) != null && isWholeExpression(arguments, argument.end())
                        ? Name.of(argument.group(3)) : Name.ANY);
            }
            if (names.isEmpty() && UNNAMED_ARGUMENT.matcher(arguments).lookingAt()) {
                for (String key : new String[] {"template", "view", "name", "controller"}) {
                    names.put(key, Name.ANY);
                }
            }
            readRendering(rendering.group(2), names);
        }
    }

    /** Whether nothing such as {@code + suffix} follows the literal. */
    private static boolean isWholeExpression(String arguments, int end) {
        String rest = arguments.substring(end).stripLeading();
        return rest.isEmpty() || ",)]}".indexOf(rest.charAt(0)) >= 0;
    }

    private static String arguments(String text, int start) {
        if (text.charAt(start) == '(') {
            try {
                return text.substring(start, closing(text, start, '(', ')'));
            } catch (IllegalArgumentException prose) {
                return text.substring(start);
            }
        }
        int end = start;
        while (end < text.length() && "}%".indexOf(text.charAt(end)) < 0) {
            end++;
        }
        return text.substring(start, end);
    }

    /** Index after the bracket that closes the one at {@code start}. Brackets in strings do not count. */
    private static int closing(String text, int start, char open, char close) {
        int depth = 0;
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == open) {
                depth++;
            } else if (c == close && --depth == 0) {
                return i + 1;
            }
        }
        throw new IllegalArgumentException("Unbalanced '" + open + "' at offset " + start);
    }

    /** @return the offset of the end of the tag */
    private static int readAttributes(String text, int start, Map<String, String> attributes) {
        int position = start;
        while (true) {
            while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
                position++;
            }
            if (position >= text.length()) {
                throw new IllegalArgumentException("Tag without an end at offset " + start);
            }
            char c = text.charAt(position);
            if (c == '>') {
                return position;
            }
            if (c == '/') {
                position++;
                continue;
            }
            if (c == '$' && text.startsWith("${", position)) {
                position = closing(text, position + 1, '{', '}');
                continue;
            }
            if (c == '<') {
                position = nestedTag(text, position);
                continue;
            }
            Matcher name = ATTRIBUTE_NAME.matcher(text).region(position, text.length());
            if (!name.lookingAt()) {
                throw new IllegalArgumentException("Unexpected '" + c + "' in the tag at offset " + start);
            }
            position = name.end();
            if (name.group(2) == null) {
                continue;
            }
            int end = valueEnd(text, position);
            attributes.put(name.group(1).toLowerCase(Locale.ROOT), unquote(text.substring(position, end)));
            position = end;
        }
    }

    /** A tag between the attributes of an HTML element. The outer loop reads it on its own. */
    private static int nestedTag(String text, int position) {
        if (text.startsWith("<%", position)) {
            int end = text.indexOf("%>", position);
            if (end >= 0) {
                return end + 2;
            }
        }
        int end = text.indexOf('>', position);
        if (end < 0) {
            throw new IllegalArgumentException("Tag without an end at offset " + position);
        }
        return end + 1;
    }

    private static int valueEnd(String text, int start) {
        char quote = start < text.length() ? text.charAt(start) : 0;
        boolean quoted = quote == '"' || quote == '\'';
        int i = quoted ? start + 1 : start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '$' && text.startsWith("${", i)) {
                i = closing(text, i + 1, '{', '}');
            } else if (quoted ? c == quote : Character.isWhitespace(c) || c == '>') {
                return quoted ? i + 1 : i;
            } else {
                i++;
            }
        }
        throw new IllegalArgumentException("Attribute without an end at offset " + start);
    }

    private static String unquote(String value) {
        return value.length() > 1 && (value.charAt(0) == '"' || value.charAt(0) == '\'')
                ? value.substring(1, value.length() - 1) : value;
    }
}
