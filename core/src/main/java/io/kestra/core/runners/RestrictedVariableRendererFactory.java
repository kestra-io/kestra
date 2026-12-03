package io.kestra.core.runners;

import io.kestra.core.runners.pebble.PebbleEngineFactory;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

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
            restrictedVariableRenderer = applicationContext.createBean(VariableRenderer.class);
            restrictedVariableRenderer.setPebbleEngine(pebbleEngineFactory.createRestricted(false));
        }
        return restrictedVariableRenderer;
    }
}
