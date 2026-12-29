package io.kestra.repository.postgres;

import java.sql.Connection;
import java.sql.Statement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.postgresql.PGConnection;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.queues.QueueException;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.queue.jdbc.client.JdbcQueueClient;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest(environments = { "test", "queue" }, rebuildContext = true)
@Property(name = "kestra.queue.type", value = "postgres")
@Execution(ExecutionMode.SAME_THREAD)
class PostgresQueueNotifyAfterCommitTest {
    private static final String QUEUE = "after_commit";

    @Inject
    private JdbcQueueClient queueClient;

    @Inject
    private JooqDSLContextWrapper dslContextWrapper;

    @Inject
    private QueueJdbcDataSourceProvider dataSourceProvider;

    @Inject
    private JdbcTestUtils jdbcTestUtils;

    @BeforeEach
    void init() {
        jdbcTestUtils.drop();
        jdbcTestUtils.migrate();
    }

    @Test
    void shouldNotifyOnlyOnceTheTransactionIsCommitted() throws Exception {
        try (Connection connection = dataSourceProvider.openUnpooledConnection(); Statement statement = connection.createStatement()) {
            statement.execute("LISTEN \"%s\"".formatted(PgQueueChannels.channelFor(QUEUE)));
            PGConnection listener = connection.unwrap(PGConnection.class);

            dslContextWrapper.transaction(outer ->
            {
                publish();
                assertThat(listener.getNotifications(500)).isNullOrEmpty();
            });

            assertThat(listener.getNotifications(5000)).hasSize(1);
        }
    }

    private void publish() {
        try {
            queueClient.publish(QUEUE, null, "key", "{}");
        } catch (QueueException e) {
            throw new IllegalStateException(e);
        }
    }
}
