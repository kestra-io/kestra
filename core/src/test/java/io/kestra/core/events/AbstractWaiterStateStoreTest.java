package io.kestra.core.events;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.kestra.core.utils.IdUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(transactional = false)
public abstract class AbstractWaiterStateStoreTest {

    @Inject
    protected WaiterStateStore waiterStateStore;

    @Test
    void shouldBeIdempotentWhenSavedTwice() {
        EventWaiter waiter = waiter(IdUtils.create(), 1);

        waiterStateStore.save(waiter);
        waiterStateStore.save(waiter);

        assertThat(waiterStateStore.find(waiter.partitionKey())).containsExactly(waiter);
    }

    @Test
    void shouldFindByPartitionKey() {
        String partitionKey = IdUtils.create();
        EventWaiter first = waiter(partitionKey, 1);
        EventWaiter second = waiter(partitionKey, 1);
        waiterStateStore.save(first);
        waiterStateStore.save(second);
        waiterStateStore.save(waiter(IdUtils.create(), 1));

        List<EventWaiter> found = waiterStateStore.find(partitionKey);

        assertThat(found).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void shouldFindAllForVNodes() {
        EventWaiter onThree = waiter(IdUtils.create(), 3);
        EventWaiter onFive = waiter(IdUtils.create(), 5);
        EventWaiter onSeven = waiter(IdUtils.create(), 7);
        List.of(onThree, onFive, onSeven).forEach(waiterStateStore::save);

        List<EventWaiter> found = waiterStateStore.findAllForVNodes(Set.of(3, 5));

        assertThat(found).contains(onThree, onFive).doesNotContain(onSeven);
    }

    @Test
    void shouldDelete() {
        EventWaiter waiter = waiter(IdUtils.create(), 1);
        waiterStateStore.save(waiter);

        waiterStateStore.delete(waiter.taskRunId());

        assertThat(waiterStateStore.find(waiter.partitionKey())).isEmpty();
        assertThat(waiterStateStore.findAllForVNodes(Set.of(1))).doesNotContain(waiter);
    }

    protected static EventWaiter waiter(String partitionKey, int vNode) {
        return new EventWaiter(
            "main",
            "io.kestra.tests",
            "flow",
            IdUtils.create(),
            IdUtils.create(),
            partitionKey,
            List.of("order.paid"),
            List.of("order.failed"),
            List.of("partner_*"),
            vNode
        );
    }
}
