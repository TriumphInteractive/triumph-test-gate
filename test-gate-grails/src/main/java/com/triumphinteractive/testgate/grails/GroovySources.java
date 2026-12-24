package com.triumphinteractive.testgate.grails;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.GStringExpression;
import org.codehaus.groovy.ast.expr.MapEntryExpression;
import org.codehaus.groovy.ast.expr.MapExpression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.control.SourceUnit;

/** Reads the two Grails DSLs whose compiled form no longer shows which argument belongs to which call. */
final class GroovySources {

    private static final Set<String> VERBS = Set.of("get", "post", "put", "patch", "delete", "options", "head");

    private GroovySources() {
    }

    /** @throws IllegalArgumentException if the source does not declare mappings in the usual form */
    static List<UrlMapping> urlMappings(String source) {
        for (ClassNode type : parse(source)) {
            FieldNode field = type.getField("mappings");
            if (field != null && field.getInitialExpression() instanceof ClosureExpression closure) {
                Mappings mappings = new Mappings();
                closure.getCode().visit(mappings);
                return mappings.result;
            }
        }
        throw new IllegalArgumentException("No static mappings closure");
    }

    /** Bean names in {@code resources.groovy} with the type as it is written. */
    static Map<String, String> beans(String source) {
        Map<String, String> beans = new HashMap<>();
        for (ClassNode type : parse(source)) {
            type.visitContents(new Visitor() {
                @Override
                public void visitMethodCallExpression(MethodCallExpression call) {
                    List<Expression> arguments = arguments(call);
                    if (call.isImplicitThis() && !arguments.isEmpty()) {
                        String bean = call.getMethodAsString();
                        Expression first = arguments.get(0);
                        if (bean != null && (first instanceof VariableExpression || first instanceof PropertyExpression)) {
                            beans.put(bean, first.getText());
                        }
                    }
                    super.visitMethodCallExpression(call);
                }
            });
        }
        return beans;
    }

    private static List<ClassNode> parse(String source) {
        CompilationUnit unit = new CompilationUnit();
        unit.addSource("source.groovy", source);
        try {
            unit.compile(Phases.CONVERSION);
        } catch (CompilationFailedException e) {
            throw new IllegalArgumentException("Not valid Groovy", e);
        }
        return unit.getAST().getClasses();
    }

    private static List<Expression> arguments(MethodCallExpression call) {
        return call.getArguments() instanceof TupleExpression tuple ? tuple.getExpressions() : List.of();
    }

    private abstract static class Visitor extends ClassCodeVisitorSupport {
        @Override
        protected SourceUnit getSourceUnit() {
            return null;
        }
    }

    private static final class Mappings extends Visitor {

        private final List<UrlMapping> result = new ArrayList<>();
        private String prefix = "";
        private String verb = "*";

        @Override
        public void visitMethodCallExpression(MethodCallExpression call) {
            String name = text(call.getMethod());
            if (name == null) {
                throw new IllegalArgumentException("Mapping with a computed pattern in line " + call.getLineNumber());
            }
            List<Expression> arguments = arguments(call);
            if (name.equals("group") && !arguments.isEmpty()) {
                String outer = prefix;
                String group = text(arguments.get(0));
                if (group == null) {
                    throw new IllegalArgumentException("Group with a computed prefix in line " + call.getLineNumber());
                }
                prefix += group;
                super.visitMethodCallExpression(call);
                prefix = outer;
            } else if (VERBS.contains(name)) {
                String outer = verb;
                verb = name.toUpperCase(Locale.ROOT);
                String pattern = arguments.isEmpty() ? null : text(arguments.get(arguments.size() - 1));
                for (Expression argument : arguments) {
                    pattern = pattern == null ? text(argument) : pattern;
                }
                if (pattern != null) {
                    add(pattern, arguments);
                }
                super.visitMethodCallExpression(call);
                verb = outer;
            } else if (name.startsWith("/") || name.matches("\\d{3}")) {
                add(name, arguments);
            } else {
                super.visitMethodCallExpression(call);
            }
        }

        private void add(String pattern, List<Expression> arguments) {
            Map<String, Name> settings = new HashMap<>();
            for (Expression argument : arguments) {
                if (argument instanceof MapExpression map) {
                    for (MapEntryExpression entry : map.getMapEntryExpressions()) {
                        settings.put(text(entry.getKeyExpression()), name(entry.getValueExpression()));
                    }
                } else if (argument instanceof ClosureExpression closure) {
                    readAssignments(closure, settings);
                }
            }
            Name method = settings.get("method");
            String address = pattern.startsWith("/") ? prefix + pattern : pattern;
            String http = method == null ? verb : method.dynamic() ? "*" : method.text().toUpperCase(Locale.ROOT);
            result.add(new UrlMapping(http, address, settings.get("controller"), settings.get("view")));
            for (String kind : new String[] {"resources", "resource", "single"}) {
                if (settings.get(kind) != null) {
                    result.add(new UrlMapping("*", address, settings.get(kind), null));
                    result.add(new UrlMapping("*", address + "/**", settings.get(kind), null));
                }
            }
        }

        private void readAssignments(ClosureExpression closure, Map<String, Name> settings) {
            closure.getCode().visit(new Visitor() {
                @Override
                public void visitBinaryExpression(BinaryExpression assignment) {
                    if (assignment.getOperation().getText().equals("=")
                            && assignment.getLeftExpression() instanceof VariableExpression variable) {
                        settings.put(variable.getName(), name(assignment.getRightExpression()));
                    }
                }

                @Override
                public void visitMethodCallExpression(MethodCallExpression call) {
                    String nested = text(call.getMethod());
                    if (nested != null && nested.startsWith("/")) {
                        throw new IllegalArgumentException("Nested mapping in line " + call.getLineNumber());
                    }
                }
            });
        }

        private static Name name(Expression value) {
            return value instanceof ConstantExpression constant ? Name.literal(constant.getText())
                    : value instanceof GStringExpression string ? Name.of(string.getText()) : Name.ANY;
        }

        private static String text(Expression expression) {
            if (expression instanceof ConstantExpression constant && constant.getValue() != null) {
                return constant.getText();
            }
            return expression instanceof GStringExpression string ? string.getText() : null;
        }
    }
}
