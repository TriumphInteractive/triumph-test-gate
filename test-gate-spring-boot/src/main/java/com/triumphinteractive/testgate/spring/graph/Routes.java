package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.objectweb.asm.Type;

import com.triumphinteractive.testgate.spring.graph.ClassScan.Annotated;
import com.triumphinteractive.testgate.spring.graph.ClassScan.Method;

/** Finds controllers and the HTTP routes of handler methods, also through composed annotations of the project. */
final class Routes {

    private static final String WEB = "org/springframework/web/bind/annotation/";
    private static final String EXCHANGE = "org/springframework/web/service/annotation/";
    private static final Set<String> CONTROLLERS = Set.of("org/springframework/stereotype/Controller",
            WEB + "RestController", WEB + "ControllerAdvice", WEB + "RestControllerAdvice");
    private static final Set<String> BODY = Set.of(WEB + "ResponseBody", WEB + "RestController",
            WEB + "RestControllerAdvice");
    private static final String ALIAS = "org/springframework/core/annotation/AliasFor";
    private static final Map<String, String> SHORTCUTS = Map.of("GetMapping", "GET", "PostMapping", "POST",
            "PutMapping", "PUT", "DeleteMapping", "DELETE", "PatchMapping", "PATCH");

    private static final Set<String> HTTP_METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    /** Empty {@code methods} means any method. */
    record Mapping(Set<String> methods, Set<String> paths) {
    }

    private final Map<String, ClassScan> classes;

    Routes(Map<String, ClassScan> classes) {
        this.classes = classes;
    }

    boolean isController(ClassScan scan) {
        return hasAnnotation(scan.annotations, CONTROLLERS, new HashSet<>());
    }

    boolean writesBody(ClassScan controller, Method method) {
        return hasAnnotation(controller.annotations, BODY, new HashSet<>())
                || hasAnnotation(method.annotations(), BODY, new HashSet<>());
    }

    private boolean hasAnnotation(List<Annotated> annotations, Set<String> wanted, Set<String> visited) {
        for (Annotated annotation : annotations) {
            if (wanted.contains(annotation.type())) {
                return true;
            }
            ClassScan type = classes.get(annotation.type());
            if (type != null && visited.add(type.name) && hasAnnotation(type.annotations, wanted, visited)) {
                return true;
            }
        }
        return false;
    }

    /** The class and all project types that it inherits from: mappings on their methods count too. */
    List<ClassScan> hierarchy(ClassScan scan) {
        List<ClassScan> hierarchy = new ArrayList<>(List.of(scan));
        for (int i = 0; i < hierarchy.size(); i++) {
            for (String supertype : hierarchy.get(i).supertypes) {
                ClassScan parent = classes.get(supertype);
                if (parent != null && !hierarchy.contains(parent)) {
                    hierarchy.add(parent);
                }
            }
        }
        return hierarchy;
    }

    /** Mapping of a handler method including the class-level part, or {@code null} if it is no handler. */
    Mapping mapping(ClassScan controller, Method method) {
        Mapping own = mapping(method.annotations(), new HashSet<>());
        if (own == null) {
            return null;
        }
        Mapping outer = null;
        for (ClassScan type : hierarchy(controller)) {
            if (outer == null) {
                outer = mapping(type.annotations, new HashSet<>());
            }
        }
        if (outer == null) {
            outer = new Mapping(Set.of(), Set.of());
        }
        Set<String> methods = new TreeSet<>(outer.methods());
        methods.addAll(own.methods());
        Set<String> paths = new TreeSet<>();
        for (String prefix : outer.paths().isEmpty() ? Set.of("") : outer.paths()) {
            for (String path : own.paths().isEmpty() ? Set.of("") : own.paths()) {
                paths.add(join(prefix, path));
            }
        }
        return new Mapping(methods, paths);
    }

    static String join(String prefix, String path) {
        return ("/" + prefix + "/" + path).replaceAll("/+", "/").replaceAll("(?<=.)/$", "");
    }

