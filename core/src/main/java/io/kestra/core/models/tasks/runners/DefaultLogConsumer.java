package io.kestra.core.models.tasks.runners;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;

/**
 * Default implementation of an @{link {@link AbstractLogConsumer}}
 */
public class DefaultLogConsumer extends AbstractLogConsumer {
    private static final String LOG_DEBUG_MARKER = "##kestra:log:debug##";
    private static final String LOG_INFO_MARKER = "##kestra:log:info##";

    static final int MAX_LOG_TAIL_LENGTH = 16_384;

    private final RunContext runContext;
    private final Deque<String> lastLines = new ArrayDeque<>();
    private int lastLinesLength = 0;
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
            this.keepLine(line);
        }

        if (isStdErr) {
            this.stdErrCount.incrementAndGet();
        } else {
            this.stdOutCount.incrementAndGet();
        }
    }

    @Override
    public String getLogTail() {
        String tail;
        synchronized (lastLines) {
            tail = String.join("\n", lastLines);
        }
        // mask before cutting, a secret cut in half would no longer be recognized
        var masked = ((DefaultRunContext) runContext).maskSecrets(tail);
        return masked.substring(Math.max(0, masked.length() - MAX_LOG_TAIL_LENGTH));
    }

    private void keepLine(String line) {
        // stdout and stderr are read by different threads
        synchronized (lastLines) {
            lastLines.addLast(line);
            // + 1 for the line break, otherwise empty lines would never be evicted
            lastLinesLength += line.length() + 1;
            while (lastLinesLength - lastLines.getFirst().length() - 1 > MAX_LOG_TAIL_LENGTH) {
                lastLinesLength -= lastLines.removeFirst().length() + 1;
            }
        }
    }
}
