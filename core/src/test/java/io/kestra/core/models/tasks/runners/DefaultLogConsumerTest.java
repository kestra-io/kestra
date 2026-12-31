package io.kestra.core.models.tasks.runners;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.RunVariables;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.debug.Return;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class DefaultLogConsumerTest {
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
    void shouldKeepOnlyTheLastLinesInTheLogTail() {
        var consumer = new DefaultLogConsumer(runContextFactory.of("id", "namespace", IdUtils.create()));

        for (int i = 0; i <= DefaultLogConsumer.LOG_TAIL_LINES; i++) {
            consumer.accept("line %d".formatted(i), false);
        }

        assertThat(consumer.getLogTail().lines())
            .hasSize(DefaultLogConsumer.LOG_TAIL_LINES)
            .startsWith("line 1")
            .endsWith("line 100");
    }

    @Test
    void shouldLeaveBeforeCommandsOutputOutOfTheLogTailUnlessItIsAnError() {
        var consumer = new DefaultLogConsumer(runContextFactory.of("id", "namespace", IdUtils.create()));

        consumer.accept("##kestra:log:debug##", false);
        consumer.accept("Downloading package", false);
        consumer.accept("package not found", true);
        consumer.accept("##kestra:log:info##", false);
        consumer.accept("main output", false);

        assertThat(consumer.getLogTail()).isEqualTo("package not found\nmain output");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldMaskSecretsInTheLogTail() {
        var runContext = TestsUtils.mockRunContext(runContextFactory, Return.builder().id("return").type(Return.class.getName()).build(), Map.of());
        var consumer = new DefaultLogConsumer(runContext);
        var secret = "my-secret-value";
        ((Consumer<String>) runContext.getVariables().get(RunVariables.SECRET_CONSUMER_VARIABLE_NAME)).accept(secret);

        consumer.accept("token is %s".formatted(secret), false);

        assertThat(consumer.getLogTail()).isEqualTo("token is ******");
    }
}
