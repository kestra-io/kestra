package io.kestra.core.runners.pebble.expression;

import java.util.Map;
import java.util.Objects;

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

        String leftStr = leftValue.toString();

        switch (rightValue) {
            case Iterable<?> objects -> {
                for (Object item : objects) {
                    if (Objects.equals(Objects.toString(item, null), leftStr)) {
                        return true;
                    }
                }
                return false;
            }
            case Map<?, ?> map -> {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (
                        Objects.equals(Objects.toString(entry.getKey(), null), leftStr) ||
                            Objects.equals(Objects.toString(entry.getValue(), null), leftStr)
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