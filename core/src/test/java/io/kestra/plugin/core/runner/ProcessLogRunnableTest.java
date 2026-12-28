package io.kestra.plugin.core.runner;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.tasks.runners.AbstractLogConsumer;

import static org.assertj.core.api.Assertions.assertThat;

class ProcessLogRunnableTest {
    private static final int MAX_LINE_LENGTH = 100;

    @Test
    void shouldSplitLinesOnEveryLineTerminator() {
        assertThat(read("unix\nwindows\r\nprogress\rblank\n\nunterminated"))
            .containsExactly("unix", "windows", "progress", "blank", "", "unterminated");
    }

    @Test
    void shouldPassOnALineThatNeverEnds() {
        List<String> lines = read("a".repeat(2 * MAX_LINE_LENGTH + 1));

        assertThat(lines).extracting(String::length)
            .containsExactly(MAX_LINE_LENGTH, MAX_LINE_LENGTH, 1);
    }

    @Test
    void shouldNotAddAnEmptyLineAfterALineOfExactlyTheMaxLength() {
        String line = "a".repeat(MAX_LINE_LENGTH);

        assertThat(read(line + "\r\n" + line + "\n\nnext")).containsExactly(line, line, "", "next");
    }

    @Test
    void shouldNotSplitASurrogatePair() {
        String start = "a".repeat(MAX_LINE_LENGTH - 1);

        assertThat(read(start + "\uD83D\uDE00b")).containsExactly(start + "\uD83D\uDE00", "b");
    }

    @Test
    void shouldSignalTheEndOfALineSplitAtExactlyTheMaxLength() {
        String line = "a".repeat(MAX_LINE_LENGTH);

        assertThat(read(line + "\nnext\n", "<end>")).containsExactly(line, "<end>", "next");
    }

    private static List<String> read(String output) {
        return read(output, null);
    }

    private static List<String> read(String output, String endOfSplitLine) {
        List<String> lines = new ArrayList<>();
        AbstractLogConsumer consumer = new AbstractLogConsumer() {
            @Override
            public void accept(String line, Boolean isStdErr, Instant instant) {
                lines.add(line);
            }

            @Override
            public void accept(String line, Boolean isStdErr) {
                lines.add(line);
            }

            @Override
            public void endOfSplitLine(boolean isStdErr) {
                if (endOfSplitLine != null) {
                    lines.add(endOfSplitLine);
                }
            }
        };
        new Process.LogRunnable(new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)), consumer, false, MAX_LINE_LENGTH).run();
        return lines;
    }
}
