package io.kestra.queue.h2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.jdbc.queue.AbstractJdbcBroadcastLateCommitTest;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

/** The periodic recheck is out of reach of the test timeouts, so only a wake-up can deliver the late message. */
@KestraTest(environments = { "test", "queue" })
@Property(name = "kestra.jdbc.queues.late-commit-recheck-interval", value = "10m")
@Execution(ExecutionMode.SAME_THREAD)
class H2QueueWakeOnLateCommitTest extends AbstractJdbcBroadcastLateCommitTest {
    @Inject
    JdbcTestUtils jdbcTestUtils;

    @BeforeEach
    protected void init() {
        jdbcTestUtils.drop();
        jdbcTestUtils.migrate();
    }
}
