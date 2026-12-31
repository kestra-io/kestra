package io.kestra.core.contexts;

import io.micronaut.context.ApplicationContext;
import io.micronaut.management.health.indicator.HealthIndicator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;

class KestraQueueBeansFactoryTest {

    @Test
    void shouldResolveHealthIndicatorsWhenNoQueueTypeConfigured() {
        try (ApplicationContext context = ApplicationContext.builder().deduceEnvironment(false).start()) {
            assertThatCode(() -> context.getBeanDefinitions(HealthIndicator.class)).doesNotThrowAnyException();
        }
    }
}