    private Mapping mapping(List<Annotated> annotations, Set<String> visited) {
        for (Annotated annotation : annotations) {
            Mapping mapping = mapping(annotation, visited);
            if (mapping != null) {
                return mapping;
            }
        }
        return null;
    }

    private Mapping mapping(Annotated annotation, Set<String> visited) {
        String type = annotation.type();
        Set<String> paths = new TreeSet<>(annotation.strings("value"));
        paths.addAll(annotation.strings("path"));
        if (type.startsWith(WEB)) {
            String simpleName = type.substring(WEB.length());
            if (simpleName.equals("RequestMapping")) {
                return new Mapping(new TreeSet<>(annotation.strings("method")), paths);
            }
            String method = SHORTCUTS.get(simpleName);
            return method == null ? null : new Mapping(Set.of(method), paths);
        }
        if (type.startsWith(EXCHANGE) && type.endsWith("Exchange")) {
            paths.addAll(annotation.strings("url"));
            String method = type.substring(EXCHANGE.length(), type.length() - "Exchange".length())
                    .toUpperCase(Locale.ROOT);
            Set<String> methods = new TreeSet<>(method.equals("HTTP") ? annotation.strings("method") : Set.of(method));
            methods.remove("");
            return new Mapping(methods, paths);
        }
        ClassScan composed = classes.get(type);
        if (composed == null || !visited.add(type)) {
            return null;
        }
        Mapping inherited = mapping(composed.annotations, visited);
        if (inherited == null) {
            return null;
        }
        Set<String> ownPaths = new TreeSet<>();
        Set<String> ownMethods = new TreeSet<>();
        for (Method attribute : composed.methods) {
            String target = attribute.name();
            List<String> values = annotation.strings(attribute.name());
            for (Annotated meta : attribute.annotations()) {
                if (meta.type().isEmpty() && values.isEmpty()) {
                    values = meta.strings("value");
                }
                if (meta.type().equals(ALIAS)) {
                    List<String> names = new ArrayList<>(meta.strings("attribute"));
                    names.addAll(meta.strings("value"));
                    target = names.isEmpty() ? target : names.getFirst();
                }
            }
            if (target.equals("value") || target.equals("path")) {
                ownPaths.addAll(values);
            } else if (target.equals("method")) {
                ownMethods.addAll(values);
            }
        }
        return new Mapping(ownMethods.isEmpty() ? inherited.methods() : ownMethods,
                ownPaths.isEmpty() ? inherited.paths() : ownPaths);
    }

    /**
     * Functional routes with a literal path. A class that also uses {@code path} or {@code nest} composes prefixes that
     * the call does not show, so nothing is reported for it.
     */
    static Set<Mapping> functional(byte[] bytes, ClassScan scan) {
        Set<Mapping> routes = new HashSet<>();
        List<Method> declaring = new ArrayList<>();
        for (Method method : scan.methods) {
            for (StringFlow.Call call : method.calls()) {
                if (isRouteBuilder(call.owner())) {
                    if (call.name().equals("nest") || call.name().equals("path")) {
                        return Set.of();
                    }
                    if (!declaring.contains(method)) {
                        declaring.add(method);
                    }
                }
            }
        }
        for (Method method : declaring) {
            for (StringFlow.CallSite site : StringFlow.analyze(bytes, method.name(), method.descriptor()).calls()) {
                Type[] types = Type.getArgumentTypes(site.target().descriptor());
                if (isRouteBuilder(site.target().owner()) && types.length > 0
                        && types[0].getDescriptor().equals("Ljava/lang/String;")
                        && HTTP_METHODS.contains(site.target().name())) {
                    for (StringFlow.Source source : site.arguments().getFirst()) {
                        if (source instanceof StringFlow.Text text && new ViewPattern(text.value()).literal()) {
                            routes.add(new Mapping(Set.of(site.target().name()), Set.of(join("", text.value()))));
                        }
                    }
                }
            }
        }
        return routes;
    }

    private static boolean isRouteBuilder(String owner) {
        return owner.matches("org/springframework/web/(reactive|servlet)/function/(server/)?"
                + "(RouterFunctions(\\$Builder)?|RequestPredicates)");
    }
}
