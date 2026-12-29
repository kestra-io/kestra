package io.kestra.core.models.tasks.runners;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import lombok.Getter;

/**
 * Base class for script engine log consumer.
 * Used to retrieve the script logs and outputs.
 */
public abstract class AbstractLogConsumer implements BiConsumer<String, Boolean> {
    protected final AtomicInteger stdOutCount = new AtomicInteger();

    protected final AtomicInteger stdErrCount = new AtomicInteger();

    @Getter
    protected final Map<String, Object> outputs = new HashMap<>();

    public abstract void accept(String line, Boolean isStdErr, Instant instant);

    public int getStdOutCount() {
        return this.stdOutCount.get();
    }

    public int getStdErrCount() {
        return this.stdErrCount.get();
    }

    /**
     * Returns the end of the text printed by the commands, limited in size and with secrets masked,
     * or {@code null} if this consumer does not keep it.
     */
    public String getLogTail() {
        return null;
    }
}
