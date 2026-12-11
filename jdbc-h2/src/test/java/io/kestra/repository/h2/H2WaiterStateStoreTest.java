package io.kestra.repository.h2;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.AbstractWaiterStateStoreTest;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.utils.IdUtils;
import io.kestra.jdbc.JooqDSLContextWrapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class H2WaiterStateStoreTest extends AbstractWaiterStateStoreTest {

    @Inject
    private JooqDSLContextWrapper dslContextWrapper;

    @Test
    void shouldKeepSavedWaiterWhenSurroundingTransactionRollsBack() {
        EventWaiter waiter = waiter(IdUtils.create(), 1);

        assertThatThrownBy(() -> dslContextWrapper.transaction(configuration ->
        {
            waiterStateStore.save(waiter);
            throw new IllegalStateException("The surrounding transaction rolls back.");
        })).hasMessageContaining("rolls back");

        assertThat(waiterStateStore.find(waiter.partitionKey())).containsExactly(waiter);
    }

    @Test
    void shouldKeepWaiterDeletedWhenSurroundingTransactionRollsBack() {
        EventWaiter waiter = waiter(IdUtils.create(), 1);
        waiterStateStore.save(waiter);

        assertThatThrownBy(() -> dslContextWrapper.transaction(configuration ->
        {
            waiterStateStore.delete(waiter.taskRunId());
            throw new IllegalStateException("The surrounding transaction rolls back.");
        })).hasMessageContaining("rolls back");

        assertThat(waiterStateStore.find(waiter.partitionKey())).isEmpty();
    }
}
