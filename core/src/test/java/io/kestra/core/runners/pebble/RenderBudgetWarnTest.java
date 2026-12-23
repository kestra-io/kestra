package io.kestra.core.runners.pebble;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.VariableRenderer;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest
@Property(name = "kestra.variables.max-computed-size", value = "1000000")
@Property(name = "kestra.variables.max-computed-size-action", value = "WARN")
class RenderBudgetWarnTest {
    @Inject
    VariableRenderer variableRenderer;

    @Test
    void shouldWarnOnceWithTheTotalComputedAtTheEndOfTheRenderWhenActionIsWarn() throws IllegalVariableEvaluationException {
        String template = "{% set s = 'a' %}{% for i in range(1, 22) %}{% set s = s ~ s %}{% endfor %}{{ s | length }}";
        Map<String, Object> variables = Map.of(
            "flow", Map.of("namespace", "company.team", "id", "budget", "tenantId", "main"),
            "execution", Map.of("id", "exec-1")
        );
        Logger logger = (Logger) LoggerFactory.getLogger(RenderBudget.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        String rendered;
        try {
            rendered = variableRenderer.render(template, variables);
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(rendered).isEqualTo("4194304");
        assertThat(appender.list).singleElement()
            .extracting(ILoggingEvent::getFormattedMessage)
            .asString()
            .contains("flow 'company.team.budget' of tenant 'main' in execution 'exec-1' computed 8388629 characters");
    }
}
