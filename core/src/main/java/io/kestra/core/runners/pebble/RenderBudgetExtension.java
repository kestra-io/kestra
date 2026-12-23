package io.kestra.core.runners.pebble;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.kestra.core.runners.pebble.functions.FromIonFunction;
import io.kestra.core.runners.pebble.functions.FromJsonFunction;
import io.kestra.core.runners.pebble.functions.RenderingFunctionInterface;
import io.kestra.core.runners.pebble.functions.YamlFunction;

import io.pebbletemplates.pebble.extension.Extension;
import io.pebbletemplates.pebble.extension.Filter;
import io.pebbletemplates.pebble.extension.Function;
import io.pebbletemplates.pebble.extension.core.DefaultFilter;
import io.pebbletemplates.pebble.node.expression.BinaryExpression;
import io.pebbletemplates.pebble.node.expression.Expression;
import io.pebbletemplates.pebble.operator.Associativity;
import io.pebbletemplates.pebble.operator.BinaryOperator;
import io.pebbletemplates.pebble.operator.BinaryOperatorType;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.EvaluationContextImpl;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import io.pebbletemplates.pebble.template.PebbleTemplateImpl;

/**
 * Charges every value computed by the wrapped extension's filters, functions and value-building
 * operators to the current {@link RenderBudget}.
 */
final class RenderBudgetExtension extends io.pebbletemplates.pebble.extension.ExtensionCustomizer {
    private static final Set<String> VALUE_BUILDING_OPERATORS = Set.of("~", "+");
    private static final Set<String> PARSING_FILTERS = Set.of("jq");
    private static final Set<String> PARSING_FUNCTIONS = Set.of(FromJsonFunction.NAME, FromIonFunction.NAME, YamlFunction.NAME);

    RenderBudgetExtension(Extension extension) {
        super(extension);
    }

    @Override
    public Map<String, Filter> getFilters() {
        Map<String, Filter> filters = super.getFilters();
        if (filters == null) {
            return null;
        }

        Map<String, Filter> budgeted = new HashMap<>(filters.size());
        // FilterExpression only lets a missing variable through to a filter that is an instance of DefaultFilter.
        filters.forEach((name, filter) -> budgeted.put(name, filter instanceof DefaultFilter ? filter : new BudgetedFilter(filter, PARSING_FILTERS.contains(name))));
        return budgeted;
    }

    @Override
    public Map<String, Function> getFunctions() {
        Map<String, Function> functions = super.getFunctions();
        if (functions == null) {
            return null;
        }

        Map<String, Function> budgeted = new HashMap<>(functions.size());
        // RenderFunction casts its own registry entry to RenderingFunctionInterface, and its nested render shares the budget.
        functions.forEach((name, function) -> budgeted.put(name, function instanceof RenderingFunctionInterface ? function : new BudgetedFunction(function, PARSING_FUNCTIONS.contains(name))));
        return budgeted;
    }

    @Override
    public List<BinaryOperator> getBinaryOperators() {
        List<BinaryOperator> operators = super.getBinaryOperators();
        if (operators == null) {
            return null;
        }

        return operators.stream()
            .map(operator -> VALUE_BUILDING_OPERATORS.contains(operator.getSymbol()) ? new BudgetedBinaryOperator(operator) : operator)
            .toList();
    }

    private record BudgetedFilter(Filter delegate, boolean deep) implements Filter {
        @Override
        public List<String> getArgumentNames() {
            return delegate.getArgumentNames();
        }

        @Override
        public Object apply(Object input, Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) {
            Object result = delegate.apply(input, args, self, context, lineNumber);
            if (result == input) {
                return result;
            }
            return deep ? RenderBudget.chargeDeep(result) : RenderBudget.charge(result);
        }
    }

    private record BudgetedFunction(Function delegate, boolean deep) implements Function {
        @Override
        public List<String> getArgumentNames() {
            return delegate.getArgumentNames();
        }

        @Override
        public Object execute(Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) {
            Object result = delegate.execute(args, self, context, lineNumber);
            return deep ? RenderBudget.chargeDeep(result) : RenderBudget.charge(result);
        }
    }

    private record BudgetedBinaryOperator(BinaryOperator delegate) implements BinaryOperator {
        @Override
        public int getPrecedence() {
            return delegate.getPrecedence();
        }

        @Override
        public String getSymbol() {
            return delegate.getSymbol();
        }

        @Override
        public BinaryExpression<?> createInstance() {
            return new BudgetedBinaryExpression(delegate.createInstance());
        }

        @Override
        public BinaryOperatorType getType() {
            return delegate.getType();
        }

        @Override
        public Associativity getAssociativity() {
            return delegate.getAssociativity();
        }
    }

    private static final class BudgetedBinaryExpression extends BinaryExpression<Object> {
        private final BinaryExpression<?> delegate;

        private BudgetedBinaryExpression(BinaryExpression<?> delegate) {
            this.delegate = delegate;
        }

        @Override
        public void setLeft(Expression<?> left) {
            super.setLeft(left);
            delegate.setLeft(left);
        }

        @Override
        public void setRight(Expression<?> right) {
            super.setRight(right);
            delegate.setRight(right);
        }

        @Override
        public void setLineNumber(int lineNumber) {
            super.setLineNumber(lineNumber);
            delegate.setLineNumber(lineNumber);
        }

        @Override
        public Object evaluate(PebbleTemplateImpl self, EvaluationContextImpl context) {
            return RenderBudget.charge(delegate.evaluate(self, context));
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
