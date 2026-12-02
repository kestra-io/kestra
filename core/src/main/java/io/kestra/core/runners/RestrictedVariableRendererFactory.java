package io.kestra.core.runners;

import io.kestra.core.runners.pebble.PebbleEngineFactory;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Creates a {@link VariableRenderer} on the display engine of {@link PebbleEngineFactory#createRestricted()}, for an
 * expression rendered on behalf of someone who only reads it: no IO, no side effect, and no secret value.
 */
@Singleton
public class RestrictedVariableRendererFactory {
    private final PebbleEngineFactory pebbleEngineFactory;
    private final ApplicationContext applicationContext;

    private VariableRenderer restrictedVariableRenderer;

    @Inject
    public RestrictedVariableRendererFactory(ApplicationContext applicationContext, PebbleEngineFactory pebbleEngineFactory) {
        this.pebbleEngineFactory = pebbleEngineFactory;
        this.applicationContext = applicationContext;
    }

    public synchronized VariableRenderer createOrGet() {
        if (this.restrictedVariableRenderer == null) {
            // created through the application context so that a custom VariableRenderer implementation is used
            restrictedVariableRenderer = applicationContext.createBean(VariableRenderer.class);
            restrictedVariableRenderer.setPebbleEngine(pebbleEngineFactory.createRestricted());
        }
        return restrictedVariableRenderer;
    }
}
