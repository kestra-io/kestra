package io.kestra.core.repositories;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
public abstract class AbstractSpanRepositoryTest {
    @Inject
    protected SpanRepositoryInterface spanRepository;

    @Test
    void shouldUpsertWhenSpanIsSavedTwice() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String executionId = IdUtils.create();
        SpanEntry span = span(tenant, executionId, UUID.randomUUID().toString().replace("-", "").substring(0, 16), Instant.now());

        // When
        saveBatch(List.of(span));
        saveBatch(List.of(span.toBuilder().name("renamed").build()));

        // Then
        List<SpanEntry> found = spanRepository.findByExecutionId(tenant, executionId, Pageable.from(1, 10));
        assertThat(found).singleElement().satisfies(entry -> {
            assertThat(entry.getName()).isEqualTo("renamed");
            assertThat(entry.getAttributes()).containsEntry("key", "value");
        });
    }

    @Test
    void shouldReturnTheWholeTraceOfTheTenantButNeverOtherTenantsWhenFindingByExecution() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String executionId = IdUtils.create();
        Instant now = Instant.now();

        SpanEntry task = span(tenant, executionId, "0000000000000001", now).toBuilder().traceId(traceId).build();
        SpanEntry withoutExecution = span(tenant, null, "0000000000000002", now.plusMillis(10)).toBuilder().traceId(traceId).build();
        SpanEntry other = span(otherTenant, IdUtils.create(), "0000000000000003", now.plusMillis(20)).toBuilder().traceId(traceId).build();
        SpanEntry unrelated = span(tenant, IdUtils.create(), "0000000000000004", now.plusMillis(30));
        saveBatch(List.of(withoutExecution, other, task, unrelated));

        // When
        List<SpanEntry> found = spanRepository.findByExecutionId(tenant, executionId, Pageable.from(1, 10));

        // Then
        assertThat(found).extracting(SpanEntry::getSpanId).containsExactly("0000000000000001", "0000000000000002");
        assertThat(spanRepository.findByExecutionId(otherTenant, executionId, Pageable.from(1, 10))).isEmpty();
    }

    @Test
    void shouldDropSpansWithoutTenantAndStoreTheOthersWhenSavingBatch() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String executionId = IdUtils.create();
        SpanEntry withTenant = span(tenant, executionId, "0000000000000001", Instant.now());
        SpanEntry withoutTenant = span(null, executionId, "0000000000000002", Instant.now());

        // When
        int saved = spanRepository.saveBatch(List.of(withoutTenant, withTenant));
        refresh();

        // Then
        assertThat(saved).isEqualTo(1);
        assertThat(spanRepository.findByExecutionId(tenant, executionId, Pageable.from(1, 10))).extracting(SpanEntry::getSpanId).containsExactly("0000000000000001");
    }

    @Test
    void shouldReturnTheSpansOfTheTraceOrderedByStartDateButNeverOtherTenantsWhenFindingByTraceId() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String traceId = UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        saveBatch(List.of(
            span(tenant, IdUtils.create(), "0000000000000002", now.plusMillis(10)).toBuilder().traceId(traceId).build(),
            span(tenant, IdUtils.create(), "0000000000000001", now).toBuilder().traceId(traceId).build(),
            span(otherTenant, IdUtils.create(), "0000000000000003", now.plusMillis(20)).toBuilder().traceId(traceId).build(),
            span(tenant, IdUtils.create(), "0000000000000004", now.plusMillis(30))
        ));

        // When
        List<SpanEntry> found = spanRepository.findByTraceId(tenant, traceId, Pageable.from(1, 10));

        // Then
        assertThat(found).extracting(SpanEntry::getSpanId).containsExactly("0000000000000001", "0000000000000002");
    }

    @Test
    void shouldSearchSpansOfTheTenantMostRecentFirstWhenFiltering() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String executionId = IdUtils.create();
        String traceId = UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        saveBatch(List.of(
            span(tenant, executionId, "0000000000000001", now).toBuilder().traceId(traceId).namespace("company.team").flowId("flow-a").build(),
            span(tenant, IdUtils.create(), "0000000000000002", now.plusSeconds(10)).toBuilder().namespace("company.team").flowId("flow-b").build(),
            span(tenant, IdUtils.create(), "0000000000000003", now.plusSeconds(20)).toBuilder().namespace("other.team").flowId("flow-a").build(),
            span(otherTenant, IdUtils.create(), "0000000000000004", now.plusSeconds(30)).toBuilder().namespace("company.team").build()
        ));

        // When, Then
        assertThat(spanRepository.find(tenant, Pageable.from(1, 10), null)).extracting(SpanEntry::getSpanId)
            .containsExactly("0000000000000003", "0000000000000002", "0000000000000001");
        assertThat(search(tenant, filter(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "company.team"))).containsExactly("0000000000000002", "0000000000000001");
        assertThat(search(tenant, filter(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "flow-a"))).containsExactly("0000000000000003", "0000000000000001");
        assertThat(search(tenant, filter(QueryFilter.Field.EXECUTION_ID, QueryFilter.Op.EQUALS, executionId))).containsExactly("0000000000000001");
        assertThat(search(tenant, filter(QueryFilter.Field.TRACE_ID, QueryFilter.Op.EQUALS, traceId))).containsExactly("0000000000000001");
        assertThat(search(tenant, filter(QueryFilter.Field.START_DATE, QueryFilter.Op.GREATER_THAN, now.plusSeconds(5).toString()))).containsExactly("0000000000000003", "0000000000000002");
        assertThat(search(tenant,
            filter(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "company.team"),
            filter(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "flow-a")
        )).containsExactly("0000000000000001");
    }

    @Test
    void shouldSupportInOrAndExplicitSortWhenSearching() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Instant now = Instant.now();
        saveBatch(List.of(
            span(tenant, IdUtils.create(), "0000000000000001", now).toBuilder().namespace("company.team").flowId("flow-a").build(),
            span(tenant, IdUtils.create(), "0000000000000002", now.plusSeconds(10)).toBuilder().namespace("other.team").flowId("flow-b").build(),
            span(tenant, IdUtils.create(), "0000000000000003", now.plusSeconds(20)).toBuilder().namespace("third.team").flowId("flow-c").build()
        ));

        // When, Then
        assertThat(search(tenant, filter(QueryFilter.Field.NAMESPACE, QueryFilter.Op.IN, List.of("company.team", "third.team")))).containsExactly("0000000000000003", "0000000000000001");
        QueryFilter either = QueryFilter.builder()
            .logical(QueryFilter.Logical.OR)
            .children(List.of(filter(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "flow-a"), filter(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "flow-b")))
            .build();
        assertThat(search(tenant, either)).containsExactly("0000000000000002", "0000000000000001");
        assertThat(spanRepository.find(tenant, Pageable.from(1, 10, Sort.of(Sort.Order.asc("startDate"))), null)).extracting(SpanEntry::getSpanId)
            .containsExactly("0000000000000001", "0000000000000002", "0000000000000003");
    }

    @Test
    void shouldRejectFilterOnUnsupportedFieldWhenSearching() {
        assertThatThrownBy(() -> spanRepository.find("tenant", Pageable.from(1, 10), List.of(filter(QueryFilter.Field.STATE, QueryFilter.Op.EQUALS, "SUCCESS"))))
            .isInstanceOf(InvalidQueryFiltersException.class);
    }

    @Test
    void shouldPurgeOnlySpansOfTheExecutionWhenPurgingExecution() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String executionId = IdUtils.create();
        String otherExecutionId = IdUtils.create();
        saveBatch(List.of(
            span(tenant, executionId, "0000000000000001", Instant.now()),
            span(tenant, otherExecutionId, "0000000000000002", Instant.now())
        ));

        // When
        Integer purged = spanRepository.purge(Execution.builder().id(executionId).tenantId(tenant).build());

        // Then
        assertThat(purged).isEqualTo(1);
        assertThat(spanRepository.findByExecutionId(tenant, executionId, Pageable.from(1, 10))).isEmpty();
        assertThat(spanRepository.findByExecutionId(tenant, otherExecutionId, Pageable.from(1, 10))).hasSize(1);
    }

    @Test
    void shouldPurgeOnlySpansOfTheTenantOfEachExecutionWhenPurgingExecutions() {
        // Given, two tenants sharing an execution id
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String shared = IdUtils.create();
        String other = IdUtils.create();
        saveBatch(List.of(
            span(tenant, shared, "0000000000000001", Instant.now()),
            span(otherTenant, shared, "0000000000000002", Instant.now()),
            span(tenant, other, "0000000000000003", Instant.now()),
            span(otherTenant, other, "0000000000000004", Instant.now())
        ));

        // When
        Integer purged = spanRepository.purge(List.of(
            Execution.builder().id(shared).tenantId(tenant).build(),
            Execution.builder().id(other).tenantId(otherTenant).build()
        ));

        // Then
        assertThat(purged).isEqualTo(2);
        assertThat(spanRepository.findByExecutionId(tenant, shared, Pageable.from(1, 10))).isEmpty();
        assertThat(spanRepository.findByExecutionId(otherTenant, other, Pageable.from(1, 10))).isEmpty();
        assertThat(spanRepository.findByExecutionId(otherTenant, shared, Pageable.from(1, 10))).hasSize(1);
        assertThat(spanRepository.findByExecutionId(tenant, other, Pageable.from(1, 10))).hasSize(1);
    }

    @Test
    void shouldPurgeOnlySpansOfTheTenantInTheDateRangeWhenPurgingByDate() {
        // Given
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String oldExecutionId = IdUtils.create();
        String recentExecutionId = IdUtils.create();
        String otherTenantExecutionId = IdUtils.create();
        Instant old = Instant.now().minus(400, ChronoUnit.DAYS);
        ZonedDateTime from = ZonedDateTime.now().minusDays(401);
        ZonedDateTime to = ZonedDateTime.now().minusDays(399);
        saveBatch(List.of(
            span(tenant, oldExecutionId, "0000000000000001", old),
            span(tenant, recentExecutionId, "0000000000000002", Instant.now()),
            span(otherTenant, otherTenantExecutionId, "0000000000000003", old)
        ));

        // When
        int purged = spanRepository.purge(tenant, null, null, null, from, to, null);

        // Then
        assertThat(purged).isEqualTo(1);
        assertThat(spanRepository.findByExecutionId(tenant, oldExecutionId, Pageable.from(1, 10))).isEmpty();
        assertThat(spanRepository.findByExecutionId(tenant, recentExecutionId, Pageable.from(1, 10))).hasSize(1);
        assertThat(spanRepository.findByExecutionId(otherTenant, otherTenantExecutionId, Pageable.from(1, 10))).hasSize(1);
    }

    private List<String> search(String tenant, QueryFilter... filters) {
        return spanRepository.find(tenant, Pageable.from(1, 10), List.of(filters)).stream().map(SpanEntry::getSpanId).toList();
    }

    private static QueryFilter filter(QueryFilter.Field field, QueryFilter.Op operation, Object value) {
        return QueryFilter.builder().field(field).operation(operation).value(value).build();
    }

    protected void saveBatch(List<SpanEntry> spans) {
        spanRepository.saveBatch(spans);
        refresh();
    }

    // Overridden by backends that are not read-your-writes, like Elasticsearch.
    protected void refresh() {
    }

    private static SpanEntry span(String tenant, String executionId, String spanId, Instant start) {
        return SpanEntry.builder()
            .tenantId(tenant)
            .namespace("io.kestra.tests")
            .flowId("flow")
            .executionId(executionId)
            .traceId(UUID.randomUUID().toString().replace("-", ""))
            .spanId(spanId)
            .name("span " + spanId)
            .kind("INTERNAL")
            .startDate(start)
            .endDate(start.plusMillis(5))
            .statusCode("OK")
            .attributes(Map.of("key", "value"))
            .build();
    }
}
