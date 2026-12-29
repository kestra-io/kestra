package io.kestra.core.runners;

import java.util.List;

import io.kestra.core.runners.pebble.PebbleEngineFactory;
import io.kestra.core.runners.pebble.functions.DataURLFunction;
import io.kestra.core.runners.pebble.functions.FileExistsFunction;
import io.kestra.core.runners.pebble.functions.FileSizeFunction;
import io.kestra.core.runners.pebble.functions.FileURIFunction;
import io.kestra.core.runners.pebble.functions.HttpFunction;
import io.kestra.core.runners.pebble.functions.IsFileEmptyFunction;
import io.kestra.core.runners.pebble.functions.KvFunction;
import io.kestra.core.runners.pebble.functions.ReadFileFunction;
import io.kestra.core.runners.pebble.functions.SecretFunction;
import io.kestra.core.runners.pebble.functions.SubflowFunction;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Creates a {@link VariableRenderer} masking {@code secret()} and {@code kv()} at the function level, i.e. the
 * expression itself only ever sees {@code ******}, and removing the functions listed by {@link #blockedFunctions()}.
 * <p>
 * This is meant for expressions supplied by a caller (e.g. the execution eval endpoint), where evaluating on the
 * real value would let the caller extract it one character at a time. Flow-authored expressions, like input
 * defaults, must instead be evaluated on the real values and have the secrets masked in their output, see
 * {@link FlowInputOutput} (#18195).
 */
@Singleton
public class SecureVariableRendererFactory {

    private final PebbleEngineFactory pebbleEngineFactory;
    private final ApplicationContext applicationContext;

    private VariableRenderer secureVariableRenderer;

    @Inject
    public SecureVariableRendererFactory(ApplicationContext applicationContext, PebbleEngineFactory pebbleEngineFactory) {
        this.pebbleEngineFactory = pebbleEngineFactory;
        this.applicationContext = applicationContext;
    }

    /**
     * Creates or returns the existing secured {@link VariableRenderer} instance.
     *
     * @return the secured {@link VariableRenderer} instance
     */
    public synchronized VariableRenderer createOrGet() {
        if (this.secureVariableRenderer == null) {
            // Explicitly create a new instance through the application context to ensure
            // eventual custom VariableRenderer implementation is used
            secureVariableRenderer = applicationContext.createBean(VariableRenderer.class);
            secureVariableRenderer.setPebbleEngine(
                pebbleEngineFactory.createWithMaskedFunctions(secureVariableRenderer, List.of(SecretFunction.NAME, KvFunction.NAME), blockedFunctions())
            );
        }
        return secureVariableRenderer;
    }

    /**
     * Functions removed from the engine because they act, authenticate or access storage as the flow, which masking their result cannot prevent.
     */
    protected List<String> blockedFunctions() {
        return List.of(
            HttpFunction.NAME,
            SubflowFunction.NAME,
            ReadFileFunction.NAME,
            DataURLFunction.NAME,
            FileURIFunction.NAME,
            FileExistsFunction.NAME,
            FileSizeFunction.NAME,
            IsFileEmptyFunction.NAME
        );
    }
}
