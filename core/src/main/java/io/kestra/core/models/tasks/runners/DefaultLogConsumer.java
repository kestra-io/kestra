package io.kestra.core.models.tasks.runners;

import java.time.Instant;
import java.util.Queue;

import com.google.common.collect.EvictingQueue;
import com.google.common.collect.Queues;

import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;

/**
 * Default implementation of an @{link {@link AbstractLogConsumer}}
 */
public class DefaultLogConsumer extends AbstractLogConsumer {
    private static final String LOG_DEBUG_MARKER = "##kestra:log:debug##";
    private static final String LOG_INFO_MARKER = "##kestra:log:info##";

    static final int LOG_TAIL_LINES = 100;

    private final RunContext runContext;
    private final Queue<String> lastLines = Queues.synchronizedQueue(EvictingQueue.create(LOG_TAIL_LINES));
    private volatile boolean debugMode = false;

    public DefaultLogConsumer(RunContext runContext) {
        this.runContext = runContext;
    }

    @Override
    public void accept(String line, Boolean isStdErr) {
        this.accept(line, isStdErr, null);
    }

    public void accept(String line, Boolean isStdErr, Instant instant) {
        if (LOG_DEBUG_MARKER.equals(line)) {
            debugMode = true;
            return;
        }
        if (LOG_INFO_MARKER.equals(line)) {
            debugMode = false;
            return;
        }
        outputs.putAll(PluginUtilsService.parseOut(line, runContext.logger(), runContext, isStdErr, instant, debugMode));

        if (isStdErr || !debugMode) {
            lastLines.add(line);
        }

        if (isStdErr) {
            this.stdErrCount.incrementAndGet();
        } else {
            this.stdOutCount.incrementAndGet();
        }
    }

    @Override
    public String getLogTail() {
        return ((DefaultRunContext) runContext).maskSecrets(String.join("\n", lastLines.toArray(String[]::new)));
    }
}
