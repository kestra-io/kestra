package io.kestra.core.models.tasks.runners;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LogLineOutputStreamTest {
    @Test
    void shouldSplitLinesOnEveryLineTerminator() throws IOException {
        assertThat(read("unix\nwindows\r\nprogress\rblank\n\nopen end"))
            .containsExactly("unix", "windows", "progress", "blank", "", "open end");
    }

    @Test
    void shouldCutALineLongerThanTheLimit() throws IOException {
        assertThat(read("0123456789\n0123456789abc\nnext"))
            .containsExactly("0123456789", "0123456789", "The previous line was cut at 10 bytes.", "next");
    }

    @Test
    void shouldKeepTheLineAcrossWritesWhenItEndsInALaterOne() throws IOException {
        var lines = new ArrayList<String>();

        try (var stream = new LogLineOutputStream(10, lines::add)) {
            stream.write("ab\r".getBytes(StandardCharsets.UTF_8));
            stream.write('\n');
            stream.write("cd".getBytes(StandardCharsets.UTF_8));
            stream.write('e');
        }

        assertThat(lines).containsExactly("ab", "cde");
    }

    private static List<String> read(String log) throws IOException {
        var lines = new ArrayList<String>();
        try (var stream = new LogLineOutputStream(10, lines::add)) {
            stream.transferFrom(new ByteArrayInputStream(log.getBytes(StandardCharsets.UTF_8)));
        }
        return lines;
    }
}
