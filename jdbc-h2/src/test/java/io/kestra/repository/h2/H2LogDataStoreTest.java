package io.kestra.repository.h2;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.serializers.JacksonMapper;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.repositories.AbstractLogDataStoreTest;
import io.kestra.core.repositories.LogDataStoreInterface.KeyedLog;
import io.kestra.core.utils.IdUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class H2LogDataStoreTest extends AbstractLogDataStoreTest {
    @Inject
    @Named("logs")
    private H2Repository<LogEntry> logs;

    @Test
    void shouldReturnEveryLogOnceWhenKeysetPagesSplitAMillisecond() {
        // H2 keeps the timestamp column to the millisecond, while the worker timestamps logs a microsecond apart
        String tenant = IdUtils.create();
        Instant at = Instant.parse("2024-06-01T10:00:00.123Z");
        logDataStore.saveBatch(
            Stream.iterate(0, i -> i + 1).limit(7)
                .map(i -> log(Level.INFO, "exec-micro").tenantId(tenant).timestamp(at.plusNanos(i * 1_000L)).message("m" + i).build())
                .toList()
        );

        List<KeyedLog> all = new ArrayList<>();
        Instant afterTs = at.minusMillis(1);
        String afterKey = null;
        while (true) {
            List<KeyedLog> page = logDataStore.findAfterWithoutAcl(tenant, List.of(), afterTs, afterKey, 2);
            all.addAll(page);
            if (page.size() < 2) {
                break;
            }
            afterTs = page.getLast().log().getTimestamp();
            afterKey = page.getLast().key();
        }

        assertThat(all).extracting(keyed -> keyed.log().getMessage()).containsExactlyInAnyOrder("m0", "m1", "m2", "m3", "m4", "m5", "m6");
    }

    @Test
    void shouldFailFindAsyncWhenALogCannotBeRead() throws Exception {
        String tenant = IdUtils.create();
        String value = JacksonMapper.ofJson().writeValueAsString(Map.of(
            "tenantId", tenant,
            "namespace", "io.kestra.unittest",
            "flowId", "unreadable",
            "executionId", "exec-unreadable",
            "level", "INFO",
            "timestamp", Instant.parse("2024-06-01T10:00:00.123456Z").toString(),
            "progress", Map.of("not", "a string")
        ));
        logs.getDslContextWrapper().transaction(configuration -> DSL.using(configuration)
            .insertInto(logs.getTable())
            .set(DSL.field(DSL.quotedName("key")), IdUtils.create())
            .set(DSL.field(DSL.quotedName("value")), value)
            .execute());

        assertThatThrownBy(() -> logDataStore.findAsync(tenant, List.of()).collectList().block())
            .hasStackTraceContaining("progress");
    }
}
