package io.kestra.scheduler.events;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.vnodes.VNodes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CachedWaiterStateStoreTest {

    private static final int VNODES = 4;

    private final WaiterStateStore delegate = mock(WaiterStateStore.class);
    private final CachedWaiterStateStore store = new CachedWaiterStateStore(
        delegate,
        new SchedulerConfiguration(VNODES, Duration.ofSeconds(5), 100, Duration.ofMinutes(5))
    );

    @Test
    void shouldNotHitDelegateWhenFinding() {
        EventWaiter waiter = waiter("order-1");
        store.init(Set.of(waiter.vNode()));
        store.save(waiter);

        List<EventWaiter> found = store.find("order-1");

        assertThat(found).containsExactly(waiter);
        verify(delegate).save(waiter);
        verify(delegate, never()).find(any());
    }

    @Test
    void shouldLoadAssignedVNodesWhenInit() {
        EventWaiter waiter = waiter("order-1");
        when(delegate.findAllForVNodes(Set.of(waiter.vNode()))).thenReturn(List.of(waiter));

        store.init(Set.of(waiter.vNode()));

        assertThat(store.find("order-1")).containsExactly(waiter);
    }

    @Test
    void shouldListCachedWaitersWithoutReadingDelegateWhenVNodesAssigned() {
        EventWaiter waiter = waiter("order-1");
        store.init(Set.of(waiter.vNode()));
        store.save(waiter);
        clearInvocations(delegate);

        assertThat(store.findAllForVNodes(Set.of(waiter.vNode()))).containsExactly(waiter);
        verify(delegate, never()).findAllForVNodes(any());
    }

    @Test
    void shouldEvictRevokedVNodesWhenInit() {
        EventWaiter waiter = waiter("order-1");
        int otherVNode = (waiter.vNode() + 1) % VNODES;
        when(delegate.findAllForVNodes(Set.of(waiter.vNode()))).thenReturn(List.of(waiter));
        store.init(Set.of(waiter.vNode()));

        store.init(Set.of(otherVNode));

        assertThat(store.find("order-1")).isEmpty();
    }

    @Test
    void shouldRemoveWaiterFromCacheWhenDeleted() {
        EventWaiter waiter = waiter("order-1");
        store.init(Set.of(waiter.vNode()));
        store.save(waiter);

        store.delete(waiter.taskRunId());

        assertThat(store.find("order-1")).isEmpty();
        verify(delegate).delete(waiter.taskRunId());
    }

    @Test
    void shouldReturnNothingWhenVNodeWasNeverInitialized() {
        EventWaiter waiter = waiter("order-1");
        when(delegate.find("order-1")).thenReturn(List.of(waiter));
        store.save(waiter);

        assertThat(store.find("order-1")).isEmpty();
        verify(delegate, never()).find(any());
    }

    @Test
    void shouldMoveWaiterWhenSavedAgainWithAnotherPartitionKey() {
        EventWaiter waiter = waiter("order-1");
        EventWaiter moved = new EventWaiter(
            waiter.tenantId(), waiter.namespace(), waiter.flowId(), waiter.executionId(), waiter.taskRunId(),
            "order-2", waiter.types(), waiter.failOn(), waiter.externalTenants(), VNodes.computeVNode(VNODES, "order-2")
        );
        store.init(Set.of(waiter.vNode(), moved.vNode()));
        store.save(waiter);

        store.save(moved);

        assertThat(store.find("order-1")).isEmpty();
        assertThat(store.find("order-2")).containsExactly(moved);
    }

    @Test
    void shouldCacheWaiterSavedWhileInitIsLoading() throws Exception {
        EventWaiter waiter = waiter("order-1");
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(delegate.findAllForVNodes(Set.of(waiter.vNode()))).thenAnswer(invocation ->
        {
            loading.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        Thread init = new Thread(() -> store.init(Set.of(waiter.vNode())));
        init.start();
        assertThat(loading.await(30, TimeUnit.SECONDS)).isTrue();

        Thread save = new Thread(() -> store.save(waiter));
        save.start();
        Awaitility.await().atMost(Duration.ofSeconds(30))
            .until(() -> save.getState() == Thread.State.WAITING || save.getState() == Thread.State.TERMINATED);
        release.countDown();
        init.join(30_000);
        save.join(30_000);

        assertThat(store.find("order-1")).containsExactly(waiter);
    }

    private static EventWaiter waiter(String partitionKey) {
        return new EventWaiter(
            "main",
            "io.kestra.tests",
            "flow",
            IdUtils.create(),
            IdUtils.create(),
            partitionKey,
            List.of("order.paid"),
            List.of(),
            List.of(),
            VNodes.computeVNode(VNODES, partitionKey)
        );
    }
}
