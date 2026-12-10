package io.kestra.repository.h2;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.repositories.AbstractLogDataStoreTest;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class H2LogDataStoreTest extends AbstractLogDataStoreTest {
    @Inject
    @Named("logs")
    H2Repository<LogEntry> logs;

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
