package io.kestra.core.runners.pebble;

import java.util.*;

import io.kestra.core.runners.pebble.filters.ReplaceFilter;

import io.pebbletemplates.pebble.attributes.AttributeResolver;
import io.pebbletemplates.pebble.extension.*;
import io.pebbletemplates.pebble.extension.Extension;
import io.pebbletemplates.pebble.extension.core.NumberFormatFilter;
import io.pebbletemplates.pebble.operator.BinaryOperator;
import io.pebbletemplates.pebble.operator.UnaryOperator;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import io.pebbletemplates.pebble.tokenParser.*;

public class ExtensionCustomizer extends io.pebbletemplates.pebble.extension.ExtensionCustomizer {
    private static final Set<String> IN_PLACE_FILTERS = Set.of("sort", "rsort", "reverse");

    public ExtensionCustomizer(Extension ext) {
        super(ext);
    }

    @Override
    public Map<String, Filter> getFilters() {
        Map<String, Filter> list = Optional
            .ofNullable(super.getFilters())
            .map(HashMap::new)
            .orElse(new HashMap<>());

        list.remove("escape");
        list.remove("raw");
        list.remove("replace");
        list.remove("numberformat");

        list.put("numberFormat", new NumberFormatFilter());
        list.put("replace", new ReplaceFilter());

        IN_PLACE_FILTERS.forEach(name -> list.computeIfPresent(name, (key, filter) -> new CopyingFilter(filter)));

        return list;
    }

    @Override
    public Map<String, Test> getTests() {
        return super.getTests();
    }

    @Override
    public Map<String, Function> getFunctions() {
        Map<String, Function> list = Optional
            .ofNullable(super.getFunctions())
            .map(HashMap::new)
            .orElse(new HashMap<>());

        list.remove("l18n");

        return list;
    }

    @Override
    public List<TokenParser> getTokenParsers() {
        List<TokenParser> list = Optional
            .ofNullable(super.getTokenParsers())
            .map(ArrayList::new)
            .orElseGet(ArrayList::new);

        list.removeIf(x -> x instanceof AutoEscapeTokenParser);
        list.removeIf(x -> x instanceof ExtendsTokenParser);
        list.removeIf(x -> x instanceof EmbedTokenParser);
        list.removeIf(x -> x instanceof FlushTokenParser);
        list.removeIf(x -> x instanceof ImportTokenParser);
        list.removeIf(x -> x instanceof IncludeTokenParser);
        list.removeIf(x -> x instanceof ParallelTokenParser);
        list.removeIf(x -> x instanceof CacheTokenParser);
        list.removeIf(x -> x instanceof FromTokenParser);
        list.replaceAll(parser -> switch (parser) {
            case ForTokenParser ignored -> new ProtectedVariables.ProtectedForTokenParser();
            case SetTokenParser ignored -> new ProtectedVariables.ProtectedSetTokenParser();
            case MacroTokenParser ignored -> new ProtectedVariables.ProtectedMacroTokenParser();
            default -> parser;
        });

        return list;
    }

    @Override
    public List<BinaryOperator> getBinaryOperators() {
        return super.getBinaryOperators();
    }

    @Override
    public List<UnaryOperator> getUnaryOperators() {
        return super.getUnaryOperators();
    }

    @Override
    public Map<String, Object> getGlobalVariables() {
        return super.getGlobalVariables();
    }

    @Override
    public List<NodeVisitorFactory> getNodeVisitors() {
        List<NodeVisitorFactory> list = Optional
            .ofNullable(super.getNodeVisitors())
            .map(ArrayList::new)
            .orElseGet(ArrayList::new);

        return list;
    }

    @Override
    public List<AttributeResolver> getAttributeResolver() {
        return super.getAttributeResolver();
    }

    /** Gives the filter a copy of the list, for the Pebble filters that modify their input, which can be unmodifiable. */
    private record CopyingFilter(Filter delegate) implements Filter {
        @Override
        public List<String> getArgumentNames() {
            return delegate.getArgumentNames();
        }

        @Override
        public Object apply(Object input, Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) {
            return delegate.apply(input instanceof List<?> list ? new ArrayList<>(list) : input, args, self, context, lineNumber);
        }
    }
}
