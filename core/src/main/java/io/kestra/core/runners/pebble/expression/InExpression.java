package io.kestra.core.runners.pebble.expression;

import java.util.Collection;
import java.util.Map;

import io.pebbletemplates.pebble.node.expression.BinaryExpression;
import io.pebbletemplates.pebble.node.expression.Expression;
import io.pebbletemplates.pebble.template.EvaluationContextImpl;
import io.pebbletemplates.pebble.template.PebbleTemplateImpl;

public class InExpression extends BinaryExpression<Object> {
    public InExpression() {
    }

    public InExpression(Expression<?> left, Expression<?> right) {
        super(left, right);
    }

    @Override
    public Object evaluate(PebbleTemplateImpl self, EvaluationContextImpl context) {
        Object leftValue = getLeftExpression().evaluate(self, context);
        Object rightValue = getRightExpression().evaluate(self, context);

        if (leftValue == null || rightValue == null) {
            return false;
        }

        String left = leftValue.toString();

        switch (rightValue) {
            case Collection<?> objects -> {
                return objects.stream().anyMatch(item -> item != null && left.equals(item.toString()));
            }
            case Iterable<?> objects -> {
                for (Object item : objects) {
                    if (item != null && left.equals(item.toString())) {
                        return true;
                    }
                }
                return false;
            }
            case Map<?, ?> map -> {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (
                        entry.getKey() != null && left.equals(entry.getKey().toString()) ||
                            entry.getValue() != null && left.equals(entry.getValue().toString())
                    ) {
                        return true;
                    }
                }
            }
            default -> {
                return false;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return String.format("%s isIn %s", getLeftExpression(), getRightExpression());
    }
}