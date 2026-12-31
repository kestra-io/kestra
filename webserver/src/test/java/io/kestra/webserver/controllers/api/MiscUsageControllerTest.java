package io.kestra.webserver.controllers.api;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.collectors.ExecutionUsage;
import io.kestra.core.models.collectors.FlowUsage;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.namespaces.Namespace;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.log.Log;
import io.kestra.webserver.filter.TestAuthFilter;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest()
@Property(name = "kestra.server-type", value = "WEBSERVER")
class MiscUsageControllerTest {
    private static final String OTHER_TENANT = "other";

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    FlowRepositoryInterface flowRepository;

    @BeforeEach
    void reset() {
        flowRepository.findAllWithSourceForAllTenants().forEach(flowRepository::delete);
    }

    @Test
    void shouldReturnExactlyOneDailyBucketPerRequestedDayWhenDaysIsSet() {
        var oneDay = usages("");
        var thirtyDays = usages("?days=30");

        assertThat(oneDay.executions().getDailyExecutionsCount()).hasSize(1);
        assertThat(thirtyDays.executions().getDailyExecutionsCount()).hasSize(30);
    }

    @Test
    void usagesShouldRejectAWindowOutsideOfTheSupportedRange() {
        assertThatThrownBy(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/usages/all?days=0")))
            .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode()));
        assertThatThrownBy(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/usages/all?days=31")))
            .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode()));
    }

    @Test
    void shouldCountOnlyCurrentTenantFlowsWhenOtherTenantsHaveFlows() {
        flow(MAIN_TENANT, "company.team");
        flow(OTHER_TENANT, "company.team");
        flow(OTHER_TENANT, "foreign.ns");

        var usage = usages("");

        assertThat(usage.flows().getCount()).isEqualTo(1L);
    }

    @Test
    void shouldCountNamespacesLikeTheNamespaceListWhenFlowsAreNested() {
        flow(MAIN_TENANT, "company.team.data");
        flow(MAIN_TENANT, "company.ops");
        flow(MAIN_TENANT, "tutorial");
        flow(OTHER_TENANT, "foreign.ns");

        var usage = usages("");
        PagedResults<Namespace> listed = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/namespaces/search?size=100&filters[namespace][NOT_IN]=tutorial,system"),
            Argument.of(PagedResults.class, Namespace.class)
        );

        assertThat(usage.namespacesTreeCount()).isEqualTo(4L);
        assertThat(usage.namespacesTreeCount()).isEqualTo(listed.getTotal());
    }

    @Test
    void shouldRejectUsagesWhenUnauthenticated() {
        TestAuthFilter.ENABLED = false;
        try {
            assertThatThrownBy(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/usages/all")))
                .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode()));
        } finally {
            TestAuthFilter.ENABLED = true;
        }
    }

    private UsageResponse usages(String query) {
        return client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/usages/all" + query), UsageResponse.class);
    }

    private void flow(String tenantId, String namespace) {
        flowRepository.create(GenericFlow.of(
            Flow.builder()
                .id("flow-" + IdUtils.create())
                .namespace(namespace)
                .tenantId(tenantId)
                .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("Hello").build()))
                .build()
        ));
    }

    private record UsageResponse(FlowUsage flows, ExecutionUsage executions, Long namespacesTreeCount) {
    }
}
