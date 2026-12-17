package io.kestra.repository.h2;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.models.AccessScope;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.repositories.log.LogDataStoreAccessControl;
import io.kestra.core.utils.IdUtils;

import io.micronaut.data.model.Pageable;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@MicronautTest(transactional = false, environments = "log-audit-fixture")
class H2LogDataStoreAuditTest {

    @Inject
    LogDataStoreInterface logDataStore;

    @Inject
    LogDataStoreAccessControl accessControl;

    @MockBean(LogDataStoreAccessControl.class)
    LogDataStoreAccessControl recordingAccessControl() {
        LogDataStoreAccessControl recording = mock(LogDataStoreAccessControl.class);
        when(recording.namespaceScope()).thenReturn(AccessScope.global());
        return recording;
    }

    @Test
    void shouldNotifyAccessControlWhenDeletingByFilters() {
        // Given
        String tenant = IdUtils.create();
        logDataStore.save(log(tenant, "audit-filters-exec"));
        List<QueryFilter> filters = List.of(executionIdEquals("audit-filters-exec"));

        // When
        logDataStore.deleteByFiltersAndCount(tenant, filters);

        // Then
        verify(accessControl).onDeleteByFilters(tenant, filters);
    }

    @Test
    void shouldNotifyAccessControlWhenDeletingByKeys() {
        // Given
        String tenant = IdUtils.create();
        logDataStore.save(log(tenant, "audit-keys-exec"));
        List<String> keys = logDataStore.findWithKeys(Pageable.UNPAGED, tenant, List.of(executionIdEquals("audit-keys-exec")))
            .getContent().stream().map(LogDataStoreInterface.KeyedLog::key).toList();

        // When
        logDataStore.deleteByIds(tenant, keys);

        // Then
        verify(accessControl).onDeleteByIds(tenant, keys);
    }

    private static QueryFilter executionIdEquals(String executionId) {
        return QueryFilter.builder().field(QueryFilter.Field.EXECUTION_ID).operation(QueryFilter.Op.EQUALS).value(executionId).build();
    }

    private static LogEntry log(String tenant, String executionId) {
        return LogEntry.builder()
            .tenantId(tenant)
            .namespace("io.kestra.unittest")
            .flowId("flowId")
            .executionId(executionId)
            .level(Level.INFO)
            .timestamp(Instant.now())
            .message("audited")
            .build();
    }
}
