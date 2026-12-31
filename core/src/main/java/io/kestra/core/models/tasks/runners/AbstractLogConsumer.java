package io.kestra.core.models.tasks.runners;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;

import lombok.Getter;

/**
 * Base class for script engine log consumer.
 * Used to retrieve the script logs and outputs.
 */
public abstract class AbstractLogConsumer implements BiConsumer<String, Boolean> {
    /** Matches the default maximum size of a message sent by a worker. */
    public static final int DEFAULT_MAX_LINE_LENGTH = 10 * 1024 * 1024;

    protected final AtomicInteger stdOutCount = new AtomicInteger();

    protected final AtomicInteger stdErrCount = new AtomicInteger();

    @Getter
    protected final Map<String, Object> outputs = new HashMap<>();

    /**
     * Also called by reflection from {@code plugin-kubernetes-lib}, which supports older versions of Kestra.
     *
     * @return the number of characters after which a task runner must pass on a line that has not ended yet, as a script can
     *         write without ever ending the line
     */
    public static int maxLineLength(RunContext runContext) {
        return runContext instanceof DefaultRunContext defaultRunContext ? defaultRunContext.maxLogLineLength() : DEFAULT_MAX_LINE_LENGTH;
    }

    public abstract void accept(String line, Boolean isStdErr, Instant instant);

    /** Called by a task runner when a line it passed on in parts ends without a shorter last part. */
    public void endOfSplitLine(boolean isStdErr) {
    }

    public int getStdOutCount() {
        return this.stdOutCount.get();
    }

    public int getStdErrCount() {
        return this.stdErrCount.get();
    }
}
