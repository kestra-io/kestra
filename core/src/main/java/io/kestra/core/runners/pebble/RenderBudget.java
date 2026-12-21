package io.kestra.core.runners.pebble;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import io.kestra.core.runners.VariableRenderer;
import io.kestra.core.runners.configuration.RenderLimitAction;

import io.pebbletemplates.pebble.extension.escaper.SafeString;
import lombok.extern.slf4j.Slf4j;

/**
 * Bounds one render by the total size (characters of a string, elements of a collection or a map) of the values
 * its operators, filters, functions, macros and {@code set} tags compute. Each value counts its own size only,
 * except the results of the parsing functions and filters, which count everything they contain. Nested renders,
 * such as the {@code render()} function, share the budget of the render that started them.
 * <p>
 * The size is logical rather than measured on the heap on purpose:
 * {@code ThreadMXBean.getCurrentThreadAllocatedBytes()} returns {@code -1} on a virtual thread.
 */
@Slf4j
public final class RenderBudget {
    private static final ThreadLocal<RenderBudget> CURRENT = new ThreadLocal<>();

    @FunctionalInterface
    public interface Operation<R, X extends Throwable> {
        R call() throws X;
    }

    private final long max;
    private final RenderLimitAction action;
    private final Map<String, ?> variables;
    private long used;
    private Object lastCharged;

    private RenderBudget(long max, RenderLimitAction action, Map<String, ?> variables) {
        this.max = max;
        this.action = action;
        this.variables = variables;
    }

    /**
     * Runs {@code operation} under a new budget taken from {@code configuration}, or under the budget already
     * bound to this thread when called from inside another render. The budget is disabled when
     * {@code max-computed-size} is zero or less, or when {@code max-computed-size-action} is {@code NONE}.
     * With {@code WARN}, an exceeded budget is logged once with its final total when the outermost render ends,
     * even if it fails.
     *
     * @param variables the variables of the render, read only to name its flow and execution in a warning
     */
    public static <R, X extends Throwable> R run(VariableRenderer.VariableConfiguration configuration, Map<String, ?> variables, Operation<? extends R, X> operation) throws X {
        long max = configuration.getMaxComputedSize();
        RenderLimitAction action = configuration.getMaxComputedSizeAction();
        if (CURRENT.get() != null || max <= 0 || RenderLimitAction.NONE == action) {
            return operation.call();
        }
        RenderBudget budget = new RenderBudget(max, action, variables);
        CURRENT.set(budget);
        try {
            return operation.call();
        } finally {
            CURRENT.remove();
            budget.warnIfExceeded();
        }
    }

    /**
     * Charges the size of {@code value} to the budget of the current render, if any, and returns it unchanged.
     *
     * @throws RenderLimitExceededException if the render has now computed more than its budget and its action is {@code FAIL}
     */
    public static <T> T charge(T value) {
        if (CURRENT.get() != null) {
            CURRENT.get().addValue(value, sizeOf(value));
        }
        return value;
    }

    /**
     * Like {@link #charge(Object)}, but skips {@code value} when it is the value this render charged last, for a
     * value an operator, filter or function may already have charged, such as the value of a {@code set} tag.
     *
     * @throws RenderLimitExceededException if the render has now computed more than its budget and its action is {@code FAIL}
     */
    public static <T> T chargeIfNotJustCharged(T value) {
        if (CURRENT.get() != null && !CURRENT.get().isLastCharged(value)) {
            charge(value);
        }
        return value;
    }

    /**
     * Charges each of {@code values} like {@link #chargeIfNotJustCharged(Object)}, comparing them all with the value
     * this render charged before the call, whatever the order they are charged in.
     *
     * @throws RenderLimitExceededException if the render has now computed more than its budget and its action is {@code FAIL}
     */
    public static void chargeAllIfNotJustCharged(Collection<?> values) {
        if (CURRENT.get() == null) {
            return;
        }
        RenderBudget budget = CURRENT.get();
        Object justCharged = budget.lastCharged;
        values.stream()
            .filter(value -> unwrap(value) != justCharged)
            .forEach(RenderBudget::charge);
    }

