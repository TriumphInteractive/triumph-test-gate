package com.triumphinteractive.testgate.core.verify;

import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PostfixExpression;
import org.codehaus.groovy.ast.expr.PrefixExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.ast.stmt.EmptyStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.syntax.Types;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The {@code where:} block of a Spock feature. Spock looks at line numbers: cells separated by semicolons are single
 * statements, and only those on one line form a row.
 */
final class WhereBlock {

    private static final String LABEL = "where";

    private final List<Statement> body;
    private final List<List<Statement>> lines;

    private WhereBlock(List<Statement> body, List<List<Statement>> lines) {
        this.body = body;
        this.lines = lines;
    }

    static WhereBlock of(List<Statement> statements) {
        int start = 0;
        while (start < statements.size() && !hasLabel(statements.get(start), LABEL)) {
            start++;
        }
        List<List<Statement>> lines = new ArrayList<>();
        int line = -1;
        for (Statement statement : statements.subList(start, statements.size())) {
            if (lines.isEmpty() || statement.getLineNumber() != line) {
                lines.add(new ArrayList<>());
            }
            lines.getLast().add(statement);
            line = statement.getLineNumber();
        }
        return new WhereBlock(statements.subList(0, start), lines);
    }

    /** Statements in front of the block. */
    List<Statement> body() {
        return body;
    }

    List<List<Statement>> lines() {
        return lines;
    }

    /**
     * True if {@code head} only appends rows to the single table of this block. Spock evaluates all cells of a table
     * before the first iteration, so the new cells must not have side effects. A data pipe, a second table, or a
     * {@code combined:} or {@code filter:} block would make the existing iterations depend on the number of rows.
     */
    boolean isExtendedBy(WhereBlock head, Function<Object, String> shape) {
        Table before = table();
        Table after = head.table();
        if (before == null || after == null || before.rows() < 2 || after.rows() <= before.rows()) {
            return false;
        }
        int tail = lines.size() - before.end();
        if (before.start() != after.start() || tail != head.lines.size() - after.end()
                || !shape.apply(lines.subList(0, before.end())).equals(shape.apply(head.lines.subList(0, before.end())))
                || !shape.apply(lines.subList(before.end(), lines.size()))
                .equals(shape.apply(head.lines.subList(after.end(), head.lines.size())))) {
            return false;
        }
        int columns = cells(lines.get(before.start())).size();
        return head.lines.subList(before.end(), after.end()).stream().map(WhereBlock::cells)
                .allMatch(cells -> cells.size() == columns && cells.stream().allMatch(WhereBlock::isPure));
    }

    private record Table(int start, int end) {

        int rows() {
            return end - start;
        }
    }

    /** Null unless the block consists of one table, an optional description, and derived variables. */
    private Table table() {
        int start = -1;
        int end = -1;
        for (int i = 0; i < lines.size(); i++) {
            List<Statement> line = lines.get(i);
            for (int j = 0; j < line.size(); j++) {
                List<String> labels = line.get(j).getStatementLabels();
                if (labels != null && !(i == 0 && j == 0 && labels.equals(List.of(LABEL)))) {
                    return null;
                }
            }
            if (!cells(line).isEmpty()) {
                if (end >= 0 && end != i) {
                    return null;
                }
                start = start < 0 ? i : start;
                end = i + 1;
            } else if (!(i == 0 && isDescription(line)) && !line.stream().allMatch(WhereBlock::isDerivedVariable)) {
                return null;
            }
        }
        return start < 0 ? null : new Table(start, end);
    }

    /** Empty if the line is not a table row. */
    private static List<Expression> cells(List<Statement> line) {
        List<Expression> cells = new ArrayList<>();
        for (Statement statement : line) {
            if (statement instanceof EmptyStatement || !(statement instanceof ExpressionStatement expression)
                    || isDerivedVariable(statement) || operator(expression.getExpression()) == Types.LEFT_SHIFT) {
                return List.of();
            }
            if (line.size() == 1) {
                split(expression.getExpression(), cells);
            } else {
                cells.add(expression.getExpression());
            }
        }
        return cells.size() < 2 ? List.of() : cells;
    }

    private static void split(Expression row, List<Expression> cells) {
        int operator = operator(row);
        if (operator == Types.BITWISE_OR || operator == Types.LOGICAL_OR) {
            split(((BinaryExpression) row).getLeftExpression(), cells);
            split(((BinaryExpression) row).getRightExpression(), cells);
        } else {
            cells.add(row);
        }
    }

    private static int operator(Expression expression) {
        return expression instanceof BinaryExpression binary ? binary.getOperation().getType() : Types.UNKNOWN;
    }

    private static boolean isDescription(List<Statement> line) {
        return line.size() == 1 && line.getFirst() instanceof ExpressionStatement statement
                && statement.getExpression() instanceof ConstantExpression constant
                && constant.getValue() instanceof String;
    }

    private static boolean isDerivedVariable(Statement statement) {
        return statement instanceof ExpressionStatement expression
                && (expression.getExpression() instanceof DeclarationExpression
                || operator(expression.getExpression()) == Types.ASSIGN);
    }

    private static boolean isPure(Expression cell) {
        boolean[] pure = {true};
        cell.visit(new CodeVisitorSupport() {
            @Override
            public void visitClosureExpression(ClosureExpression closure) {
                // Runs in the new iteration at the earliest.
            }

            @Override
            public void visitMethodCallExpression(MethodCallExpression call) {
                pure[0] = false;
            }

            @Override
            public void visitStaticMethodCallExpression(StaticMethodCallExpression call) {
                pure[0] = false;
            }

            @Override
            public void visitPostfixExpression(PostfixExpression expression) {
                pure[0] = false;
            }

            @Override
            public void visitPrefixExpression(PrefixExpression expression) {
                pure[0] = false;
            }

            @Override
            public void visitBinaryExpression(BinaryExpression expression) {
                int type = expression.getOperation().getType();
                if (type == Types.LEFT_SHIFT || Types.ofType(type, Types.ASSIGNMENT_OPERATOR)) {
                    pure[0] = false;
                }
                super.visitBinaryExpression(expression);
            }
        });
        return pure[0];
    }

    private static boolean hasLabel(Statement statement, String label) {
        List<String> labels = statement.getStatementLabels();
        return labels != null && labels.contains(label);
    }
}
