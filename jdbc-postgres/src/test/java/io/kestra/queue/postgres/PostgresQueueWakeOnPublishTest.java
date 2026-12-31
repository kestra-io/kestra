package io.kestra.queue.postgres;

import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.jdbc.queue.AbstractJdbcQueueWakeOnPublishTest;

import io.micronaut.context.annotation.Property;

@KestraTest(environments = { "test", "queue" })
@Execution(ExecutionMode.SAME_THREAD)
@Property(name = "kestra.jdbc.queues.min-poll-interval", value = "30s")
@Property(name = "kestra.jdbc.queues.max-poll-interval", value = "30s")
class PostgresQueueWakeOnPublishTest extends AbstractJdbcQueueWakeOnPublishTest {
}
