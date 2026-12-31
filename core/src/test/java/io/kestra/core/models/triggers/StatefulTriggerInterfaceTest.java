package io.kestra.core.models.triggers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.triggers.StatefulTriggerInterface.On;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.storages.kv.KVValueAndMetadata;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static io.kestra.core.models.triggers.StatefulTriggerService.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@MicronautTest
class StatefulTriggerInterfaceTest {
    @Inject
    RunContextFactory runContextFactory;

    @Test
    void shouldPersistAndReadState() {
        var flow = Flow.builder()
            .tenantId("main")
            .namespace("io.kestra.unittest")
            .id("test-flow")
            .revision(1)
            .build();

        var runContext = runContextFactory.of(flow, Map.of());

        var key = defaultKey("ns", "test-flow", "trigger-persist");
        var ttl = Optional.of(Duration.ofMinutes(5));
        var state = new HashMap<String, StatefulTriggerService.Entry>();

        var candidate = StatefulTriggerService.Entry.candidate("gs://bucket/file1.csv", "v1", Instant.now());
        var result = computeAndUpdateState(state, candidate, StatefulTriggerInterface.On.CREATE_OR_UPDATE);

        assertThat(result.fire(), is(true));
        assertThat(result.isNew(), is(true));

        writeState(runContext, key, state, ttl);
        var reloaded = readState(runContext, key, ttl);

        assertThat(reloaded, hasKey("gs://bucket/file1.csv"));
        assertThat(reloaded.get("gs://bucket/file1.csv").version(), is("v1"));

        var result2 = computeAndUpdateState(reloaded, candidate, StatefulTriggerInterface.On.CREATE_OR_UPDATE);
        assertThat(result2.fire(), is(false));
    }

    @Test
    void shouldExpireOldEntriesAfterTTL() {
        var flow = Flow.builder()
            .tenantId("main")
            .namespace("io.kestra.unittest")
            .id("test-flow")
            .revision(1)
            .build();

        var runContext = runContextFactory.of(flow, Map.of());

        var key = defaultKey("ns", "test-flow", "trigger-ttl");
        var ttl = Optional.of(Duration.ofMinutes(5));
        var now = Instant.now();

        var state = new HashMap<String, Entry>();
        state.put("gs://bucket/old.csv", new Entry("gs://bucket/old.csv", "v1", now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(2))));
        state.put("gs://bucket/new.csv", new Entry("gs://bucket/new.csv", "v1", now, now));

        writeState(runContext, key, state, ttl);
        var reloaded = readState(runContext, key, ttl);

