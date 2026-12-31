package io.kestra.core.models.triggers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.type.TypeReference;

import io.kestra.core.exceptions.ResourceExpiredException;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVValue;
import io.kestra.core.storages.kv.KVValueAndMetadata;

public class StatefulTriggerService {
    public record Entry(String uri, String version, Instant modifiedAt, Instant lastSeenAt) {
        public static Entry candidate(String uri, String version, Instant modifiedAt) {
            return new Entry(uri, version, modifiedAt, null);
        }
    }

    public record StateUpdate(boolean fire, boolean isNew) {
    }

    /**
     * Reads the trigger state stored under {@code key}, without the entries not seen for longer than {@code ttl}.
     *
     * @throws UncheckedIOException if the state can't be read or parsed: the evaluation must fail and be retried, as an empty
     *         state would make every hit fire again
     */
    public static Map<String, Entry> readState(RunContext runContext, String key, Optional<Duration> ttl) {
        Optional<KVValue> kv;
        try {
            kv = runContext.namespaceKv(runContext.flowInfo().namespace()).getValue(key);
        } catch (ResourceExpiredException e) {
            // the whole state expired (it is written with the same TTL), so every entry is past it anyway
            return new HashMap<>();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the trigger state from KV key '" + key + "'", e);
        }
        if (kv.isEmpty()) {
            return new HashMap<>();
        }

        List<Entry> entries;
        try {
            // A trigger state is always written as byte[], but the same key could hold a String or List written
            // through the KV API or a kv.Set task, in which case the cast throws a ClassCastException.
            entries = JacksonMapper.ofJson().readValue((byte[]) kv.get().value(), new TypeReference<List<Entry>>() {
            });
        } catch (IOException | ClassCastException e) {
            IOException cause = e instanceof IOException io ? io : new IOException(e);
            throw new UncheckedIOException(
                "Failed to parse the trigger state in KV key '" + key + "'; delete the key to reset the state, every current hit will then fire again", cause
            );
        }

        var now = Instant.now();
        var cutoff = ttl.map(now::minus).orElse(Instant.MIN);

        return entries.stream()
            .filter(e -> Optional.ofNullable(e.lastSeenAt()).orElse(now).isAfter(cutoff))
            .collect(Collectors.toMap(Entry::uri, e -> e));
    }

    /**
     * Stores the trigger state under {@code key}.
     * <p>
     * A failure is logged and not thrown: callers write the state after acting on the hits (moving or deleting files, for
     * instance), so failing the evaluation there would lose the executions of hits already acted on. The hits fire again on the
     * next poll instead.
     */
    public static void writeState(RunContext runContext, String key, Map<String, Entry> state, Optional<Duration> ttl) {
        try {
            var bytes = JacksonMapper.ofJson().writeValueAsBytes(state.values());
            var meta = new KVMetadata("trigger state", ttl.orElse(null));

            runContext.namespaceKv(runContext.flowInfo().namespace()).put(key, new KVValueAndMetadata(meta, bytes));
        } catch (Exception e) {
            runContext.logger().error("Failed to write the trigger state to KV key '{}'; the hits of this evaluation may fire again on the next one", key, e);
        }
    }

    public static StateUpdate computeAndUpdateState(Map<String, Entry> state, Entry candidate, StatefulTriggerInterface.On on) {
        var prev = state.get(candidate.uri());
        var isNew = prev == null;
        var fire = shouldFire(prev, candidate.version(), on);

        // Every hit returned by the poll is refreshed, so the TTL only expires entries that stopped matching
        var newEntry = new Entry(candidate.uri(), candidate.version(), candidate.modifiedAt(), Instant.now());

        state.put(candidate.uri(), newEntry);

        return new StatefulTriggerService.StateUpdate(fire, isNew);
    }

    public static boolean shouldFire(Entry prev, String version, StatefulTriggerInterface.On on) {
        if (prev == null) {
            return on == StatefulTriggerInterface.On.CREATE || on == StatefulTriggerInterface.On.CREATE_OR_UPDATE;
        }
        if (!Objects.equals(prev.version(), version)) {
            return on == StatefulTriggerInterface.On.UPDATE || on == StatefulTriggerInterface.On.CREATE_OR_UPDATE;
        }
        return false;
    }

    public static String defaultKey(String ns, String flowId, String triggerId) {
        return String.join("_", ns, flowId, triggerId);
    }
}
