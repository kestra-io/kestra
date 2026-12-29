package io.kestra.core.runners.pebble.filters;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;

import io.kestra.core.runners.pebble.RenderLimitExceededException;
import io.kestra.core.runners.pebble.RenderLimits;
import io.kestra.core.serializers.JacksonMapper;

import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.extension.Filter;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import net.thisptr.jackson.jq.BuiltinFunctionLoader;
import net.thisptr.jackson.jq.Function;
import net.thisptr.jackson.jq.JsonQuery;
import net.thisptr.jackson.jq.Scope;
import net.thisptr.jackson.jq.Versions;

public class JqFilter implements Filter {
    // Load Scope once as static to avoid repeated initialization
    // This improves performance by loading builtin functions only once when the class loads
    private static final Scope SCOPE;
    private static final long MAX_VALUES = 1_000_000L;
    private static final ScopedValue<long[]> RANGE_VALUES = ScopedValue.newInstance();
    private final List<String> argumentNames = new ArrayList<>();

    static {
        SCOPE = Scope.newEmptyScope();
        BuiltinFunctionLoader.getInstance().loadFunctions(Versions.JQ_1_6, SCOPE);
        for (int arity = 1; arity <= 3; arity++) {
            SCOPE.addFunction("range", arity, boundedRange(SCOPE.getFunction("range", arity)));
        }
    }

    public JqFilter() {
        this.argumentNames.add("expression");
    }

    @Override
    public List<String> getArgumentNames() {
        return this.argumentNames;
    }

    @Override
    public Object apply(Object input, Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) throws PebbleException {
        if (input == null) {
            return null;
        }

        if (!args.containsKey("expression")) {
            throw new PebbleException(null, "The 'jq' filter expects an argument 'expression'.", lineNumber, self.getName());
        }

        String pattern = (String) args.get("expression");

        try {
            JsonQuery q = JsonQuery.compile(pattern, Versions.JQ_1_6);

            JsonNode in;
            if (input instanceof String stringValue) {
                in = JacksonMapper.ofJson().readTree(stringValue);
            } else {
                in = JacksonMapper.ofJson().valueToTree(input);
            }

            final List<Object> out = new ArrayList<>();

            try {
                ScopedValue.where(RANGE_VALUES, new long[1]).call(() -> {
                    q.apply(Scope.newChildScope(SCOPE), in, v ->
                    {
                        RenderLimits.ensureAtMost(
                            out.size() + 1L,
                            MAX_VALUES,
                            "The jq filter cannot produce more than %d values, but this expression produced at least %d."
                        );
                        if (v instanceof TextNode) {
                            out.add(v.textValue());
                        } else if (v instanceof NullNode) {
                            out.add(null);
                        } else if (v instanceof NumericNode) {
                            out.add(v.numberValue());
                        } else if (v instanceof BooleanNode) {
                            out.add(v.booleanValue());
                        } else if (v instanceof ObjectNode) {
                            out.add(JacksonMapper.ofJson().convertValue(v, Map.class));
                        } else if (v instanceof ArrayNode) {
                            out.add(JacksonMapper.ofJson().convertValue(v, List.class));
                        } else {
                            out.add(v);
                        }
                    });
                    return null;
                });
            } catch (RenderLimitExceededException e) {
                throw e;
            } catch (Exception e) {
                throw new Exception("Failed to resolve JQ expression '" + pattern + "' and value '" + input + "'", e);
            }

            return out;
        } catch (RenderLimitExceededException e) {
            throw e;
        } catch (Exception e) {
            throw new PebbleException(e, "Unable to parse jq value '" + input + "' with type '" + input.getClass().getName() + "'", lineNumber, self.getName());
        }
    }

    // jq builds an array such as [range(0; n) | range(0; n)] internally before the filter sees a single value,
    // so the budget is shared by every range call of one evaluation.
    private static Function boundedRange(Function range) {
        return (scope, args, in, path, output, version) -> {
            long[] produced = RANGE_VALUES.get();
            range.apply(scope, args, in, path, (value, valuePath) -> {
                RenderLimits.ensureAtMost(
                    ++produced[0],
                    MAX_VALUES,
                    "The jq range function cannot produce more than %d values in one expression, but this one produced at least %d."
                );
                output.emit(value, valuePath);
            }, version);
        };
    }
}
