package io.kestra.core.runners;

import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.PebbleEngineFactory;
import io.micronaut.core.annotation.Nullable;
import io.pebbletemplates.pebble.PebbleEngine;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class SecuredVariableRenderer extends VariableRenderer {
    @Inject
    public SecuredVariableRenderer(PebbleEngineFactory pebbleEngineFactory, @Nullable VariableConfiguration variableConfiguration) {
        PebbleEngine pebbleEngine = pebbleEngineFactory.createRestricted();
        super(pebbleEngine, variableConfiguration);
    }
}
