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
     * Returns the PebbleEngine for every expression rendered on behalf of the UI or the API (eval endpoint,
     * display of expressions, previews), as opposed to expressions run by a flow.
     *
     * <ul>
     * <li>Functions implementing {@link DeniedInSecuredRenderer} are removed.</li>
     * <li>Functions implementing {@link MaskedInSecuredRenderer} are called but their result is masked when
     * {@code maskSensitiveFunctions} is true, and removed otherwise.</li>
     * <li>Other functions behave as usual.</li>
     * </ul>
     */
    public PebbleEngine createSecured(boolean maskSensitiveFunctions) {
        PebbleEngine.Builder builder = newPebbleEngineBuilder();

        // registerExtensionCustomizer only wraps Pebble's built-in extensions, not those added here,
        // so the filtering has to be applied explicitly to each bean extension.
        this.applicationContext.getBeansOfType(Extension.class).stream()
            .map(extension -> new SecuredExtensionCustomizer(extension, maskSensitiveFunctions))
            .forEach(builder::extension);

        return builder.build();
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
     * Still invokes the {@code delegate}, so its errors are preserved (a missing secret still throws),
     * but replaces a successful result with a mask.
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
     * A Pebble {@link io.pebbletemplates.pebble.extension.ExtensionCustomizer} for the secured engine,
     * see {@link #createSecured(boolean)}.
     */
    static final class SecuredExtensionCustomizer extends io.pebbletemplates.pebble.extension.ExtensionCustomizer {
        private final boolean maskSensitiveFunctions;

        SecuredExtensionCustomizer(Extension ext, boolean maskSensitiveFunctions) {
            super(ext);
            this.maskSensitiveFunctions = maskSensitiveFunctions;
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
                if (function instanceof DeniedInSecuredRenderer) {
                    return;
                }

                if (function instanceof MaskedInSecuredRenderer) {
                    if (maskSensitiveFunctions) {
                        result.put(name, new MaskingFunction(function));
                    }
                } else {
                    result.put(name, function);
                }
            });
            return result;
        }
    }
}
