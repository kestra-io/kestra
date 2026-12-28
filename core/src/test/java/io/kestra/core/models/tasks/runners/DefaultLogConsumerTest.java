package io.kestra.core.models.tasks.runners;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.utils.IdUtils;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
@Property(name = "kestra.tasks.logs.max-line-length", value = "" + DefaultLogConsumerTest.MAX_LINE_LENGTH)
class DefaultLogConsumerTest {
    static final int MAX_LINE_LENGTH = 1024 * 1024;

    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void markerLinesAreSwallowedAndNotCounted() {
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        consumer.accept("##kestra:log:debug##", false);
        assertThat(consumer.getStdOutCount()).isZero();
        assertThat(consumer.getStdErrCount()).isZero();

        consumer.accept("##kestra:log:info##", false);
        assertThat(consumer.getStdOutCount()).isZero();
        assertThat(consumer.getStdErrCount()).isZero();
    }

    @Test
    void regularLinesAreCounted() {
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        consumer.accept("##kestra:log:debug##", false);
        consumer.accept("some before-command output", false);
        consumer.accept("##kestra:log:info##", false);
        consumer.accept("main output", false);

        assertThat(consumer.getStdOutCount()).isEqualTo(2);
        assertThat(consumer.getStdErrCount()).isZero();
    }

    @Test
    void stderrLinesAreCountedEvenInDebugMode() {
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        consumer.accept("##kestra:log:debug##", false);
        consumer.accept("stderr during beforeCommands", true);

        assertThat(consumer.getStdErrCount()).isEqualTo(1);
        assertThat(consumer.getStdOutCount()).isZero();
    }

    @Test
    void linesInDebugModeAreLoggedAtDebugLevel() {
        // Given
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        var listAppender = new ListAppender<ILoggingEvent>();
        listAppender.start();
        var logger = (ch.qos.logback.classic.Logger) runContext.logger();
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        logger.addAppender(listAppender);

        // When
        consumer.accept("##kestra:log:debug##", false);
        consumer.accept("before-command output", false);
        consumer.accept("##kestra:log:info##", false);
        consumer.accept("main output", false);

        // Then
        List<ILoggingEvent> events = listAppender.list;
        assertThat(events).anySatisfy(e ->
        {
            assertThat(e.getFormattedMessage()).isEqualTo("before-command output");
            assertThat(e.getLevel()).isEqualTo(ch.qos.logback.classic.Level.DEBUG);
        });
        assertThat(events).anySatisfy(e ->
        {
            assertThat(e.getFormattedMessage()).isEqualTo("main output");
            assertThat(e.getLevel()).isEqualTo(ch.qos.logback.classic.Level.INFO);
        });
    }

    @Test
    void shouldNotLogTheOutputLineThatARunnerSplit() {
        // Given
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        var listAppender = new ListAppender<ILoggingEvent>();
        listAppender.start();
        ((ch.qos.logback.classic.Logger) runContext.logger()).addAppender(listAppender);
        String start = "::{\"encryptedOutputs\":\"";

        // When
        consumer.accept(start + "a".repeat(MAX_LINE_LENGTH - start.length()), false);
        consumer.accept("secret\"}::", false);
        consumer.accept("next line", false);

        // Then
        assertThat(listAppender.list).extracting(ILoggingEvent::getFormattedMessage).satisfiesExactly(
            error -> assertThat(error).contains("which is ignored"),
            next -> assertThat(next).isEqualTo("next line")
        );
    }

    @Test
    void shouldLogTheNextLineWhenTheSplitOutputLineEndedWithAFullPart() {
        // Given
        var runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        var consumer = new DefaultLogConsumer(runContext);

        var listAppender = new ListAppender<ILoggingEvent>();
        listAppender.start();
        ((ch.qos.logback.classic.Logger) runContext.logger()).addAppender(listAppender);
        String start = "::{\"encryptedOutputs\":\"";

        // When
        consumer.accept(start + "a".repeat(MAX_LINE_LENGTH - start.length()), false);
        consumer.accept("a".repeat(MAX_LINE_LENGTH - 4) + "\"}::", false);
        consumer.endOfSplitLine(false);
        consumer.accept("next line", false);

        // Then
        assertThat(listAppender.list).extracting(ILoggingEvent::getFormattedMessage).satisfiesExactly(
            error -> assertThat(error).contains("which is ignored"),
            next -> assertThat(next).isEqualTo("next line")
        );
    }
}
