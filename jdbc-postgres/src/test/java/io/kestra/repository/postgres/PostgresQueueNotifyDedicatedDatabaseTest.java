package io.kestra.repository.postgres;

import java.time.Duration;
import java.util.Map;

import org.jooq.conf.Settings;
import org.junit.jupiter.api.Test;

import io.kestra.core.contexts.configuration.RepositoryConfiguration;
import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.jdbc.runner.QueueJdbcConfiguration;
import io.kestra.queue.poller.QueueWaker;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Context;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresQueueNotifyDedicatedDatabaseTest {
    @Test
    void shouldWakeSubscriberWhenOnlyTheQueueDatabaseIsConfigured() throws Exception {
        // Given
        try (
            var provider = new QueueJdbcDataSourceProvider(
                new QueueJdbcConfiguration(
                    Map.of(
                        "type", "postgres", "url", "jdbc:postgresql://localhost:5432/kestra_unit", "username", "kestra", "password", "k3str4"
                    )
                ),
                new Settings(), null, null, new RepositoryConfiguration("h2"), ""
            );
            var context = ApplicationContext.builder()
                .deduceEnvironment(false)
                .beansPredicate(bean -> !bean.getAnnotationMetadata().hasStereotype(Context.class))
                .properties(Map.of("kestra.repository.type", "h2", "kestra.queue.type", "postgres"))
                .singletons(provider)
                .start()
        ) {
            QueueWaker waker = context.getBean(PgQueueSignalRegistry.class).waker("dedicated", null);
            // the listener wakes everyone when it connects and when it starts listening to a channel
            assertThat(waker.await(Duration.ofSeconds(10))).isTrue();
            while (waker.await(Duration.ofSeconds(1))) {
            }

            // When
            context.getBean(PostgresQueueChangeNotifier.class).notifyChange("dedicated", null);

            // Then
            assertThat(waker.await(Duration.ofSeconds(5))).isTrue();
        }
    }
}
