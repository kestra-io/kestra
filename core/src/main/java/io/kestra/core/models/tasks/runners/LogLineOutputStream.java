package io.kestra.core.models.tasks.runners;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import io.kestra.core.runners.RunContext;

/**
 * Splits the log written to it into lines, without ever holding more than {@code maxLineBytes} of it, as a script can
 * write without ever ending the line. The rest of a line that is too long is dropped.
 */
public class LogLineOutputStream extends OutputStream {
    public static final int DEFAULT_MAX_LINE_BYTES = AbstractLogConsumer.DEFAULT_MAX_LINE_LENGTH;

    private static final int BUFFER_BYTES = 32 * 1024;

    private final int maxLineBytes;
    private final Consumer<String> lineConsumer;
    private final Consumer<String> cutLineConsumer;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private boolean skipRestOfLine = false;
    private boolean afterCarriageReturn = false;

    /** Passes on the start of a line that is too long, followed by a message, except for a {@code ::{...}::} one which is only reported. */
    public LogLineOutputStream(int maxLineBytes, Consumer<String> lineConsumer) {
        this(maxLineBytes, lineConsumer, start ->
        {
            // It may carry encrypted outputs that can no longer be redacted.
            if (start.startsWith("::{")) {
                lineConsumer.accept("A '::{...}::' line longer than " + maxLineBytes + " bytes was ignored. Write large outputs to a file and declare it in 'outputFiles'.");
            } else {
                lineConsumer.accept(start);
                lineConsumer.accept("The previous line was cut at " + maxLineBytes + " bytes.");
            }
        });
    }

    /** @param cutLineConsumer receives the start of each line that is too long, instead of {@code lineConsumer} */
    public LogLineOutputStream(int maxLineBytes, Consumer<String> lineConsumer, Consumer<String> cutLineConsumer) {
        this.maxLineBytes = maxLineBytes;
        this.lineConsumer = lineConsumer;
        this.cutLineConsumer = cutLineConsumer;
    }

    /** @return the {@code kestra.tasks.logs.max-line-length} of the server, to count in bytes */
    public static int maxLineBytes(RunContext runContext) {
        return AbstractLogConsumer.maxLineLength(runContext);
    }

    @Override
    public void write(int b) {
        if (b == '\n' || b == '\r') {
            endLine((byte) b);
        } else {
            write(new byte[] { (byte) b }, 0, 1);
        }
    }

    @Override
    public void write(byte[] bytes, int offset, int length) {
        var end = offset + length;
        var start = offset;
        for (var i = offset; i < end; i++) {
            if (bytes[i] == '\n' || bytes[i] == '\r') {
                append(bytes, start, i - start);
                endLine(bytes[i]);
                start = i + 1;
            }
        }
        append(bytes, start, end - start);
    }

    /** Writes the whole of {@code input}, read through a 32 KiB buffer, and leaves it open. */
    public void transferFrom(InputStream input) throws IOException {
        var buffer = new byte[BUFFER_BYTES];
        for (int read; (read = input.read(buffer)) != -1;) {
            write(buffer, 0, read);
        }
    }

    private void append(byte[] bytes, int offset, int length) {
        if (length == 0) {
            return;
        }
        afterCarriageReturn = false;
        if (skipRestOfLine) {
            return;
        }
        var room = maxLineBytes - line.size();
        line.write(bytes, offset, Math.min(room, length));
        if (length > room) {
            skipRestOfLine = true;
            send(cutLineConsumer);
        }
    }

    private void endLine(byte terminator) {
        var endsCrLf = afterCarriageReturn && terminator == '\n';
        afterCarriageReturn = terminator == '\r';
        if (endsCrLf) {
            return;
        }
        if (!skipRestOfLine) {
            send(lineConsumer);
        }
        skipRestOfLine = false;
    }

    /** Passes on the last line when nothing ended it. */
    @Override
    public void close() {
        if (line.size() > 0) {
            send(lineConsumer);
        }
    }

    private void send(Consumer<String> consumer) {
        String text = line.toString(StandardCharsets.UTF_8);
        line.reset();
        consumer.accept(text);
    }
}