        assertThat(reloaded, allOf(hasKey("gs://bucket/new.csv"), not(hasKey("gs://bucket/old.csv"))));
    }

    @Test
    void unchangedHitThatKeepsMatchingIsNotExpiredByTheTtl() {
        var runContext = runContext();
        var key = defaultKey("ns", "test-flow", "trigger-ttl-refresh");
        var now = Instant.now();
        var uri = "gs://bucket/still-there.csv";

        // first seen 4 minutes ago and returned unchanged by this poll
        var state = new HashMap<String, Entry>();
        state.put(uri, new Entry(uri, "v1", now.minus(Duration.ofHours(1)), now.minus(Duration.ofMinutes(4))));
        var result = computeAndUpdateState(state, Entry.candidate(uri, "v1", now.minus(Duration.ofHours(1))), On.CREATE);

        assertThat(result.fire(), is(false));
        assertThat(state.get(uri).lastSeenAt(), greaterThanOrEqualTo(now));

        // a 3 minute TTL is shorter than the time since the first sighting, but the hit was just seen again
        var ttl = Optional.of(Duration.ofMinutes(3));
        writeState(runContext, key, state, ttl);
        var reloaded = readState(runContext, key, ttl);

        assertThat(reloaded, hasKey(uri));
        assertThat(computeAndUpdateState(reloaded, Entry.candidate(uri, "v1", now.minus(Duration.ofHours(1))), On.CREATE).fire(), is(false));
    }

    @Test
    void hitThatStoppedMatchingForLongerThanTheTtlFiresAgainWhenItComesBack() {
        var runContext = runContext();
        var key = defaultKey("ns", "test-flow", "trigger-ttl-return");
        var now = Instant.now();
        var uri = "gs://bucket/came-back.csv";
        var ttl = Optional.of(Duration.ofMinutes(5));

        // last returned by a poll 2 hours ago
        var state = new HashMap<String, Entry>();
        state.put(uri, new Entry(uri, "v1", now.minus(Duration.ofHours(3)), now.minus(Duration.ofHours(2))));
        writeState(runContext, key, state, ttl);

        var result = computeAndUpdateState(readState(runContext, key, ttl), Entry.candidate(uri, "v1", now), On.CREATE);

        assertThat(result.fire(), is(true));
        assertThat(result.isNew(), is(true));
    }

    @Test
    void readStateFailsWhenTheKvStoreFails() throws Exception {
        var kv = mock(KVStore.class);
        when(kv.getValue("state-key")).thenThrow(new IOException("connection refused"));

        var e = assertThrows(UncheckedIOException.class, () -> readState(mockedRunContext(kv), "state-key", Optional.empty()));

        assertThat(e.getMessage(), containsString("'state-key'"));
        assertThat(e.getCause().getMessage(), is("connection refused"));
    }

    @Test
    void readStateFailsOnAStateItCannotParse() throws Exception {
        var runContext = runContext();
        var key = defaultKey("ns", "test-flow", "trigger-corrupt");
        runContext.namespaceKv(runContext.flowInfo().namespace())
            .put(key, new KVValueAndMetadata(new KVMetadata("trigger state", (Duration) null), "not json".getBytes(StandardCharsets.UTF_8)));

        var e = assertThrows(UncheckedIOException.class, () -> readState(runContext, key, Optional.empty()));

        assertThat(e.getMessage(), containsString("delete the key to reset the state"));
    }

    @Test
    void readStateFailsWithGuidanceWhenTheStateIsNotStoredAsBytes() throws Exception {
        var runContext = runContext();
        var kvStore = runContext.namespaceKv(runContext.flowInfo().namespace());

        // A String or List written through the KV API or a kv.Set task under the same key is not a byte[], so the
        // cast fails; the read must still fail with the "delete the key" guidance, not a bare ClassCastException.
        for (Object value : java.util.List.of("not bytes", java.util.List.of("a", "b"))) {
            var key = defaultKey("ns", "test-flow", "trigger-" + value.getClass().getSimpleName());
            kvStore.put(key, new KVValueAndMetadata(new KVMetadata("trigger state", (Duration) null), value));

            var e = assertThrows(UncheckedIOException.class, () -> readState(runContext, key, Optional.empty()));

            assertThat(e.getMessage(), containsString("'" + key + "'"));
            assertThat(e.getMessage(), containsString("delete the key to reset the state"));
        }
    }

    @Test
    void readStateIsEmptyWhenTheStoredStateExpired() throws Exception {
        var kv = mock(KVStore.class);
        when(kv.getValue("state-key")).thenThrow(new ResourceExpiredException("expired"));

        assertThat(readState(mockedRunContext(kv), "state-key", Optional.empty()), anEmptyMap());
    }

    @Test
    void writeStateLogsAnErrorWithoutFailingWhenTheKvStoreFails() throws Exception {
        var kv = mock(KVStore.class);
        doThrow(new IOException("connection refused")).when(kv).put(eq("state-key"), any(KVValueAndMetadata.class));
        var runContext = mockedRunContext(kv);
        var state = new HashMap<String, Entry>();
        state.put("gs://bucket/file1.csv", new Entry("gs://bucket/file1.csv", "v1", Instant.now(), Instant.now()));

        writeState(runContext, "state-key", state, Optional.empty());

        verify(runContext.logger()).error(contains("may fire again"), eq("state-key"), any(IOException.class));
    }

    private RunContext runContext() {
        var flow = Flow.builder()
            .tenantId("main")
            .namespace("io.kestra.unittest")
            .id("test-flow")
            .revision(1)
            .build();
        return runContextFactory.of(flow, Map.of());
    }

    private static RunContext mockedRunContext(KVStore kv) {
        var runContext = mock(RunContext.class);
        when(runContext.flowInfo()).thenReturn(new RunContext.FlowInfo("main", "io.kestra.unittest", "test-flow", 1));
        when(runContext.namespaceKv("io.kestra.unittest")).thenReturn(kv);
        when(runContext.logger()).thenReturn(mock(Logger.class));
        return runContext;
    }
}
