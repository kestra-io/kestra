package io.kestra.core.runners;

import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.PebbleEngineFactory;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Renders expressions for display and previews, which must not read a secret or a KV entry: {@code secret()} and
 * {@code kv()} are denied rather than masked, so an expression calling them stays unresolved instead of resolving to
 * a misleading mask, see {@link PebbleEngineFactory#createSecured(boolean)}.
 */
@Singleton
public class PreviewVariableRenderer extends VariableRenderer {
    @Inject
    public PreviewVariableRenderer(PebbleEngineFactory pebbleEngineFactory, @Nullable VariableConfiguration variableConfiguration) {
        super(pebbleEngineFactory.createSecured(false), variableConfiguration);
    }
}
