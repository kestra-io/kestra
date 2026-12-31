package io.kestra.core.models.tasks.runners;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;

/**
 * Default implementation of an @{link {@link AbstractLogConsumer}}
 */
public class DefaultLogConsumer extends AbstractLogConsumer {
    private static final String LOG_DEBUG_MARKER = "##kestra:log:debug##";
    private static final String LOG_INFO_MARKER = "##kestra:log:info##";

    private final RunContext runContext;
    private final int maxLineLength;
    private volatile boolean debugMode = false;
    /** The streams, keyed by whether they are stderr, in the middle of a split line. Each is read by its own thread. */
    private final Set<Boolean> splitMarkers = ConcurrentHashMap.newKeySet();

    public DefaultLogConsumer(RunContext runContext) {
        this.runContext = runContext;
        this.maxLineLength = maxLineLength(runContext);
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
        if (isPartOfSplitMarker(line, isStdErr)) {
            return;
        }
        if (runContext instanceof DefaultRunContext defaultRunContext) {
            defaultRunContext.awaitLogCapacity();
        }
        outputs.putAll(PluginUtilsService.parseOut(line, runContext.logger(), runContext, isStdErr, instant, debugMode));

        if (isStdErr) {
            this.stdErrCount.incrementAndGet();
        } else {
            this.stdOutCount.incrementAndGet();
        }
    }

    @Override
    public void endOfSplitLine(boolean isStdErr) {
        splitMarkers.remove(isStdErr);
    }

    /**
     * Recognizes the parts of a {@code ::{...}::} line split by a task runner. They must not be logged, as they may carry
     * encrypted outputs that can no longer be redacted.
     */
    private boolean isPartOfSplitMarker(String line, boolean isStdErr) {
        boolean endsHere = line == null || line.length() < maxLineLength;
        if (splitMarkers.contains(isStdErr)) {
            if (endsHere) {
                splitMarkers.remove(isStdErr);
            }
            return true;
        }
        if (endsHere || !line.startsWith("::{") || line.stripTrailing().endsWith("}::")) {
            return false;
        }
        splitMarkers.add(isStdErr);
        runContext.logger().error(
            "The script wrote a '::{...}::' line longer than {} characters, which is ignored. Write large outputs to a file and declare it in 'outputFiles', or increase 'kestra.tasks.logs.max-line-length'.",
            maxLineLength
        );
        return true;
    }
}
