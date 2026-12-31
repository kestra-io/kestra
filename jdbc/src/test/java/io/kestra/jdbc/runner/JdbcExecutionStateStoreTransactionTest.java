package io.kestra.jdbc.runner;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.utils.IdUtils;
import io.kestra.executor.ExecutionStateStore;
import io.kestra.executor.ExecutorContext;
import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.plugin.core.log.Log;
import io.kestra.queue.jdbc.client.JdbcQueueClient;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

@KestraTest
abstract public class JdbcExecutionStateStoreTransactionTest {
    @Inject
    protected ExecutionStateStore executionStateStore;

    @Inject
    protected JdbcQueueClient jdbcQueueClient;

    @Inject
    protected QueueJdbcDataSourceProvider queueJdbcDataSourceProvider;

    @Test
    public void shouldRollBackLockedExecutionWhenTheTransactionFails() {
        // Given
        Execution execution = createExecution();

        // When
        assertThatThrownBy(() -> executionStateStore.inTransaction(() ->
        {
            executionStateStore.lock(execution.getId(), e -> new ExecutorContext(e.withState(State.Type.SUCCESS)));
            throw new IllegalStateException("crash");
        })).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(executionStateStore.findByIdWithoutAcl(execution.getId()).getState().getCurrent()).isEqualTo(State.Type.CREATED);
    }

    @Test
    public void shouldRollBackQueueEmitWithTheLockedExecutionWhenTheTransactionFails() {
        // Given
        Execution execution = createExecution();
        String queue = IdUtils.create();
        assumeQueueSharesTheMainDatabase();

        // When
        assertThatThrownBy(() -> executionStateStore.inTransaction(() ->
        {
            executionStateStore.lock(execution.getId(), e -> new ExecutorContext(e.withState(State.Type.SUCCESS)));
            publish(queue);
            throw new IllegalStateException("crash");
        })).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(jdbcQueueClient.queueLag(queue, null)).isZero();
        assertThat(executionStateStore.findByIdWithoutAcl(execution.getId()).getState().getCurrent()).isEqualTo(State.Type.CREATED);
    }

    @Test
    public void shouldCommitLockedExecutionAndQueueEmitTogetherWhenTheTransactionSucceeds() {
        // Given
        Execution execution = createExecution();
        String queue = IdUtils.create();
        assumeQueueSharesTheMainDatabase();
        AtomicBoolean ran = new AtomicBoolean();

        // When
        executionStateStore.inTransaction(() ->
        {
            executionStateStore.lock(execution.getId(), e -> new ExecutorContext(e.withState(State.Type.SUCCESS)));
            publish(queue);
            ran.set(true);
        });

        // Then
        assertThat(ran).isTrue();
        assertThat(jdbcQueueClient.queueLag(queue, null)).isEqualTo(1);
        assertThat(executionStateStore.findByIdWithoutAcl(execution.getId()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    private Execution createExecution() {
        Flow flow = Flow.builder()
            .namespace("io.kestra.unittest")
            .id(IdUtils.create())
            .revision(1)
            .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("test").build()))
            .build();
        return executionStateStore.create(Execution.newExecution(flow, Collections.emptyList()));
    }

    private void publish(String queue) {
        try {
            jdbcQueueClient.publish(queue, null, "key", "{}");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void assumeQueueSharesTheMainDatabase() {
        assumeFalse(queueJdbcDataSourceProvider.isDedicated());
    }
}
