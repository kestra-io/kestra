package io.kestra.core.runners.pebble;

import java.util.*;

import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.functions.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Nullable;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.extension.Extension;
import io.pebbletemplates.pebble.extension.Function;
import io.pebbletemplates.pebble.lexer.Syntax;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class PebbleEngineFactory {

    private final ApplicationContext applicationContext;
    private final VariableConfiguration variableConfiguration;
    private final MeterRegistry meterRegistry;

    @Inject
    public PebbleEngineFactory(ApplicationContext applicationContext, @Nullable VariableConfiguration variableConfiguration, MeterRegistry meterRegistry) {
        this.applicationContext = applicationContext;
        this.variableConfiguration = variableConfiguration;
        this.meterRegistry = meterRegistry;
    }

    public PebbleEngine create() {
        PebbleEngine.Builder builder = newPebbleEngineBuilder();
        this.applicationContext.getBeansOfType(Extension.class).forEach(builder::extension);
        return builder.build();
    }

    public PebbleEngine createWithCustomSyntax(Syntax syntax, Class<? extends Extension> extension) {
        PebbleEngine.Builder builder = newPebbleEngineBuilder()
            .syntax(syntax);
        this.applicationContext.getBeansOfType(extension).forEach(builder::extension);
        return builder.build();
    }

    /**
     * Returns a PebbleEngine suitable for safe display-time expression resolution that should be used when
     * rendering variables from the UI/API.
     *
     * <ul>
     * <li>Functions implementing {@link DeniedInSecuredRenderer} are removed.</li>
     * <li>Functions implementing {@link MaskedInSecuredRenderer} are called but their result masked.</li>
     * <li>Other functions behaves as usual.</li>
     * </ul>
     */
    public PebbleEngine createRestricted() {
        PebbleEngine.Builder builder = newPebbleEngineBuilder();

        // Decorate each extension with a DisplayExtensionCustomizer so only safe functions survive.
        // registerExtensionCustomizer only wraps Pebble's built-in extensions, not those added here,
        // so the display filtering has to be applied explicitly to each bean extension.
        this.applicationContext.getBeansOfType(Extension.class).stream()
            .map(extension -> new SecuredExtensionCustomizer(extension))
            .forEach(builder::extension);

        return builder.build();
    }

    protected List<String> maskedFunctions() {
        return Collections.emptyList();
    }

    protected List<String> blockedFunctions() {
        return Collections.emptyList();
    }

    private PebbleEngine.Builder newPebbleEngineBuilder() {
        PebbleEngine.Builder builder = new PebbleEngine.Builder()
            .registerExtensionCustomizer(ExtensionCustomizer::new)
            .strictVariables(true)
            .cacheActive(this.variableConfiguration.getCacheEnabled())
            .newLineTrimming(false)
            .autoEscaping(false)
            .allowOverrideCoreOperators(true);

        if (this.variableConfiguration.getCacheEnabled()) {
            PebbleLruCache cache = new PebbleLruCache(this.variableConfiguration.getCacheSize());
            cache.register(meterRegistry);
            builder = builder.templateCache(cache);
        }
        return builder;
    }

    /**
     * A {@link Function} that still invokes the {@code delegate} — so its validation and errors are
     * preserved (e.g. {@code secret()} for a missing key still throws) — but replaces a
     * <em>successful</em> result with {@code mask}. Used by the secure renderer to mask secret values
     * without hiding evaluation failures.
     */
    private record MaskingFunction(Function delegate) implements Function {
        private static final String MASK = "******";

        @Override
        public List<String> getArgumentNames() {
            return delegate.getArgumentNames();
        }

        @Override
        public Object execute(Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) {
            delegate.execute(args, self, context, lineNumber);
            return MASK;
        }
    }

    /**
     * A Pebble {@link io.pebbletemplates.pebble.extension.ExtensionCustomizer} secured to be used in the UI/API:
     * it denied using some functions and masked others.
     */
    static final class SecuredExtensionCustomizer extends io.pebbletemplates.pebble.extension.ExtensionCustomizer {

        SecuredExtensionCustomizer(Extension ext) {
            super(ext);
        }

        @Override
        public Map<String, Function> getFunctions() {
            Map<String, Function> functions = super.getFunctions();
            if (functions == null) {
                return null;
            }

            Map<String, Function> result = new HashMap<>();
            functions.forEach((name, function) ->
            {
                if (!(function instanceof DeniedInSecuredRenderer)) {
                    result.put(name, function);
                } else if (function instanceof MaskedInSecuredRenderer) {
                    result.put(name, new MaskingFunction(function));
                }
                // Everything implemented DeniedInSecuredRenderer is dropped.
            });
            return result;
        }
    }
}