    /**
     * Like {@link #charge(Object)}, but charges the size of everything {@code value} contains, for a call that builds
     * a whole nested structure at once, such as parsing JSON.
     *
     * @throws RenderLimitExceededException if the render has now computed more than its budget and its action is {@code FAIL}
     */
    public static <T> T chargeDeep(T value) {
        if (CURRENT.get() != null) {
            RenderBudget budget = CURRENT.get();
            budget.addValue(value, budget.deepSizeOf(value));
        }
        return value;
    }

    /**
     * Charges {@code size} characters or elements to the budget of the current render, if any.
     *
     * @throws RenderLimitExceededException if the render has now computed more than its budget and its action is {@code FAIL}
     */
    public static void chargeSize(long size) {
        if (CURRENT.get() != null) {
            CURRENT.get().add(size);
        }
    }

    // Pebble wraps a macro's output in a SafeString of its own, around the same String instance.
    private static Object unwrap(Object value) {
        return value instanceof SafeString safe ? safe.toString() : value;
    }

    private boolean isLastCharged(Object value) {
        return unwrap(value) == lastCharged;
    }

    private void addValue(Object value, long size) {
        lastCharged = unwrap(value);
        add(size);
    }

    private void add(long size) {
        used += size;
        if (used > max && RenderLimitAction.WARN != action) {
            throw new RenderLimitExceededException(
                "Rendering this expression cannot compute values larger than %d characters and collection elements in total, but it computed at least %d. Raise kestra.variables.max-computed-size to allow more.".formatted(max, used)
            );
        }
    }

    private void warnIfExceeded() {
        if (used > max && RenderLimitAction.WARN == action) {
            log.warn(
                "Rendering {} computed {} characters and collection elements in total, more than the {} allowed by kestra.variables.max-computed-size, so it would fail with kestra.variables.max-computed-size-action set to FAIL.",
                describeSource(),
                used,
                max
            );
        }
    }

    // Only identifiers are logged: the expression itself may already hold resolved secrets under recursive rendering.
    private String describeSource() {
        if (variables == null || !(variables.get("flow") instanceof Map<?, ?> flow)) {
            return "an expression outside of a flow";
        }

        StringBuilder source = new StringBuilder("an expression in flow '%s.%s'".formatted(flow.get("namespace"), flow.get("id")));
        if (flow.get("tenantId") != null) {
            source.append(" of tenant '%s'".formatted(flow.get("tenantId")));
        }
        if (variables.get("execution") instanceof Map<?, ?> execution) {
            source.append(" in execution '%s'".formatted(execution.get("id")));
        }
        return source.toString();
    }

    // A container is visited once, so shared references cost nothing more, and the walk stops once a FAIL budget is spent.
    private long deepSizeOf(Object root) {
        long limit = RenderLimitAction.WARN == action ? Long.MAX_VALUE : max - used + 1;
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> pending = new ArrayDeque<>();
        if (root != null) {
            pending.push(root);
        }

        long size = 0;
        while (!pending.isEmpty() && size < limit) {
            Object value = pending.pop();
            boolean container = value instanceof Collection<?> || value instanceof Map<?, ?> || value instanceof Object[];
            if (container && !visited.add(value)) {
                continue;
            }

            size += sizeOf(value);
            if (size >= limit) {
                break;
            }
            switch (value) {
                case Collection<?> collection -> collection.forEach(item -> pushIfPresent(pending, item));
                case Map<?, ?> map -> map.forEach((key, item) -> {
                    pushIfPresent(pending, key);
                    pushIfPresent(pending, item);
                });
                case Object[] array -> {
                    for (Object item : array) {
                        pushIfPresent(pending, item);
                    }
                }
                default -> {
                }
            }
        }
        return size;
    }

    private static void pushIfPresent(Deque<Object> pending, Object value) {
        if (value != null) {
            pending.push(value);
        }
    }

    private static long sizeOf(Object value) {
        return switch (value) {
            case CharSequence chars -> chars.length();
            case SafeString safe -> safe.toString().length();
            case Collection<?> collection -> collection.size();
            case Map<?, ?> map -> map.size();
            case Object[] array -> array.length;
            case null, default -> 0;
        };
    }
}
