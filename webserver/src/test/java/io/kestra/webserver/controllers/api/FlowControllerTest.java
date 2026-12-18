package io.kestra.webserver.controllers.api;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.hamcrest.Matchers;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import com.google.common.collect.ImmutableList;

import io.kestra.core.Helpers;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.Label;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.hierarchies.FlowGraph;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.topologies.FlowNode;
import io.kestra.core.models.topologies.FlowRelation;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.topologies.FlowTopologyGraph;
import io.kestra.core.models.validations.ValidateConstraintViolation;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.core.repositories.FlowTopologyRepositoryInterface;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.repositories.LocalFlowRepositoryLoader;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.jdbc.repository.AbstractJdbcFlowRepository;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.flow.Sequential;
import io.kestra.webserver.controllers.domain.IdWithNamespace;
import io.kestra.webserver.errors.ProblemError;
import io.kestra.webserver.models.flows.SourceSearchReplaceApplyRequest;
import io.kestra.webserver.models.flows.SourceSearchReplaceApplyResponse;
import io.kestra.webserver.models.flows.SourceSearchReplaceLineRequest;
import io.kestra.webserver.models.flows.SourceSearchReplacePreviewRequest;
import io.kestra.webserver.models.flows.SourceSearchReplacePreviewResponse;
import io.kestra.webserver.models.flows.SourceSearchResult;
import io.kestra.webserver.responses.BulkResponse;
import io.kestra.webserver.responses.PagedResults;
import io.kestra.webserver.errors.ProblemTypes;

import io.micronaut.core.type.Argument;
import io.micronaut.http.*;
import io.micronaut.http.client.annotation.Client;
import io.kestra.core.junit.assertions.Problems;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static io.micronaut.http.HttpRequest.*;
import static io.micronaut.http.HttpStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.junit.jupiter.api.Assertions.*;

@KestraTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FlowControllerTest {
    private static final String TEST_NAMESPACE = "io.kestra.unittest";

    public static final String FLOW_PATH = "/api/v1/main/flows";

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    AbstractJdbcFlowRepository jdbcFlowRepository;

    @Inject
    private JdbcTestUtils jdbcTestUtils;

    @Inject
    protected LocalFlowRepositoryLoader repositoryLoader;

    @Inject
    private FlowTopologyRepositoryInterface flowTopologyRepository;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    @Inject
    private JooqDSLContextWrapper dslContextWrapper;

    private List<String> loadedFlowKeys;

    @BeforeAll
    void loadFlows() throws IOException, URISyntaxException {
        Helpers.loadExternalPluginsFromClasspath();

        jdbcTestUtils.drop();
        loadedFlowKeys = TestsUtils.loads(MAIN_TENANT, repositoryLoader).stream().map(FlowWithSource::uid).toList();
    }

    // Saving or deleting a flow only inserts a revision, so removing the rows added since the load restores it, as long as no test deletes revisions of a loaded flow.
    @BeforeEach
    void restoreLoadedFlows() {
        dslContextWrapper.transaction(configuration ->
        {
            DSLContext context = DSL.using(configuration);
            context.deleteFrom(DSL.table("flows")).where(DSL.field(DSL.quotedName("key")).notIn(loadedFlowKeys)).execute();
            context.deleteFrom(DSL.table("flow_topologies")).execute();
        });
    }

    @Test
    void id() {
        String result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/full"), String.class);
        Flow flow = YamlParser.parse(result, Flow.class);
        assertThat(flow.getId()).isEqualTo("full");
        assertThat(flow.getTasks().size()).isEqualTo(5);
    }

    @Test
    void idNoSource() {
        Map<String, Object> map = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/full"), Argument.mapOf(String.class, Object.class));
        assertThat(map.get("source")).isNull();

        FlowWithSource result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/full?source=true"), FlowWithSource.class);
        assertThat(result.getSource()).contains("#triggers:");
    }

    @Test
    void task() {
        Task result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/loop-object/tasks/not-json"), Task.class);

        assertThat(result.getId()).isEqualTo("not-json");
        assertThat(result.getType()).isEqualTo("io.kestra.plugin.core.debug.Return");
    }

    @Test
    void taskNotFound() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/full/tasks/notFound"));
        });

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void graph() {
        FlowGraph result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/all-flowable/graph"), FlowGraph.class);

        assertThat(result.getNodes().size()).isEqualTo(38);
        assertThat(result.getEdges().size()).isEqualTo(42);
        assertThat(result.getClusters().size()).isEqualTo(7);
        assertThat(
            result.getClusters().stream().map(FlowGraph.Cluster::getCluster).toList(), Matchers.everyItem(
                Matchers.hasProperty("uid", Matchers.not(Matchers.startsWith("cluster_cluster_")))
            )
        );
    }

    @Test
    void graph_FlowNotFound() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(GET("/api/v1/main/flows/io.kestra.tests/unknown-flow/graph"))
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Unable to find flow main_io.kestra.tests_unknown-flow");
    }

    @Test
    void graphFromSource() {
        String flowSource = generateFlowAsString(IdUtils.create(), TEST_NAMESPACE, "test");

        FlowGraph result = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows/graph", flowSource).contentType(MediaType.APPLICATION_YAML),
            FlowGraph.class
        );

        assertThat(result.getNodes()).isNotEmpty();
        assertThat(result.getEdges()).isNotEmpty();
    }

    @Test
    void graphFromSource_invalid() {
        String flowSource = """
            id: %s
            namespace: %s
            """.formatted(IdUtils.create(), TEST_NAMESPACE);

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/main/flows/graph", flowSource).contentType(MediaType.APPLICATION_YAML),
                FlowGraph.class
            )
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(exception.getResponse().getBody(String.class).get()).contains("tasks");
    }

    @Test
    void idNotFound() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/notFound"));
        });

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsAll() {
        PagedResults<Flow> flows = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[q][EQUALS]=*"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(Helpers.FLOWS_COUNT);

        PagedResults<Flow> flows_oldParameters = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/search?q=*"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows_oldParameters.getTotal()).isEqualTo(Helpers.FLOWS_COUNT);
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsMatch() {
        PagedResults<Flow> flows = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[q][EQUALS]=io.kestra.tests2"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(1L);
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsNotEqualsQuery() {
        PagedResults<Flow> flows = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[q][NOT_EQUALS]=io.kestra.tests2"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(Helpers.FLOWS_COUNT - 1);
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlows_shouldReturnNothingForOppositeQuery() {
        PagedResults<Flow> flows = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[q][EQUALS]=io.kestra.tests2&filters[q][NOT_EQUALS]=io.kestra.tests2"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(0L);
    }

    @Test
    void searchFlowsWithUnknownSortFieldReturns422() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/main/flows/search?sort=nonexistent:asc"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(422);
        String body = e.getResponse().getBody(String.class).orElse("");
        assertThat(body).contains("nonexistent");
        // regression guard: the generated SQL must never reach the client (kestra-io/kestra#18490)
        assertThat(body).doesNotContainIgnoringCase("select ");
        assertThat(body).doesNotContainIgnoringCase(" from ");
        assertThat(body).doesNotContainIgnoringCase("order by");
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsSortsRegardlessOfFieldCase() {
        // the real column is "id"; wrong case previously 500'd because H2 is case-sensitive on quoted identifiers
        PagedResults<Flow> flows = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/flows/search?sort=ID:desc"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(Helpers.FLOWS_COUNT);
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsSortsOnMultipleFields() {
        PagedResults<Flow> flows = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/flows/search?sort=namespace:asc&sort=updated:desc"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(Helpers.FLOWS_COUNT);
    }

    @Test
    void searchFlowsByNamespacePrefix() {
        assertThat(
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[namespace][PREFIX]=io.kestra.tests2"), Argument.of(PagedResults.class, Flow.class))
                .getTotal()
        )
            .isEqualTo(1L);

        assertThat(
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/search?filters[namespace][PREFIX]=io.kestra.tests"), Argument.of(PagedResults.class, Flow.class))
                .getTotal()
        )
            .isEqualTo(Helpers.FLOWS_COUNT - 1); // all except io.kestra.tests2
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsBySourceCodeWithRegexOption() {
        String namespace = "io.kestra.sourcesearch.regex";
        createSourceSearchFlow(namespace, "regex-flow", "unique-marker-alpha");
        createSourceSearchFlow(namespace, "regex-flow-2", "no-match-here");

        PagedResults<SourceSearchResult> results = client.toBlocking().retrieve(
            HttpRequest.GET(FLOW_PATH + "/source?q=" + URLEncoder.encode("unique-marker-\\w+", StandardCharsets.UTF_8) + "&regex=true&namespace=" + namespace),
            Argument.of(PagedResults.class, SourceSearchResult.class)
        );

        assertThat(results.getResults()).hasSize(1);
        assertThat(results.getResults().getFirst().id()).isEqualTo("regex-flow");
        assertThat(results.getResults().getFirst().editable()).isTrue();
        assertThat(results.getResults().getFirst().matches()).hasSize(1);
    }

    @SuppressWarnings("unchecked")
    @Test
    void searchFlowsBySourceCodeWithCaseSensitiveOption() {
        String namespace = "io.kestra.sourcesearch.case";
        createSourceSearchFlow(namespace, "case-flow-upper", "MARKERCASE");
        createSourceSearchFlow(namespace, "case-flow-lower", "markercase");

        PagedResults<SourceSearchResult> caseSensitive = client.toBlocking().retrieve(
            HttpRequest.GET(FLOW_PATH + "/source?q=MARKERCASE&caseSensitive=true&namespace=" + namespace),
            Argument.of(PagedResults.class, SourceSearchResult.class)
        );

        assertThat(caseSensitive.getResults()).hasSize(1);
        assertThat(caseSensitive.getResults().getFirst().id()).isEqualTo("case-flow-upper");
    }

    @Test
    void shouldReturnBadRequestForInvalidRegexQuery() {
        assertThatThrownBy(
            () -> client.toBlocking().retrieve(
                HttpRequest.GET(FLOW_PATH + "/source?q=" + URLEncoder.encode("concurrency:(\\s*limit:", StandardCharsets.UTF_8) + "&regex=true")
            )
        )
            .isInstanceOf(HttpClientResponseException.class)
            .satisfies(e -> assertThat(((HttpClientResponseException) e).getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldPreviewAndApplySourceSearchReplace() {
        String namespace = "io.kestra.sourcesearch.replace";
        String id = "replace-flow";
        createSourceSearchFlow(namespace, id, "legacy-value-here");

        SourceSearchReplacePreviewResponse preview = client.toBlocking().retrieve(
            HttpRequest.POST(FLOW_PATH + "/source/replace/preview", new SourceSearchReplacePreviewRequest("legacy-value", false, false, false, namespace, null, "new-value")),
            SourceSearchReplacePreviewResponse.class
        );

        assertThat(preview.totalMatches()).isEqualTo(1);
        assertThat(preview.totalFlows()).isEqualTo(1);
        assertThat(preview.editableFlowCount()).isEqualTo(1);
        assertThat(preview.flows().getFirst().matches().getFirst().before()).contains("legacy-value-here");
        assertThat(preview.flows().getFirst().matches().getFirst().after()).contains("new-value-here");

        FlowWithSource beforeApply = client.toBlocking().retrieve(HttpRequest.GET(FLOW_PATH + "/" + namespace + "/" + id + "?source=true"), FlowWithSource.class);
        assertThat(beforeApply.getSource()).contains("legacy-value-here");

        SourceSearchReplaceApplyResponse apply = client.toBlocking().retrieve(
            HttpRequest.POST(
                FLOW_PATH + "/source/replace/apply",
                new SourceSearchReplaceApplyRequest("legacy-value", false, false, false, null, "new-value", List.of(new IdWithNamespace(namespace, id)))
            ),
            SourceSearchReplaceApplyResponse.class
        );

        assertThat(apply.updated()).hasSize(1);
        assertThat(apply.updated().getFirst().getSource()).contains("new-value-here");
        assertThat(apply.skipped()).isEmpty();

        FlowWithSource afterApply = client.toBlocking().retrieve(HttpRequest.GET(FLOW_PATH + "/" + namespace + "/" + id + "?source=true"), FlowWithSource.class);
        assertThat(afterApply.getSource()).contains("new-value-here");
        assertThat(afterApply.getSource()).doesNotContain("legacy-value-here");
    }

    @Test
    void shouldReturnBadRequestForInvalidReplacementBackreferenceOnPreview() {
        String namespace = "io.kestra.sourcesearch.badbackref.preview";
        createSourceSearchFlow(namespace, "badbackref-flow", "aaa");

        assertThatThrownBy(
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(FLOW_PATH + "/source/replace/preview", new SourceSearchReplacePreviewRequest("(a)", false, false, true, namespace, null, "$9"))
            )
        )
            .isInstanceOf(HttpClientResponseException.class)
            .satisfies(e -> assertThat(((HttpClientResponseException) e).getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldReturnBadRequestForInvalidReplacementBackreferenceOnApply() {
        String namespace = "io.kestra.sourcesearch.badbackref.apply";
        String id = "badbackref-flow";
        createSourceSearchFlow(namespace, id, "aaa");

        assertThatThrownBy(
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    FLOW_PATH + "/source/replace/apply",
                    new SourceSearchReplaceApplyRequest("(a)", false, false, true, null, "$9", List.of(new IdWithNamespace(namespace, id)))
                )
            )
        )
            .isInstanceOf(HttpClientResponseException.class)
            .satisfies(e -> assertThat(((HttpClientResponseException) e).getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode()));
    }

    @Test
    void shouldReturnBadRequestForInvalidReplacementBackreferenceOnLine() {
        String namespace = "io.kestra.sourcesearch.badbackref.line";
        String id = "badbackref-flow";
        createSourceSearchFlow(namespace, id, "aaa");

        assertThatThrownBy(
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    FLOW_PATH + "/source/replace/line",
                    new SourceSearchReplaceLineRequest("(a)", false, false, true, "$9", namespace, id, 3, 13)
                )
            )
        )
            .isInstanceOf(HttpClientResponseException.class)
            .satisfies(e -> assertThat(((HttpClientResponseException) e).getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode()));
    }

    private void createSourceSearchFlow(String namespace, String id, String description) {
        String source = """
            id: %s
            namespace: %s
            description: %s
            tasks:
              - id: task
                type: io.kestra.plugin.core.debug.Return
                format: test
            """.formatted(id, namespace, description);
        client.toBlocking().exchange(HttpRequest.POST(FLOW_PATH, source).contentType(MediaType.APPLICATION_YAML_TYPE), FlowWithSource.class);
    }

    @Test
    void getFlowFlowsByNamespace() throws IOException, URISyntaxException {
        TestsUtils.loads(MAIN_TENANT, repositoryLoader, FlowControllerTest.class.getClassLoader().getResource("flows/getflowsbynamespace"));

        List<Flow> flows = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.flowsbynamespace"), Argument.listOf(Flow.class));
        assertThat(flows.size()).isEqualTo(2);
        assertThat(flows.stream().map(Flow::getId).toList()).containsExactlyInAnyOrder("getbynamespace-test-flow", "getbynamespace-test-flow2");
    }

    @SuppressWarnings("OptionalGetWithoutIsPresent")
    @Test
    void updateFlowFromJsonFlowsInNamespace() {
        // initial création
        String flows = String.join(
            "\n---\n",
            generateFlow("f1", "io.kestra.updatenamespace", "1").sourceOrGenerateIfNull(),
            generateFlow("f2", "io.kestra.updatenamespace", "2").sourceOrGenerateIfNull(),
            generateFlow("f3", "io.kestra.updatenamespace", "3").sourceOrGenerateIfNull()
        );

        List<Flow> updated = client.toBlocking()
            .retrieve(HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", flows).contentType(MediaType.APPLICATION_YAML), Argument.listOf(Flow.class));
        assertThat(updated.size()).isEqualTo(3);

        Flow retrieve = parseFlow(client.toBlocking().retrieve(GET("/api/v1/main/flows/io.kestra.updatenamespace/f1"), String.class));
        assertThat(retrieve.getId()).isEqualTo("f1");

        // update
        flows = String.join(
            "\n---\n",
            generateFlow("f3", "io.kestra.updatenamespace", "3-3").sourceOrGenerateIfNull(),
            generateFlow("f4", "io.kestra.updatenamespace", "4").sourceOrGenerateIfNull()
        );

        // f3 & f4 must be updated
        updated = client.toBlocking().retrieve(HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", flows).contentType(MediaType.APPLICATION_YAML), Argument.listOf(Flow.class));
        assertThat(updated.size()).isEqualTo(4);
        assertThat(updated.get(2).getInputs().getFirst().getId()).isEqualTo("3-3");
        assertThat(updated.get(3).getInputs().getFirst().getId()).isEqualTo("4");

        // f1 & f2 must be deleted
        assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.updatenamespace/f1"), Flow.class);
        });

        assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.updatenamespace/f2"), Flow.class);
        });

        // create a flow in another namespace
        Flow invalid = generateFlow("invalid1", "io.kestra.othernamespace", "1");
        client.toBlocking().retrieve(POST("/api/v1/main/flows", invalid.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), Flow.class);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/main/flows/io.kestra.updatenamespace", String.join(
                        "\n---\n",
                        invalid.sourceOrGenerateIfNull(),
                        generateFlow("f4", "io.kestra.updatenamespace", "5").sourceOrGenerateIfNull(),
                        generateFlow("f6", "io.kestra.another", "5").sourceOrGenerateIfNull()
                    )
                ).contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(Flow.class)
            )
        );
        String jsonError = e.getResponse().getBody(String.class).get();
        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(jsonError).contains("flow.namespace");

        // flow is not created
        assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.another/f6"), Flow.class);
        });

        // flow is not updated
        retrieve = parseFlow(client.toBlocking().retrieve(GET("/api/v1/main/flows/io.kestra.updatenamespace/f4"), String.class));
        assertThat(retrieve.getInputs().getFirst().getId()).isEqualTo("4");

        // send 2 same id
        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/main/flows/io.kestra.same", String.join(
                        "\n---\n",
                        generateFlow("f7", "io.kestra.same", "1").sourceOrGenerateIfNull(),
                        generateFlow("f7", "io.kestra.same", "5").sourceOrGenerateIfNull()
                    )
                ).contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(Flow.class)
            )
        );
        jsonError = e.getResponse().getBody(String.class).get();
        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(jsonError).contains("flow.id: Duplicate");

        // cleanup
        try {
            client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.othernamespace/invalid1"));
            for (int i = 1; i <= 7; i++) {
                client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/f1"));
            }
        } catch (Exception ignored) {

        }
    }

    @Test
    void updateFlowFlowsInNamespaceAsString() {
        // initial création
        String flows = String.join(
            "---\n", Arrays.asList(
                generateFlowAsString("flow1", "io.kestra.updatenamespace", "a"),
                generateFlowAsString("flow2", "io.kestra.updatenamespace", "a"),
                generateFlowAsString("flow3", "io.kestra.updatenamespace", "a")
            )
        );

        List<FlowWithSource> updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );
        assertThat(updated.size()).isEqualTo(3);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow2"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow3"));
    }

    @Test
    void updateFlowInNamespaceUsingMultipart() throws IOException {
        // Create one flow file
        String flow = generateFlowAsString("flow1", "io.kestra.updatenamespace", "a");
        File flowFile = File.createTempFile("flow1", ".yaml");
        Files.writeString(flowFile.toPath(), flow);

        // Construct request body
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile)
            .build();

        // Send request
        List<FlowWithSource> updated = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", body)
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(FlowWithSource.class)
        );

        assertThat(updated.size()).isEqualTo(1);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow1"));
    }

    @Test
    void updateFlowsInNamespaceUsingMultipart() throws IOException {
        // Create multiple flow files and add them to body
        MultipartBody.Builder bodyBuilder = MultipartBody.builder();
        for (int i = 1; i <= 3; i++) {
            String flow = generateFlowAsString("flow" + i, "io.kestra.updatenamespace", "a");
            File flowFile = File.createTempFile("flow" + i, ".yaml");
            Files.writeString(flowFile.toPath(), flow);

            bodyBuilder.addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile);
        }

        // Send request
        List<FlowWithSource> updated = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", bodyBuilder.build())
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(FlowWithSource.class)
        );

        assertThat(updated.size()).isEqualTo(3);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow2"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow3"));
    }

    @Test
    void updateFlowsInIncorrectNamespaceUsingMultipart() throws IOException {
        // Create multiple flow files and add them to body
        MultipartBody.Builder bodyBuilder = MultipartBody.builder();
        for (int i = 1; i <= 3; i++) {
            String flow = generateFlowAsString("flow" + i, "io.kestra.randomnamespace", "a");
            File flowFile = File.createTempFile("flow" + i, ".yaml");
            Files.writeString(flowFile.toPath(), flow);

            bodyBuilder.addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile);
        }

        // Send request and catch exception
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", bodyBuilder.build())
                    .contentType(MediaType.MULTIPART_FORM_DATA),
                Argument.listOf(FlowWithSource.class)
            )
        );

        assertTrue(exception.getMessage().contains("flow namespace is invalid"));
    }

    @Test
    void shouldRejectSiblingNamespaceSharingPrefixWhenBulkUpdatingWithChildNamespaces() {
        String uri = "/api/v1/main/flows/bulk?namespace=io.kestra.bulkprefix&allowNamespaceChild=true&delete=false";
        String sibling = generateFlowAsString("sibling", "io.kestra.bulkprefix2", "a");
        String child = generateFlowAsString("child", "io.kestra.bulkprefix.child", "a");

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST(uri, sibling).contentType(MediaType.APPLICATION_YAML_TYPE)
            )
        );
        assertThat(exception.getMessage()).contains("flow namespace is invalid");

        List<FlowWithSource> updated = client.toBlocking().retrieve(
            HttpRequest.POST(uri, child).contentType(MediaType.APPLICATION_YAML_TYPE),
            Argument.listOf(FlowWithSource.class)
        );
        assertThat(updated).hasSize(1);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulkprefix.child/child"));
    }

    @Test
    void updateFlowsInNamespaceWithMissingNamespaceReturns422() {
        String flowWithoutNamespace = """
            id: crashflow
            tasks:
              - id: t
                type: io.kestra.plugin.core.log.Log
                message: hi
            """;

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace", flowWithoutNamespace)
                    .contentType(MediaType.APPLICATION_YAML_TYPE)
            )
        );

        assertThat(exception.getStatus().getCode())
            .as("a missing namespace is a validation error, not an unhandled 500")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertTrue(exception.getMessage().contains("flow namespace is required"));
    }

    @Test
    void updateFlowsInNamespaceWithOverrideUsingMultipart() throws IOException {
        // Create multiple flow files and add them to body
        MultipartBody.Builder bodyBuilder = MultipartBody.builder();
        for (int i = 1; i <= 3; i++) {
            String flow = generateFlowAsString("flow" + i, "io.kestra.randomnamespace", "a");
            File flowFile = File.createTempFile("flow" + i, ".yaml");
            Files.writeString(flowFile.toPath(), flow);

            bodyBuilder.addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile);
        }

        // Send request
        List<FlowWithSource> updated = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace?override=true", bodyBuilder.build())
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(FlowWithSource.class)
        );

        assertThat(updated.size()).isEqualTo(3);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow2"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/flow3"));
    }

    @Test
    void shouldReturnUnprocessableEntityWhenOverridingWithNamespaceContainingReplacementCharacters() throws IOException {
        // Given
        File flowFile = File.createTempFile("flow", ".yaml");
        Files.writeString(flowFile.toPath(), generateFlowAsString("flow1", "io.kestra.randomnamespace", "a"));
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile)
            .build();

        // When
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/main/flows/io.kestra.$1?override=true", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA),
                Argument.listOf(FlowWithSource.class)
            )
        );

        // Then
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void bulk() {
        // initial création
        String flows = String.join(
            "---\n", Arrays.asList(
                generateFlowAsString("flow1", "io.kestra.bulk", "a"),
                generateFlowAsString("flow2", "io.kestra.bulk", "a"),
                generateFlowAsString("flow3", "io.kestra.bulk", "a")
            )
        );

        List<FlowWithSource> updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/bulk?namespace=io.kestra.bulk", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );
        assertThat(updated.size()).isEqualTo(3);

        // resend the same request, should not add revision
        updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/bulk?namespace=io.kestra.bulk", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );
        assertThat(updated.size()).isEqualTo(3);

        assertThat(updated.stream().map(AbstractFlow::getRevision).distinct().toList().size()).isEqualTo(1);
        assertThat(updated.stream().map(AbstractFlow::getRevision).distinct().toList().getFirst()).isEqualTo(1);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/flow1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/flow2"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/flow3"));
    }

    @Test
    void bulkWithDocumentSeparatorInsideAValue() {
        String flows = """
            id: bulkseparator
            namespace: io.kestra.bulk
            description: a --- b
            tasks:
              - id: t
                type: io.kestra.plugin.core.log.Log
                message: hi
            """;

        List<FlowWithSource> updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/bulk?namespace=io.kestra.bulk", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );

        assertThat(updated.size()).isEqualTo(1);
        assertThat(updated.getFirst().getDescription()).isEqualTo("a --- b");

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/bulkseparator"));
    }

    @Test
    void bulkWithLeadingDocumentSeparatorAndComments() {
        String flows = """
            --- # first flow comment
            id: bulksepcomment1
            namespace: io.kestra.bulk
            tasks:
              - id: t1
                type: io.kestra.plugin.core.log.Log
                message: hi
            --- # second flow comment
            id: bulksepcomment2
            namespace: io.kestra.bulk
            tasks:
              - id: t2
                type: io.kestra.plugin.core.log.Log
                message: bye
            """;

        List<FlowWithSource> updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/bulk?namespace=io.kestra.bulk", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );

        assertThat(updated.size()).isEqualTo(2);
        assertThat(updated.stream().map(FlowWithSource::getId).toList())
            .containsExactlyInAnyOrder("bulksepcomment1", "bulksepcomment2");

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/bulksepcomment1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk/bulksepcomment2"));
    }

    @Test
    void updateFlowsInNamespaceWithLeadingSeparatorAndComments() {
        String flows = """
            --- # leading separator with comment
            id: namespaceleading1
            namespace: io.kestra.updatenamespace
            tasks:
              - id: t1
                type: io.kestra.plugin.core.log.Log
                message: one
            --- # second separator
            id: namespaceleading2
            namespace: io.kestra.updatenamespace
            tasks:
              - id: t2
                type: io.kestra.plugin.core.log.Log
                message: two
            """;

        List<Flow> updated = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/io.kestra.updatenamespace?delete=false", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(Flow.class)
            );

        assertThat(updated.size()).isEqualTo(2);
        assertThat(updated.stream().map(Flow::getId).toList())
            .containsExactlyInAnyOrder("namespaceleading1", "namespaceleading2");

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/namespaceleading1"));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.updatenamespace/namespaceleading2"));
    }

    @Test
    void shouldNotDeleteOrUpdateAnyFlowWhenOneFlowOfABulkUpdateIsInvalid() {
        String namespace = "io.kestra.bulk.atomic";
        client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/main/flows/" + namespace,
                generateFlow("flow_a", namespace, "v1").sourceOrGenerateIfNull() + "\n---\n" + generateFlow("flow_b", namespace, "v1").sourceOrGenerateIfNull()
            ).contentType(MediaType.APPLICATION_YAML)
        );
        String invalidFlow = """
            id: flow_c
            namespace: %s
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Lgo
                message: typo in the task type
            """.formatted(namespace);

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/flows/" + namespace,
                    generateFlow("flow_a", namespace, "v2").sourceOrGenerateIfNull() + "\n---\n" + invalidFlow
                ).contentType(MediaType.APPLICATION_YAML)
            )
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/" + namespace + "/flow_b"), Flow.class).getId())
            .isEqualTo("flow_b");
        Flow flowA = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/" + namespace + "/flow_a"), Flow.class);
        assertThat(flowA.getRevision()).isEqualTo(1);
        assertThat(flowA.getInputs().getFirst().getId()).isEqualTo("v1");
    }

    @Test
    void shouldCreateBothFlowsGivenSameIdInDifferentNamespacesWhenBulkUpdate() {
        String id = "samebulkid";
        String flows = String.join(
            "---\n", Arrays.asList(
                generateFlowAsString(id, "io.kestra.bulk.first", "a"),
                generateFlowAsString(id, "io.kestra.bulk.second", "a")
            )
        );

        List<FlowWithSource> created = client.toBlocking()
            .retrieve(
                HttpRequest.POST("/api/v1/main/flows/bulk?delete=false", flows)
                    .contentType(MediaType.APPLICATION_YAML),
                Argument.listOf(FlowWithSource.class)
            );

        assertThat(created).extracting(AbstractFlow::getNamespace).containsExactlyInAnyOrder("io.kestra.bulk.first", "io.kestra.bulk.second");

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk.first/" + id));
        client.toBlocking().exchange(DELETE("/api/v1/main/flows/io.kestra.bulk.second/" + id));
    }

    @Test
    void deletedFlow() {
        Flow flow = generateFlow(TEST_NAMESPACE, "a");

        FlowWithSource result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(1);

        HttpResponse<Void> deleteResult = client.toBlocking().exchange(
            DELETE("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId())
        );
        assertThat(deleteResult.getStatus().getCode()).isEqualTo(NO_CONTENT.getCode());

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            HttpResponse<Void> response = client.toBlocking().exchange(
                DELETE("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId())
            );
        });

        assertThat(e.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());

        String deletedResult = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "?allowDeleted=true"), String.class);
        Flow deletedFlow = YamlParser.parse(deletedResult, Flow.class);

        assertThat(deletedFlow.isDeleted()).isTrue();
    }

    @Test
    void deleteFlowRevisions() {
        String flowId = IdUtils.create();

        Flow flow = generateFlow(flowId, TEST_NAMESPACE, "a");
        Flow result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE), Flow.class);
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(1);

        flow = generateFlow(flowId, TEST_NAMESPACE, "b");
        result = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId(), flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(2);

        flow = generateFlow(flowId, TEST_NAMESPACE, "c");
        result = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId(), flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(3);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "/revisions?revisions=1,2"));

        List<Flow> revisions = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "/revisions?allowDelete=false"),
            Argument.listOf(Flow.class)
        );
        assertThat(revisions).hasSize(1);
        assertThat(revisions.get(0).getRevision()).isEqualTo(3);
    }

    @Test
    void shouldDeleteTheFlowFromTheMetaStoreWhenItsLatestRevisionIsDeleted() {
        Flow flow = generateFlow(IdUtils.create(), TEST_NAMESPACE, "a");
        client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE), Flow.class);
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.findLatestRevision(MAIN_TENANT, TEST_NAMESPACE, flow.getId()).isPresent());

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flow.getId() + "/revisions?revisions=1"));

        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.findLatestRevision(MAIN_TENANT, TEST_NAMESPACE, flow.getId()).isEmpty());
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(GET("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flow.getId()))
        );
        assertThat(e.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());
    }

    @Test
    void deleteFlowRevisionsErrors() {
        String flowId = IdUtils.create();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/not_found/revisions?revisions=1,2"))
        );
        assertThat(e.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());

        e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "/revisions?revisions=0"))
        );
        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).get()).contains("must be greater than or equal to 1");

        e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "/revisions"))
        );
        assertThat(e.getStatus().getCode()).isEqualTo(BAD_REQUEST.getCode());
        assertThat(e.getResponse().getBody(String.class).get()).contains("Required QueryValue [revisions] not specified");
    }

    @Test
    void updateFlowFlowFromJson() {
        String flowId = IdUtils.create();

        Flow flow = generateFlow(flowId, TEST_NAMESPACE, "a");

        Flow result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), Flow.class);

        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getInputs().getFirst().getId()).isEqualTo("a");

        flow = generateFlow(flowId, TEST_NAMESPACE, "b");

        Flow get = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId(), flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML),
            Flow.class
        );

        assertThat(get.getId()).isEqualTo(flow.getId());
        assertThat(get.getInputs().getFirst().getId()).isEqualTo("b");

        Flow finalFlow = flow;
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            HttpResponse<Void> response = client.toBlocking().exchange(
                PUT("/api/v1/main/flows/" + finalFlow.getNamespace() + "/" + IdUtils.create(), finalFlow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML)
            );
        });
        assertThat(e.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());
    }

    @Test
    void updateFlowFlowFromJsonMultilineJson() {
        String flowId = IdUtils.create();

        Flow flow = generateFlowWithFlowable(flowId, TEST_NAMESPACE, "\n \n a         \nb\nc");

        Flow result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), Flow.class);
        assertThat(result.getId()).isEqualTo(flow.getId());

        FlowWithSource withSource = client.toBlocking()
            .retrieve(GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "?source=true").contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        assertThat(withSource.getId()).isEqualTo(flow.getId());
        assertThat(withSource.getSource()).contains("format: |2-");
    }

    @SuppressWarnings("OptionalGetWithoutIsPresent")
    @Test
    void invalidUpdateFlowFlowFromJson() {
        String flowId = IdUtils.create();

        Flow flow = generateFlow(flowId, TEST_NAMESPACE, "a");
        Flow result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), Flow.class);

        assertThat(result.getId()).isEqualTo(flow.getId());

        Flow finalFlow = generateFlow(IdUtils.create(), "io.kestra.unittest2", "b");

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().exchange(
                PUT("/api/v1/main/flows/" + flow.getNamespace() + "/" + flowId, finalFlow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML),
                Argument.of(String.class),
                Argument.of(JsonError.class)
            );
        });

        String jsonError = e.getResponse().getBody(String.class).get();

        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(jsonError).contains("flow.id");
        assertThat(jsonError).contains("flow.namespace");
    }

    @Test
    void revisionsReturnTheMessageOfEachSave() {
        String flowId = IdUtils.create();
        String flowUri = "/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId;

        client.toBlocking().retrieve(
            POST("/api/v1/main/flows?message=" + urlEncode("Create the flow"), generateFlowAsString(flowId, TEST_NAMESPACE, "a")).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );
        client.toBlocking().retrieve(
            PUT(flowUri, generateFlowAsString(flowId, TEST_NAMESPACE, "b")).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );
        FlowWithSource updated = client.toBlocking().retrieve(
            PUT(flowUri + "?message=" + urlEncode("  Rename the input to c  "), generateFlowAsString(flowId, TEST_NAMESPACE, "c")).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(updated.getMessage()).isEqualTo("Rename the input to c");
        List<FlowWithSource> revisions = client.toBlocking().retrieve(GET(flowUri + "/revisions"), Argument.listOf(FlowWithSource.class));
        assertThat(revisions)
            .extracting(FlowWithSource::getRevision, FlowWithSource::getMessage)
            .containsExactly(
                tuple(1, "Create the flow"),
                tuple(2, null),
                tuple(3, "Rename the input to c")
            );
    }

    @Test
    void messageWrittenInTheYamlIsNotStoredOnTheRevision() {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            message: written in the source
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource created = client.toBlocking().retrieve(POST("/api/v1/main/flows", source).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        assertThat(created.getMessage()).isNull();
    }

    @Test
    void messageLongerThanTheLimitIsRejected() {
        String flowId = IdUtils.create();
        client.toBlocking().retrieve(POST("/api/v1/main/flows", generateFlowAsString(flowId, TEST_NAMESPACE, "a")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String tooLong = "x".repeat(AbstractFlow.MESSAGE_MAX_LENGTH + 1);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                PUT("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "?message=" + tooLong, generateFlowAsString(flowId, TEST_NAMESPACE, "b")).contentType(MediaType.APPLICATION_YAML),
                FlowWithSource.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(client.toBlocking().retrieve(GET("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "/revisions"), Argument.listOf(FlowWithSource.class))).hasSize(1);
    }

    @Test
    void namespaceUpdatePutsTheMessageOnlyOnTheFlowsItChanges() {
        String namespace = "io.kestra.revisionmessage" + IdUtils.create().toLowerCase();
        String unchanged = generateFlowAsString("unchanged", namespace, "a");

        client.toBlocking().retrieve(
            POST("/api/v1/main/flows/" + namespace + "?message=" + urlEncode("First import"), String.join("---\n", unchanged, generateFlowAsString("changed", namespace, "a")))
                .contentType(MediaType.APPLICATION_YAML),
            Argument.listOf(FlowWithSource.class)
        );
        client.toBlocking().retrieve(
            POST("/api/v1/main/flows/" + namespace + "?message=" + urlEncode("Rename the input to b"), String.join("---\n", unchanged, generateFlowAsString("changed", namespace, "b")))
                .contentType(MediaType.APPLICATION_YAML),
            Argument.listOf(FlowWithSource.class)
        );

        assertThat(client.toBlocking().retrieve(GET("/api/v1/main/flows/" + namespace + "/unchanged/revisions"), Argument.listOf(FlowWithSource.class)))
            .extracting(FlowWithSource::getRevision, FlowWithSource::getMessage)
            .containsExactly(tuple(1, "First import"));
        assertThat(client.toBlocking().retrieve(GET("/api/v1/main/flows/" + namespace + "/changed/revisions"), Argument.listOf(FlowWithSource.class)))
            .extracting(FlowWithSource::getRevision, FlowWithSource::getMessage)
            .containsExactly(tuple(1, "First import"), tuple(2, "Rename the input to b"));
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Test
    void updateFlowAsDraftWithUnrecognizedProperty() {
        // Regression: updating a draft with an unknown task property should return 200, not 422.
        String flowId = IdUtils.create();
        String validSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        client.toBlocking().retrieve(POST("/api/v1/main/flows", validSource).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        String draftSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
                unknownProp: someValue
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource result = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "?draft=true", draftSource).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(result.isDraft()).isTrue();
        assertThat(result.getSource()).contains("unknownProp");
    }

    @Test
    void updateFlowAsDraftWithInvalidYaml() {
        // Regression: updating a draft with unparsable YAML should return 200, not 422.
        String flowId = IdUtils.create();
        String validSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        client.toBlocking().retrieve(POST("/api/v1/main/flows", validSource).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        // Syntactically broken YAML (unclosed bracket)
        String brokenSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: [unclosed
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource result = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "?draft=true", brokenSource).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(result.isDraft()).isTrue();
        assertThat(result.getSource()).contains("unclosed");
    }

    @Test
    void shouldValidateAndSaveDraftInOneCallUnlessTheHeadMovedOn() {
        String flowId = IdUtils.create();
        String validSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);
        FlowWithSource published = client.toBlocking().retrieve(POST("/api/v1/main/flows", validSource).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String draftUri = "/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "/draft?baseSourceHash=";

        FlowController.DraftSaveResult saved = client.toBlocking().retrieve(
            PUT(draftUri + published.getSource().hashCode(), validSource + "    unknownProp: x\n").contentType(MediaType.APPLICATION_YAML),
            FlowController.DraftSaveResult.class
        );

        assertThat(saved.conflict()).isFalse();
        assertThat(saved.flow().isDraft()).isTrue();
        assertThat(saved.validation().getConstraints()).contains("unknownProp");

        FlowController.DraftSaveResult stale = client.toBlocking().retrieve(
            PUT(draftUri + published.getSource().hashCode(), validSource + "    message2: y\n").contentType(MediaType.APPLICATION_YAML),
            FlowController.DraftSaveResult.class
        );

        assertThat(stale.conflict()).isTrue();
        assertThat(stale.flow().getSource()).contains("unknownProp");
    }

    @Test
    void shouldStoreAnUnparsableDraftAsADraftRevision() {
        String flowId = IdUtils.create();
        String validSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);
        client.toBlocking().retrieve(POST("/api/v1/main/flows", validSource).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String flowUri = "/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId;

        client.toBlocking().retrieve(PUT(flowUri + "/draft", validSource + "  - id: no-type\n").contentType(MediaType.APPLICATION_YAML), FlowController.DraftSaveResult.class);
        client.toBlocking().retrieve(PUT(flowUri + "/draft", validSource + "  - id: still-no-type\n").contentType(MediaType.APPLICATION_YAML), FlowController.DraftSaveResult.class);

        List<FlowWithSource> revisions = client.toBlocking().retrieve(GET(flowUri + "/revisions"), Argument.listOf(FlowWithSource.class));
        assertThat(revisions).hasSize(2);
        assertThat(revisions.getLast().isDraft()).isTrue();
    }

    @Test
    void shouldRenameAFlowThatWasNeverPublishedAndKeepItsDraftId() {
        String flowId = IdUtils.create();
        String renamedId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """;
        FlowWithSource draft = client.toBlocking().retrieve(
            POST("/api/v1/main/flows?draft=true", source.formatted(flowId, TEST_NAMESPACE)).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String flowsUri = "/api/v1/main/flows/" + TEST_NAMESPACE + "/";

        FlowController.DraftSaveResult renamed = client.toBlocking().retrieve(
            PUT(flowsUri + flowId + "/draft", source.formatted(renamedId, TEST_NAMESPACE)).contentType(MediaType.APPLICATION_YAML),
            FlowController.DraftSaveResult.class
        );

        assertThat(draft.getDraftId()).isNotNull();
        assertThat(renamed.flow().getId()).isEqualTo(renamedId);
        assertThat(renamed.flow().isDraft()).isTrue();
        assertThat(renamed.flow().getDraftId()).isEqualTo(draft.getDraftId());
        assertThat(client.toBlocking().retrieve(GET(flowsUri + renamedId + "?source=true"), FlowWithSource.class).getDraftId()).isEqualTo(draft.getDraftId());
        HttpClientResponseException previous = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(GET(flowsUri + flowId)));
        assertThat(previous.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldRefuseToRenameAFlowOnceItWasPublished() {
        String flowId = IdUtils.create();
        String renamedId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """;
        client.toBlocking().retrieve(POST("/api/v1/main/flows", source.formatted(flowId, TEST_NAMESPACE)).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String flowsUri = "/api/v1/main/flows/" + TEST_NAMESPACE + "/";

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(
            PUT(flowsUri + flowId + "/draft", source.formatted(renamedId, TEST_NAMESPACE)).contentType(MediaType.APPLICATION_YAML),
            FlowController.DraftSaveResult.class
        ));

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(client.toBlocking().retrieve(GET(flowsUri + flowId), Flow.class).isDraft()).isFalse();
        HttpClientResponseException renamed = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(GET(flowsUri + renamedId)));
        assertThat(renamed.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void createFlowAsDraftWithUnrecognizedProperty() {
        String flowId = IdUtils.create();
        // unknown task property: a constraint violation that a draft is allowed to carry
        String draftSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
                unknownProp: someValue
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource result = client.toBlocking().retrieve(
            POST("/api/v1/main/flows?draft=true", draftSource).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(result.isDraft())
            .as("creating a draft with an unknown property is accepted (not 422), unlike a non-draft create")
            .isTrue();
        assertThat(result.getSource())
            .as("the verbatim invalid source is preserved on the created draft")
            .contains("unknownProp");
    }

    @Test
    void createFlowAsDraftWithMissingTasks() {
        String flowId = IdUtils.create();
        // no tasks: violates @NotEmpty, but the identity (namespace/id) is still parseable
        String draftSource = """
            id: %s
            namespace: %s
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource result = client.toBlocking().retrieve(
            POST("/api/v1/main/flows?draft=true", draftSource).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(result.isDraft())
            .as("a constraint-invalid (no-tasks) flow can be created as a draft, validation is deferred to execution")
            .isTrue();
        assertThat(result.getId())
            .as("the draft is persisted under the namespace/id read from the raw source")
            .isEqualTo(flowId);
    }

    @Test
    void createFlowAsDraftWithUnparsableYamlIsRejected() {
        // Syntactically broken YAML (unclosed bracket) - the identity cannot be extracted.
        // Unlike updateFlow (which reads namespace/id from the URL), createFlow has no other source
        // of identity, so a flow cannot be persisted and the request must be rejected.
        String brokenSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: [unclosed
            """.formatted(IdUtils.create(), TEST_NAMESPACE);

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST("/api/v1/main/flows?draft=true", brokenSource).contentType(MediaType.APPLICATION_YAML),
                FlowWithSource.class
            )
        );

        assertThat(exception.getStatus().getCode())
            .as("a create-draft whose YAML is too broken to extract namespace/id is rejected, not silently persisted")
            .isEqualTo(UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void listDistinctNamespaces() {
        List<String> namespaces = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/flows/distinct-namespaces"), Argument.listOf(String.class)
        );

        assertThat(namespaces.size()).isEqualTo(21);
    }

    @Test
    void createFlowFromJsonFlowFromString() {
        String flow = generateFlowAsString(TEST_NAMESPACE, "a");
        Flow assertFlow = parseFlow(flow);

        FlowWithSource result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        assertThat(result.getId()).isEqualTo(assertFlow.getId());
        assertThat(result.getInputs().getFirst().getId()).isEqualTo("a");

        FlowWithSource get = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest/" + assertFlow.getId() + "?source=true"), FlowWithSource.class);
        assertThat(get.getId()).isEqualTo(assertFlow.getId());
        assertThat(get.getInputs().getFirst().getId()).isEqualTo("a");
        assertThat(get.getSource()).contains(" Comment i added");
    }

    @Test
    void createFlowFromJsonInvalidFlowFromString() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("flows/simpleInvalidFlow.yaml");
        assert resource != null;

        String flow = Files.readString(Path.of(resource.getPath()), Charset.defaultCharset());

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(
                POST("/api/v1/main/flows", flow).contentType(MediaType.APPLICATION_YAML),
                Flow.class
            );
        });
        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void updateFlowFlowFromJsonFromString() throws IOException {
        String flow = generateFlowAsString("updatedFlow", TEST_NAMESPACE, "a");
        Flow assertFlow = parseFlow(flow);

        FlowWithSource result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        assertThat(result.getId()).isEqualTo(assertFlow.getId());
        assertThat(result.getInputs().getFirst().getId()).isEqualTo("a");

        flow = generateFlowAsString("updatedFlow", TEST_NAMESPACE, "b");

        FlowWithSource get = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/io.kestra.unittest/updatedFlow", flow).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        assertThat(get.getId()).isEqualTo(assertFlow.getId());
        assertThat(get.getInputs().getFirst().getId()).isEqualTo("b");

        String finalFlow = flow;
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            HttpResponse<Void> response = client.toBlocking().exchange(
                PUT("/api/v1/main/flows/io.kestra.unittest/" + IdUtils.create(), finalFlow).contentType(MediaType.APPLICATION_YAML)
            );
        });
        assertThat(e.getStatus().getCode()).isEqualTo(NOT_FOUND.getCode());
    }

    @Test
    void shouldReportAnUnknownTaskTypeOnceWithoutJacksonInternalsWhenSaving() {
        String valid = generateFlowAsString("unknown-type-on-save", "io.kestra.unittest", "a");
        client.toBlocking().retrieve(POST("/api/v1/main/flows", valid).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        String invalid = valid.replace("io.kestra.plugin.core.debug.Return", "io.kestra.plugin.core.debug.UnknownTask");

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(
            PUT("/api/v1/main/flows/io.kestra.unittest/unknown-type-on-save", invalid).contentType(MediaType.APPLICATION_YAML),
            Argument.of(Flow.class),
            Argument.of(JsonError.class)
        ));

        String problem = e.getResponse().getBody(String.class).orElseThrow();
        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(problem).contains("Invalid type: io.kestra.plugin.core.debug.UnknownTask");
        assertThat(problem).doesNotContain("Could not resolve type id");
    }

    @Test
    void updateFlowInvalidFlowFromJsonFromString() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("flows/simpleFlow.yaml");
        assert resource != null;

        String flow = Files.readString(Path.of(resource.getPath()), Charset.defaultCharset());

        FlowWithSource result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);

        assertThat(result.getId()).isEqualTo("test-flow");

        resource = TestsUtils.class.getClassLoader().getResource("flows/simpleInvalidFlowUpdate.yaml");
        assert resource != null;

        String finalFlow = Files.readString(Path.of(resource.getPath()), Charset.defaultCharset());

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().exchange(
                PUT("/api/v1/main/flows/io.kestra.unittest/test-flow", finalFlow).contentType(MediaType.APPLICATION_YAML),
                Argument.of(Flow.class),
                Argument.of(JsonError.class)
            );
        });

        String jsonError = e.getResponse().getBody(String.class).get();

        assertThat(e.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        assertThat(jsonError).contains("flow.id");
        assertThat(jsonError).contains("flow.namespace");
    }

    /**
     * this is testing legacy > new filters /by-query endpoints
     */
    @Test
    void exportFlowsByQueryForANamespace() throws IOException {
        byte[] zip = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/flows/export/by-query?filters[namespace][PREFIX]=io.kestra.tests"),
            Argument.of(byte[].class)
        );
        File file = File.createTempFile("flows", ".zip");
        Files.write(file.toPath(), zip);

        try (ZipFile zipFile = new ZipFile(file)) {
            assertThat(zipFile.stream().count())
                .describedAs(
                    "by default /by-query endpoints should use specific PREFIX in legacy filter mapping, " +
                        "in this test, we should get all Flow when querying with namespace=io.kestra.tests, io.kestra.tests.subnamespace are accepted, but not io.kestra.tests2"
                )
                // -1 for the io.kestra.tests2 namespace, -2 for the invalid-draft-flow and
                // webhook-draft fixtures, which the export endpoint excludes as drafts
                .isEqualTo(Helpers.FLOWS_COUNT - 3);
        }

        file.delete();
    }

    @Test
    void exportFlowsByQueryExcludesDrafts() throws IOException {
        String savedId = "draftexportsaved";
        String draftOnlyId = "draftexportdraftonly";

        String savedSource = """
            id: %s
            namespace: %s

            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: saved revision
            """.formatted(savedId, TEST_NAMESPACE);
        String draftOnTopSource = savedSource.replace("saved revision", "draft revision");
        String draftOnlySource = """
            id: %s
            namespace: %s

            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: never saved
            """.formatted(draftOnlyId, TEST_NAMESPACE);

        // saved normally, then a newer draft revision on top: the saved revision must still export
        client.toBlocking().exchange(POST("/api/v1/main/flows", savedSource).contentType(MediaType.APPLICATION_YAML));
        client.toBlocking().exchange(
            PUT("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + savedId + "?draft=true", draftOnTopSource).contentType(MediaType.APPLICATION_YAML)
        );
        // only ever a draft: must not export at all
        client.toBlocking().exchange(POST("/api/v1/main/flows?draft=true", draftOnlySource).contentType(MediaType.APPLICATION_YAML));

        File file = File.createTempFile("flows", ".zip");
        try {
            byte[] zip = client.toBlocking().retrieve(
                HttpRequest.GET("/api/v1/main/flows/export/by-query?filters[namespace][EQUALS]=" + TEST_NAMESPACE),
                Argument.of(byte[].class)
            );
            Files.write(file.toPath(), zip);

            try (ZipFile zipFile = new ZipFile(file)) {
                List<String> names = zipFile.stream().map(ZipEntry::getName).toList();

                assertThat(names)
                    .as("a flow whose only revision is a draft is not exported")
                    .doesNotContain(TEST_NAMESPACE + "-" + draftOnlyId + ".yml");
                assertThat(names)
                    .as("a draft-headed flow still exports, through its last saved revision")
                    .contains(TEST_NAMESPACE + "-" + savedId + ".yml");

                String exported = new String(
                    zipFile.getInputStream(zipFile.getEntry(TEST_NAMESPACE + "-" + savedId + ".yml")).readAllBytes(),
                    StandardCharsets.UTF_8
                );
                assertThat(exported)
                    .as("the exported source is the saved revision, not the draft on top")
                    .contains("saved revision")
                    .doesNotContain("draft revision");
            }
        } finally {
            file.delete();
            client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + savedId));
            client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + draftOnlyId));
        }
    }

    @Test
    void exportByIds() throws IOException {
        List<IdWithNamespace> ids = List.of(
            new IdWithNamespace("io.kestra.tests", "loop-object"),
            new IdWithNamespace("io.kestra.tests", "webhook"),
            new IdWithNamespace("io.kestra.tests", "task-flow")
        );
        byte[] zip = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows/export/by-ids", ids),
            Argument.of(byte[].class)
        );
        File file = File.createTempFile("flows", ".zip");
        Files.write(file.toPath(), zip);

        try (ZipFile zipFile = new ZipFile(file)) {
            assertThat(zipFile.stream().count()).isEqualTo(3L);
        }

        file.delete();
    }

    @Test
    void importFlowsWithYaml() throws IOException {
        var yaml = generateFlowAsString(TEST_NAMESPACE, "a") + "---" +
            generateFlowAsString(TEST_NAMESPACE, "b") + "---" +
            generateFlowAsString(TEST_NAMESPACE, "c");

        var temp = File.createTempFile("flows", ".yaml");
        Files.writeString(temp.toPath(), yaml);
        var body = MultipartBody.builder()
            .addPart("fileUpload", "flows.yaml", temp)
            .build();
        var response = client.toBlocking().exchange(POST("/api/v1/main/flows/import", body).contentType(MediaType.MULTIPART_FORM_DATA));

        assertThat(response.getStatus().getCode()).isEqualTo(OK.getCode());
        temp.delete();
    }

    @Test
    void importFlowsWithZip() throws IOException {
        // create a ZIP file using the extract endpoint
        byte[] zip = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/flows/export/by-query?filters[namespace][PREFIX]=io.kestra.tests"),
            Argument.of(byte[].class)
        );
        File temp = File.createTempFile("flows", ".zip");
        Files.write(temp.toPath(), zip);

        var body = MultipartBody.builder()
            .addPart("fileUpload", "flows.zip", temp)
            .build();
        var response = client.toBlocking().exchange(POST("/api/v1/main/flows/import", body).contentType(MediaType.MULTIPART_FORM_DATA));

        assertThat(response.getStatus().getCode()).isEqualTo(OK.getCode());
        temp.delete();
    }

    @Test
    void importFlowsWithInvalidButAllowed() throws IOException {
        var yaml = generateFlowAsString(TEST_NAMESPACE, "a") + "---" +
            generateInvalidFlowAsString("importFlowsWithInvalidButAllowed", TEST_NAMESPACE);
        var temp = File.createTempFile("flows", ".yaml");
        Files.writeString(temp.toPath(), yaml);

        var body = MultipartBody.builder()
            .addPart("fileUpload", "flows.yaml", temp)
            .build();
        var response = client.toBlocking().exchange(POST("/api/v1/main/flows/import", body).contentType(MediaType.MULTIPART_FORM_DATA));
        assertThat(response.getStatus().getCode()).isEqualTo(OK.getCode());
        temp.delete();
    }

    @Test
    void importFlowsWithInvalidNotAllowed() throws IOException {
        var yaml1 = generateFlowAsString(TEST_NAMESPACE, "a") + "---" +
            generateInvalidFlowAsString("importFlowsWithInvalidNotAllowed", TEST_NAMESPACE);
        var temp1 = File.createTempFile("flows", ".yaml");
        Files.writeString(temp1.toPath(), yaml1);

        var body1 = MultipartBody.builder()
            .addPart("fileUpload", "flows.yaml", temp1)
            .build();
        var exception1 = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().exchange(POST("/api/v1/main/flows/import?failOnError=true", body1).contentType(MediaType.MULTIPART_FORM_DATA));
        });

        assertThat(exception1.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        temp1.delete();

        var yaml2 = generateInvalidFlowAsStringForStrictParsing1("invalid_trigger_property", TEST_NAMESPACE)
            + "---" +
            generateInvalidFlowAsStringForStrictParsing2("missing_uri_property_for_download", TEST_NAMESPACE);
        var temp2 = File.createTempFile("flows", ".yaml");
        Files.writeString(temp2.toPath(), yaml2);

        var body2 = MultipartBody.builder()
            .addPart("fileUpload", "flows.yaml", temp2)
            .build();
        var exception2 = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().exchange(POST("/api/v1/main/flows/import?failOnError=true", body2).contentType(MediaType.MULTIPART_FORM_DATA));
        });

        assertThat(exception2.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        temp2.delete();
    }

    @Test
    void importFlowsWithInvalidFile() throws IOException {
        var temp = File.createTempFile("flows", ".txt");
        Files.writeString(temp.toPath(), "this is not a valid file");

        var body = MultipartBody.builder()
            .addPart("fileUpload", "flows.txt", temp)
            .build();
        var exception = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().exchange(POST("/api/v1/main/flows/import?failOnError=false", body).contentType(MediaType.MULTIPART_FORM_DATA));
        });

        assertThat(exception.getStatus().getCode()).isEqualTo(UNPROCESSABLE_ENTITY.getCode());
        temp.delete();
    }

    @Test
    void shouldDisablePublishedRevisionAndKeepDraftWhenDraftIsAlreadyDisabled() {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: %s
            """;
        client.toBlocking().retrieve(POST("/api/v1/main/flows", source.formatted(flowId, TEST_NAMESPACE, "published")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        client.toBlocking().retrieve(
            PUT(
                "/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "?draft=true",
                source.formatted(flowId, TEST_NAMESPACE, "unpublished") + "disabled: true\n"
            ).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        HttpResponse<BulkResponse> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/disable/by-ids", List.of(new IdWithNamespace(TEST_NAMESPACE, flowId))), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(1);
        List<FlowWithSource> revisions = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/" + TEST_NAMESPACE + "/" + flowId + "/revisions"),
            Argument.listOf(FlowWithSource.class)
        );
        FlowWithSource published = revisions.get(revisions.size() - 2);
        assertThat(published.isDraft()).isFalse();
        assertThat(published.isDisabled()).isTrue();
        assertThat(published.getSource()).contains("published").doesNotContain("unpublished");
        FlowWithSource draft = revisions.getLast();
        assertThat(draft.isDraft()).isTrue();
        assertThat(draft.isDisabled()).isTrue();
        assertThat(draft.getSource()).contains("unpublished");
    }

    @Test
    void disableEnableFlowsByIds() {
        List<IdWithNamespace> ids = List.of(
            new IdWithNamespace("io.kestra.tests", "loop-object"),
            new IdWithNamespace("io.kestra.tests", "webhook"),
            new IdWithNamespace("io.kestra.tests", "task-flow")
        );

        HttpResponse<BulkResponse> response = client
            .toBlocking()
            .exchange(POST("/api/v1/main/flows/disable/by-ids", ids), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(3);

        Flow eachObject = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/loop-object"), String.class));
        Flow webhook = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/webhook"), String.class));
        Flow taskFlow = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/task-flow"), String.class));

        assertThat(eachObject.isDisabled()).isTrue();
        assertThat(webhook.isDisabled()).isTrue();
        assertThat(taskFlow.isDisabled()).isTrue();

        response = client
            .toBlocking()
            .exchange(POST("/api/v1/main/flows/enable/by-ids", ids), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(3);

        eachObject = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/loop-object"), String.class));
        webhook = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/webhook"), String.class));
        taskFlow = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/task-flow"), String.class));

        assertThat(eachObject.isDisabled()).isFalse();
        assertThat(webhook.isDisabled()).isFalse();
        assertThat(taskFlow.isDisabled()).isFalse();
    }

    @Test
    void disableEnableFlowsByQuery() throws InterruptedException {
        Flow flow = generateFlow("toDisable", "io.kestra.unittest.disabled", "a");
        client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), String.class);

        HttpResponse<BulkResponse> response = client
            .toBlocking()
            .exchange(POST("/api/v1/main/flows/disable/by-query?filters[namespace][PREFIX]=io.kestra.unittest.disabled", Map.of()), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(1);

        Flow toDisable = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/toDisable"), String.class));

        assertThat(toDisable.isDisabled()).isTrue();

        response = client
            .toBlocking()
            .exchange(POST("/api/v1/main/flows/enable/by-query?filters[namespace][PREFIX]=io.kestra.unittest.disabled", Map.of()), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(1);

        toDisable = parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/toDisable"), String.class));

        assertThat(toDisable.isDisabled()).isFalse();
    }

    @Test
    void deleteFlowFlowsByQuery() {
        postFlow("flowIdA", "io.kestra.tests.delete", "a");
        postFlow("flowIdB", "io.kestra.tests.delete", "b");
        postFlow("flowIdC", "io.kestra.tests.delete", "c");

        HttpResponse<BulkResponse> response = client
            .toBlocking()
            .exchange(DELETE("/api/v1/main/flows/delete/by-query?filters[namespace][EQUALS]=io.kestra.tests.delete&filters[q][EQUALS]=flowId"), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(3);

        HttpClientResponseException flowA = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/flow-a"));
        });
        HttpClientResponseException flowB = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/flow-b"));
        });
        HttpClientResponseException flowC = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/flow-c"));
        });

        assertThat(flowA.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(flowB.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(flowC.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void deleteFlowFlowsByIds() {
        Flow flow = generateFlow("toDelete", "io.kestra.unittest.delete", "a");
        client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), String.class);

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/flows/delete/by-query?filters[namespace][PREFIX]=io.kestra.unittest.delete"));

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
        {
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.disabled/toDelete"));
        });

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void deleteFlowsByIdsShouldDeleteAllGivenFlows() {
        postFlow("byIdsA", "io.kestra.unittest.deletebyids", "a");
        postFlow("byIdsB", "io.kestra.unittest.deletebyids", "b");

        List<IdWithNamespace> ids = List.of(
            new IdWithNamespace("io.kestra.unittest.deletebyids", "byIdsA"),
            new IdWithNamespace("io.kestra.unittest.deletebyids", "byIdsB")
        );

        HttpResponse<BulkResponse> response = client
            .toBlocking()
            .exchange(DELETE("/api/v1/main/flows/delete/by-ids", ids), BulkResponse.class);

        assertThat(response.getBody().get().getCount()).isEqualTo(2);

        assertThrows(HttpClientResponseException.class, () ->
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.deletebyids/byIdsA")));
        assertThrows(HttpClientResponseException.class, () ->
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.deletebyids/byIdsB")));
    }

    @Test
    void deleteFlowsByIdsShouldNotDeleteAnyFlowWhenOneIdIsMissing() {
        postFlow("keepMe", "io.kestra.unittest.deletebyidspartial", "a");

        List<IdWithNamespace> ids = List.of(
            new IdWithNamespace("io.kestra.unittest.deletebyidspartial", "keepMe"),
            new IdWithNamespace("io.kestra.unittest.deletebyidspartial", "doesNotExist")
        );

        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () ->
            client.toBlocking().exchange(DELETE("/api/v1/main/flows/delete/by-ids", ids), BulkResponse.class));

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);

        // The valid flow must survive: the endpoint validates every id up front and mutates
        // nothing when any id in the batch does not exist.
        String flow = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.unittest.deletebyidspartial/keepMe"), String.class);
        assertThat(flow).isNotNull();
    }

    @Test
    void disableEnableFlowsByIdsShouldNotChangeAnyFlowWhenOneIdIsMissing() {
        String namespace = "io.kestra.unittest.disablebyidspartial";
        postFlow("first", namespace, "a");
        postFlow("last", namespace, "b");
        List<IdWithNamespace> ids = List.of(
            new IdWithNamespace(namespace, "first"),
            new IdWithNamespace(namespace, "doesNotExist"),
            new IdWithNamespace(namespace, "last")
        );

        HttpClientResponseException disableException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(POST("/api/v1/main/flows/disable/by-ids", ids), BulkResponse.class)
        );

        assertThat(disableException.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(disableException, ProblemTypes.BULK_VALIDATION_FAILED);
        Problems.assertErrors(disableException)
            .extracting(ProblemError::path)
            .containsExactly("flows[" + namespace + ".doesNotExist]");
        assertThat(isFlowDisabled(namespace, "first")).isFalse();
        assertThat(isFlowDisabled(namespace, "last")).isFalse();

        client.toBlocking().exchange(POST("/api/v1/main/flows/disable/by-ids", List.of(ids.getFirst(), ids.getLast())), BulkResponse.class);

        HttpClientResponseException enableException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(POST("/api/v1/main/flows/enable/by-ids", ids), BulkResponse.class)
        );

        assertThat(enableException.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(enableException, ProblemTypes.BULK_VALIDATION_FAILED);
        assertThat(isFlowDisabled(namespace, "first")).isTrue();
        assertThat(isFlowDisabled(namespace, "last")).isTrue();
    }

    @Test
    void validateShouldRejectASearchableOutputOfAnUnsupportedType() {
        String flow = """
            id: searchable_outputs_validation
            namespace: io.kestra.tests

            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: hello

            outputs:
              - id: orderIds
                type: ARRAY
                value: ["a"]
                searchable: true
              - id: payload
                type: JSON
                value: "{}"
                searchable: true
            """;

        List<ValidateConstraintViolation> body = client.toBlocking()
            .retrieve(POST("/api/v1/main/flows/validate", flow).contentType(MediaType.APPLICATION_YAML), Argument.listOf(ValidateConstraintViolation.class));

        assertThat(body).hasSize(1);
        assertThat(body.getFirst().getConstraints()).contains("The output 'payload' cannot be searchable").doesNotContain("The output 'orderIds'");
    }

    @Test
    void validateFlows() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("flows/validateMultipleValidFlows.yaml");
        String flow = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        String firstFlowSource = flow.split("(?m)^---")[0];
        jdbcFlowRepository.create(GenericFlow.fromYaml("main", firstFlowSource));

        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/validate", flow).contentType(MediaType.APPLICATION_YAML), Argument.listOf(ValidateConstraintViolation.class));

        List<ValidateConstraintViolation> body = response.body();
        assertThat(body.size()).isEqualTo(2);
        // We don't send any revision while the flow already exists so it's outdated
        assertThat(body.getFirst().isOutdated()).isTrue();
        assertThat(body.getFirst().getDeprecationPaths()).hasSize(2);
        assertThat(body.getFirst().getDeprecationPaths()).containsExactlyInAnyOrder("tasks[1]", "tasks[1].additionalProperty");
        assertThat(body.getFirst().getWarnings().size()).isZero();
        assertThat(body.getFirst().getInfos().size()).isZero();
        assertThat(body.get(1).isOutdated()).isFalse();
        assertThat(body.get(1).getDeprecationPaths()).containsExactlyInAnyOrder("tasks[0]", "tasks[0].additionalProperty", "tasks[1]", "tasks[1].additionalProperty");
        assertThat(
            body, everyItem(
                Matchers.hasProperty("errors", Matchers.empty())
            )
        );

        resource = TestsUtils.class.getClassLoader().getResource("flows/validateMultipleInvalidFlows.yaml");
        flow = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate", flow).contentType(MediaType.APPLICATION_YAML), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();
        assertThat(body.size()).isEqualTo(2);
        assertThat(errorLines(body.getFirst())).contains("Unrecognized field \"unknownProp\"");
        // The unknown type is absent from the schema bundle (none in the test env), so even with
        // auto-install enabled it stays a hard constraint.
        assertThat(errorLines(body.get(1))).contains("Invalid type: io.kestra.plugin.core.debug.UnknownTask");
    }

    @Test
    void shouldReturnFullInvalidInputTypeDetailWhenValidatingFlow() {
        String source = """
            id: invalid-input-type
            namespace: io.kestra.unittest
            inputs:
              - id: enabled
                type: BOOLEAN
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: Hello
            """;

        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/validate", source).contentType(MediaType.APPLICATION_YAML), Argument.listOf(ValidateConstraintViolation.class));

        assertThat(response.body()).singleElement().satisfies(validation ->
        {
            assertThat(validation.getErrors()).singleElement().satisfies(error ->
            {
                assertThat(error.detail())
                    .startsWith("Invalid type: BOOLEAN\nCould not resolve type id 'BOOLEAN'")
                    .contains("known type ids = [", "BOOL,");
                assertThat(error.pointer()).isEqualTo("/inputs/0/type");
                assertThat(error.path()).isEqualTo("inputs[0].type");
            });
        });
    }

    @Test
    void shouldValidateFlowWithWarningsAndInfos() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("flows/warningsAndInfos.yaml");
        String source = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        jdbcFlowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, source));

        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/validate", source).contentType(MediaType.APPLICATION_YAML), Argument.listOf(ValidateConstraintViolation.class));

        List<ValidateConstraintViolation> body = response.body();
        assertThat(body.size()).isEqualTo(1);
        assertThat(body.getFirst().getDeprecationPaths()).hasSize(2);
        assertThat(body.getFirst().getDeprecationPaths().getFirst()).isEqualTo("tasks[0]", "tasks[0].additionalProperty");
        assertThat(body.getFirst().getInfos().size()).isEqualTo(1);
        assertThat(body.getFirst().getInfos().getFirst()).isEqualTo("io.kestra.core.runners.test.task.Alias is replaced by io.kestra.core.runners.test.TaskWithAlias");
    }

    @Test
    void validateFlowsUsingMultipart() throws URISyntaxException, IOException {
        // Load first valid flow file
        URL validResource1 = TestsUtils.class.getClassLoader().getResource("flows/validate/validFlow1.yaml");
        File validFlowFile1 = new File(Objects.requireNonNull(validResource1).toURI());

        // Save first flow to check outdated status
        jdbcFlowRepository.create(GenericFlow.fromYaml("main", Files.readString(validFlowFile1.toPath())));

        // Load second valid flow file
        URL validResource2 = TestsUtils.class.getClassLoader().getResource("flows/validate/validFlow2.yaml");
        File validFlowFile2 = new File(Objects.requireNonNull(validResource2).toURI());

        // Construct request body
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", validFlowFile1.getName(), MediaType.APPLICATION_YAML_TYPE, validFlowFile1)
            .addPart("flows", validFlowFile2.getName(), MediaType.APPLICATION_YAML_TYPE, validFlowFile2)
            .build();

        // Send request
        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking().exchange(
            POST("/api/v1/main/flows/validate", body)
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(ValidateConstraintViolation.class)
        );

        List<ValidateConstraintViolation> violations = response.body();
        assertEquals(2, violations.size());

        // Validate first valid flow
        assertEquals("validFlow1.yaml", violations.getFirst().getFilename());
        // We don't send any revision while the flow already exists so it's outdated
        assertTrue(violations.getFirst().isOutdated());
        assertEquals(2, violations.getFirst().getDeprecationPaths().size());
        assertThat(violations.getFirst().getDeprecationPaths()).containsExactlyInAnyOrder("tasks[1]", "tasks[1].additionalProperty");
        assertTrue(violations.getFirst().getWarnings().isEmpty());
        assertTrue(violations.getFirst().getInfos().isEmpty());

        // Validate second valid flow
        assertEquals("validFlow2.yaml", violations.get(1).getFilename());
        assertFalse(violations.get(1).isOutdated());
        assertEquals(4, violations.get(1).getDeprecationPaths().size());
        assertThat(violations.get(1).getDeprecationPaths()).containsExactlyInAnyOrder("tasks[0]", "tasks[0].additionalProperty", "tasks[1]", "tasks[1].additionalProperty");
        assertTrue(violations.get(1).getWarnings().isEmpty());
        assertTrue(violations.get(1).getInfos().isEmpty());

        assertThat(violations).allSatisfy(violation -> assertThat(violation.getErrors()).isEmpty());
    }

    @Test
    void validateFlowsWithInvalidUsingMultipart() throws URISyntaxException, IOException {
        // Load valid flow file
        URL validResource = TestsUtils.class.getClassLoader().getResource("flows/validate/validFlow1.yaml");
        File validFlowFile = new File(Objects.requireNonNull(validResource).toURI());

        // Save first flow to check outdated status
        jdbcFlowRepository.create(GenericFlow.fromYaml("main", Files.readString(validFlowFile.toPath())));

        // Load invalid flow file
        URL invalidResource = TestsUtils.class.getClassLoader().getResource("flows/validate/invalidFlow1.yaml");
        File invalidFlowFile = new File(Objects.requireNonNull(invalidResource).toURI());

        // Construct request body
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", validFlowFile.getName(), MediaType.APPLICATION_YAML_TYPE, validFlowFile)
            .addPart("flows", invalidFlowFile.getName(), MediaType.APPLICATION_YAML_TYPE, invalidFlowFile)
            .build();

        // Send request
        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking().exchange(
            POST("/api/v1/main/flows/validate", body)
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(ValidateConstraintViolation.class)
        );

        List<ValidateConstraintViolation> violations = response.body();
        assertEquals(2, violations.size());

        // Validate first valid flow
        assertEquals("validFlow1.yaml", violations.getFirst().getFilename());
        // We don't send any revision while the flow already exists so it's outdated
        assertTrue(violations.getFirst().isOutdated());
        assertEquals(2, violations.getFirst().getDeprecationPaths().size());
        assertThat(violations.getFirst().getDeprecationPaths()).containsExactlyInAnyOrder("tasks[1]", "tasks[1].additionalProperty");
        assertTrue(violations.getFirst().getWarnings().isEmpty());
        assertTrue(violations.getFirst().getInfos().isEmpty());

        // An unknown property no longer stops validation, so the rest of the report is still computed
        assertEquals("invalidFlow1.yaml", violations.get(1).getFilename());
        assertFalse(violations.get(1).isOutdated());
        assertThat(violations.get(1).getDeprecationPaths()).isEmpty();
        assertThat(violations.get(1).getWarnings()).isEmpty();
        assertThat(violations.get(1).getInfos()).isEmpty();

        assertThat(violations.getFirst().getErrors()).isEmpty();
        assertThat(errorLines(violations.get(1))).contains("Unrecognized field \"unknownProp\"");
    }

    @Test
    void validateInvalidFlowsUsingMultipart() throws URISyntaxException, IOException {
        // Load first invalid flow file
        URL invalidResource1 = TestsUtils.class.getClassLoader().getResource("flows/validate/invalidFlow1.yaml");
        File invalidFlowFile1 = new File(Objects.requireNonNull(invalidResource1).toURI());

        // Save first flow to check outdated status
        jdbcFlowRepository.create(GenericFlow.fromYaml("main", Files.readString(invalidFlowFile1.toPath())));

        // Load second invalid flow file
        URL invalidResource2 = TestsUtils.class.getClassLoader().getResource("flows/validate/invalidFlow2.yaml");
        File invalidFlowFile2 = new File(Objects.requireNonNull(invalidResource2).toURI());

        // Construct request body
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", invalidFlowFile1.getName(), MediaType.APPLICATION_YAML_TYPE, invalidFlowFile1)
            .addPart("flows", invalidFlowFile2.getName(), MediaType.APPLICATION_YAML_TYPE, invalidFlowFile2)
            .build();

        // Send request
        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking().exchange(
            POST("/api/v1/main/flows/validate", body)
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(ValidateConstraintViolation.class)
        );

        List<ValidateConstraintViolation> violations = response.body();
        assertEquals(2, violations.size());

        // An unknown property no longer stops validation, so the rest of the report is still computed
        assertEquals("invalidFlow1.yaml", violations.getFirst().getFilename());
        assertFalse(violations.getFirst().isOutdated());
        assertThat(violations.getFirst().getDeprecationPaths()).isEmpty();
        assertThat(violations.getFirst().getWarnings()).isEmpty();
        assertThat(violations.getFirst().getInfos()).isEmpty();

        // Second flow references an unknown task type: it is absent from the schema bundle
        // (none in the test env), so even with auto-install enabled it stays a hard constraint.
        assertEquals("invalidFlow2.yaml", violations.get(1).getFilename());
        assertFalse(violations.get(1).isOutdated());
        assertThat(violations.get(1).getDeprecationPaths()).isEmpty();
        assertThat(violations.get(1).getInfos()).isEmpty();

        assertThat(errorLines(violations.getFirst())).contains("Unrecognized field \"unknownProp\"");
        assertThat(errorLines(violations.get(1))).contains("Invalid type: io.kestra.plugin.core.debug.UnknownTask");
    }

    @Test
    void shouldValidateFlowWithWarningsAndInfosUsingMultipart() throws URISyntaxException {
        // Load flow file
        URL resource = TestsUtils.class.getClassLoader().getResource("flows/warningsAndInfos.yaml");
        File flowFile = new File(Objects.requireNonNull(resource).toURI());

        // Construct request body
        MultipartBody body = MultipartBody.builder()
            .addPart("flows", flowFile.getName(), MediaType.APPLICATION_YAML_TYPE, flowFile)
            .build();

        // Send request
        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking().exchange(
            POST("/api/v1/main/flows/validate", body)
                .contentType(MediaType.MULTIPART_FORM_DATA),
            Argument.listOf(ValidateConstraintViolation.class)
        );

        List<ValidateConstraintViolation> violations = response.body();
        assertEquals(1, violations.size());
        assertEquals("warningsAndInfos.yaml", violations.getFirst().getFilename());
        assertEquals(2, violations.getFirst().getDeprecationPaths().size());
        assertEquals("tasks[0]", violations.getFirst().getDeprecationPaths().getFirst());
        assertEquals(1, violations.getFirst().getInfos().size());
        assertEquals("io.kestra.core.runners.test.task.Alias is replaced by io.kestra.core.runners.test.TaskWithAlias", violations.getFirst().getInfos().getFirst());
    }

    @Test
    void commaInSingleLabelsValue() {
        String encodedCommaWithinLabel = URLEncoder.encode("foo,bar", StandardCharsets.UTF_8);

        MutableHttpRequest<Object> searchRequest = HttpRequest
            .GET("/api/v1/main/flows/search?filters[labels][EQUALS][project]=foo,bar");
        assertDoesNotThrow(() -> client.toBlocking().retrieve(searchRequest, PagedResults.class));

        MutableHttpRequest<Object> exportRequest = HttpRequest
            .GET("/api/v1/main/flows/export/by-query?filters[labels][EQUALS][project]=" + encodedCommaWithinLabel);
        assertDoesNotThrow(() -> client.toBlocking().retrieve(exportRequest, byte[].class));

        MutableHttpRequest<List<Object>> deleteRequest = HttpRequest
            .DELETE("/api/v1/main/flows/delete/by-query?filters[labels][EQUALS][project]=" + encodedCommaWithinLabel);
        assertDoesNotThrow(() -> client.toBlocking().retrieve(deleteRequest, BulkResponse.class));

        MutableHttpRequest<List<Object>> disableRequest = HttpRequest
            .POST("/api/v1/main/flows/disable/by-query?filters[labels][EQUALS][project]=" + encodedCommaWithinLabel, List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(disableRequest, BulkResponse.class));

        MutableHttpRequest<List<Object>> enableRequest = HttpRequest
            .POST("/api/v1/main/flows/enable/by-query?filters[labels][EQUALS][project]=" + encodedCommaWithinLabel, List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(enableRequest, BulkResponse.class));
    }

    @Test
    void commaInOneOfMultiLabels() {

        Flow flow = generateFlow(TEST_NAMESPACE, "a").toBuilder().labels(List.of(new Label("project", "foo,bar"), new Label("status", "test"))).build();

        client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML), String.class);

        var flows = client.toBlocking()
            .retrieve(GET("/api/v1/main/flows/search?filters[labels][EQUALS][project]=foo,bar" + "&filters[labels][EQUALS][status]=test"), Argument.of(PagedResults.class, Flow.class));
        assertThat(flows.getTotal()).isEqualTo(1L);
    }

    @Test
    void labelsEqualsWithoutKeyReturnsBadRequestNotServerError() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/main/flows/search?filters[labels][EQUALS]=x"), Argument.of(PagedResults.class, Flow.class))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @Test
    void validateTask() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("tasks/validTask.json");

        String task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/validate/task", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        List<ValidateConstraintViolation> body = response.body();
        assertThat(body.size()).isEqualTo(1);
        assertThat(
            body, everyItem(
                Matchers.hasProperty("errors", Matchers.empty())
            )
        );

        resource = TestsUtils.class.getClassLoader().getResource("tasks/invalidTaskUnknownType.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/task", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("Invalid type: io.kestra.plugin.core.debug.UnknownTask");
        assertThat(body.get(0).getErrors())
            .extracting(ValidationError::detail)
            .containsExactly("Invalid type: io.kestra.plugin.core.debug.UnknownTask");

        resource = TestsUtils.class.getClassLoader().getResource("tasks/invalidTaskUnknownProp.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/task", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("Unrecognized field \"unknownProp\"");

        resource = TestsUtils.class.getClassLoader().getResource("tasks/invalidTaskMissingProp.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/task", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("message: must not be null");
        assertThat(body.get(0).getErrors())
            .extracting(ValidationError::detail, ValidationError::pointer)
            .containsExactly(tuple("must not be null", "/message"));
    }

    @Test
    void validateTrigger() throws IOException {
        URL resource = TestsUtils.class.getClassLoader().getResource("triggers/validTrigger.json");

        String task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        HttpResponse<List<ValidateConstraintViolation>> response = client.toBlocking()
            .exchange(POST("/api/v1/main/flows/validate/trigger", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        List<ValidateConstraintViolation> body = response.body();
        assertThat(body.size()).isEqualTo(1);
        assertThat(
            body, everyItem(
                Matchers.hasProperty("errors", Matchers.empty())
            )
        );

        resource = TestsUtils.class.getClassLoader().getResource("triggers/invalidTriggerUnknownType.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/trigger", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("Invalid type: io.kestra.plugin.core.debug.UnknownTrigger");

        resource = TestsUtils.class.getClassLoader().getResource("triggers/invalidTriggerUnknownProp.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/trigger", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("Unrecognized field \"unknownProp\"");

        resource = TestsUtils.class.getClassLoader().getResource("triggers/invalidTriggerMissingProp.json");
        task = Files.readString(Path.of(Objects.requireNonNull(resource).getPath()), Charset.defaultCharset());

        response = client.toBlocking().exchange(POST("/api/v1/main/flows/validate/trigger", task).contentType(MediaType.APPLICATION_JSON), Argument.listOf(ValidateConstraintViolation.class));

        body = response.body();

        assertThat(body.size()).isEqualTo(1);
        assertThat(errorLines(body.get(0))).contains("cron: must not be null");
    }

    @Test
    void dependencies() {
        flowTopologyRepository.save(createSimpleFlowTopology("flow-a", "flow-b"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-b", "flow-c"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-c", "flow-d"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-d", "flow-e"));

        FlowTopologyGraph result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-a/dependencies"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(2);
        assertThat(result.getEdges().size()).isEqualTo(1);
        assertThat(result.getNodes()).extracting(node -> node.getId()).contains("flow-a", "flow-b");
        assertThat(result.getEdges()).extracting(edge -> edge.getSource()).contains("flow-a");
        assertThat(result.getEdges()).extracting(edge -> edge.getTarget()).contains("flow-b");

        result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-a/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);
        assertThat(result.getNodes()).extracting(node -> node.getId()).contains("flow-a", "flow-b", "flow-c", "flow-d", "flow-e");
        assertThat(result.getEdges()).extracting(edge -> edge.getSource()).contains("flow-a", "flow-b", "flow-c", "flow-d");
        assertThat(result.getEdges()).extracting(edge -> edge.getTarget()).contains("flow-b", "flow-c", "flow-d", "flow-e");
    }

    @Test
    void shouldIncludeUpstreamDependencies() {
        flowTopologyRepository.save(createSimpleFlowTopology("flow-a", "flow-b"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-a", "flow-c"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-c", "flow-d"));
        flowTopologyRepository.save(createSimpleFlowTopology("flow-b", "flow-e"));

        FlowTopologyGraph result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-a/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);
        assertThat(result.getNodes()).extracting(node -> node.getId()).contains("flow-a", "flow-b", "flow-c", "flow-d", "flow-e");
        assertThat(result.getEdges()).extracting(edge -> edge.getSource()).contains("flow-c", "flow-a", "flow-b", "flow-a");
        assertThat(result.getEdges()).extracting(edge -> edge.getTarget()).contains("flow-b", "flow-c", "flow-d", "flow-e");

        // check that each subnode include all upstream dependencies
        result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-b/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);

        result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-c/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);

        result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-d/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);

        result = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/io.kestra.tests/flow-e/dependencies?expandAll=true"), FlowTopologyGraph.class);
        assertThat(result.getNodes().size()).isEqualTo(5);
        assertThat(result.getEdges().size()).isEqualTo(4);
    }

    @Test
    void exportFlows() {
        Flow f1 = generateFlow("flow_export_1", "io.kestra.export", "a");
        Flow f2 = generateFlow("flow_export_2", "io.kestra.export", "b");

        client.toBlocking().retrieve(
            HttpRequest.POST(FLOW_PATH, f1.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );
        client.toBlocking().retrieve(
            HttpRequest.POST(FLOW_PATH, f2.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );

        HttpResponse<byte[]> response = client.toBlocking().exchange(
            HttpRequest.GET(FLOW_PATH + "/export/by-query/csv"),
            byte[].class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getHeaders().get("Content-Disposition")).contains("attachment; filename=flows.csv");

        String csv = new String(response.body());
        assertThat(csv).contains("id");
        assertThat(csv).contains(f1.getId());
        assertThat(csv).contains(f2.getId());
        assertThat(csv).doesNotContain("tenantId");
    }

    @Test
    void findFlowRevisions() {
        String flowId = IdUtils.create();

        Flow flow = generateFlow(flowId, TEST_NAMESPACE, "a");
        Flow result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE), Flow.class);
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(1);

        flow = generateFlow(flowId, TEST_NAMESPACE, "b");
        result = client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId(), flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(2);

        client.toBlocking().exchange(DELETE("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId()));

        result = client.toBlocking().retrieve(POST("/api/v1/main/flows", flow.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE), Flow.class);
        assertThat(result.getId()).isEqualTo(flow.getId());
        assertThat(result.getRevision()).isEqualTo(4);

        List<Flow> revisions = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "/revisions"),
            Argument.listOf(Flow.class)
        );
        assertThat(revisions).hasSize(3);

        revisions = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "/revisions?allowDelete=true"),
            Argument.listOf(Flow.class)
        );
        assertThat(revisions).hasSize(4);

        revisions = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/" + flow.getNamespace() + "/" + flow.getId() + "/revisions?allowDelete=false"),
            Argument.listOf(Flow.class)
        );
        assertThat(revisions).hasSize(3);
        assertThat(revisions.get(0).getRevision()).isEqualTo(1);
        assertThat(revisions.get(1).getRevision()).isEqualTo(2);
        assertThat(revisions.get(2).getRevision()).isEqualTo(4);
    }

    @SuppressWarnings("unchecked")
    @Test
    void expressions() {
        // Given
        String flowYaml = """
            id: test-expressions
            namespace: io.kestra.tests
            inputs:
              - id: myInput
                type: STRING
            variables:
              myVar: hello
            tasks:
              - id: t1
                type: io.kestra.plugin.core.debug.Return
                format: first
              - id: t2
                type: io.kestra.plugin.core.log.Log
                message: "{{ outputs.t1.value }}"
            """;

        // When
        @SuppressWarnings("unchecked")
        Map<String, List<String>> result = (Map<String, List<String>>) (Map<?, ?>) client.toBlocking().retrieve(
            HttpRequest.POST(FLOW_PATH + "/expressions", flowYaml)
                .contentType("application/x-yaml"),
            Argument.mapOf(String.class, List.class)
        );

        // Then — JSON keys are camelCase ExpressionCategory.key() values
        assertThat(result).isNotNull();
        assertThat(result).containsKeys(
            "taskOutputs", "executionContext", "inputs", "variables",
            "filters", "functions"
        );
        assertThat(result.get("inputs")).contains("inputs.myInput");
        assertThat(result.get("variables")).contains("vars.myVar");
        assertThat(result.get("executionContext")).contains("flow.id", "execution.id");
        assertThat(result.get("taskOutputs")).anyMatch(e -> e.toString().startsWith("outputs.t1."));
        assertThat(result.get("filters")).isNotEmpty();
        assertThat(result.get("functions")).isNotEmpty();
    }

    @SuppressWarnings("unchecked")
    @Test
    void expressionsWithTaskIdFilter() {
        // Given
        String flowYaml = """
            id: test-expressions-filter
            namespace: io.kestra.tests
            tasks:
              - id: t1
                type: io.kestra.plugin.core.debug.Return
                format: first
              - id: t2
                type: io.kestra.plugin.core.debug.Return
                format: second
            """;

        // When
        @SuppressWarnings("unchecked")
        Map<String, List<String>> result = (Map<String, List<String>>) (Map<?, ?>) client.toBlocking().retrieve(
            HttpRequest.POST(FLOW_PATH + "/expressions?taskId=t2", flowYaml)
                .contentType("application/x-yaml"),
            Argument.mapOf(String.class, List.class)
        );

        // Then — only t1 outputs should be present, not t2
        List<?> outputs = result.get("taskOutputs");
        assertThat(outputs).anyMatch(e -> e.toString().startsWith("outputs.t1."));
        assertThat(outputs).noneMatch(e -> e.toString().startsWith("outputs.t2."));
    }

    @Test
    void expressionsWithInvalidYaml() {
        // Given — invalid YAML that cannot be parsed as a flow
        String invalidYaml = "this is not valid flow yaml: [[[";

        // When / Then — YAML parse errors are wrapped as ConstraintViolationException → 422
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST(FLOW_PATH + "/expressions", invalidYaml)
                    .contentType("application/x-yaml"),
                Argument.mapOf(String.class, List.class)
            )
        );
        assertEquals(UNPROCESSABLE_ENTITY, exception.getStatus());
    }

    @Test
    void listDeprecated() {
        // Given
        String flowId = "test-deprecated";
        String namespace = "io.kestra.unittest";
        String flowYaml = """
            id: %s
            namespace: %s
            tasks:
              - id: t1
                type: io.kestra.core.runners.test.task.Alias
                message: hello
            """.formatted(flowId, namespace);
        client.toBlocking().retrieve(
            POST("/api/v1/main/flows/", flowYaml).contentType(MediaType.APPLICATION_YAML),
            String.class
        );

        // When
        List<FlowController.FlowWithDeprecatedTasks> result = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/deprecated"),
            Argument.listOf(FlowController.FlowWithDeprecatedTasks.class)
        );

        assertThat(result).hasSizeGreaterThan(1);
        FlowController.FlowWithDeprecatedTasks flowResult = result.stream().filter(f -> f.flowId().equals(flowId) && f.namespace().equals(namespace)).findFirst().orElseThrow();
        assertThat(flowResult.flowId()).isEqualTo(flowId);
        assertThat(flowResult.namespace()).isEqualTo(namespace);
        assertThat(flowResult.deprecatedTasks()).hasSize(1);
        assertThat(flowResult.deprecatedTasks().getFirst().taskType()).isEqualTo("io.kestra.core.runners.test.task.Alias");
        assertThat(flowResult.deprecatedTasks().getFirst().replacement()).isEqualTo("io.kestra.core.runners.test.TaskWithAlias");

        // Test namespace filter — matching namespace returns the flow
        List<FlowController.FlowWithDeprecatedTasks> filtered = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/deprecated?namespace=" + namespace),
            Argument.listOf(FlowController.FlowWithDeprecatedTasks.class)
        );
        assertThat(filtered).hasSize(1);

        // Test namespace filter — non-matching namespace returns nothing
        List<FlowController.FlowWithDeprecatedTasks> empty = client.toBlocking().retrieve(
            GET("/api/v1/main/flows/deprecated?namespace=io.kestra.other"),
            Argument.listOf(FlowController.FlowWithDeprecatedTasks.class)
        );
        assertThat(empty).isEmpty();
    }

    private Flow generateFlow(String namespace, String inputName) {
        return generateFlow(IdUtils.create(), namespace, inputName);
    }

    private Flow generateFlow(String friendlyId, String namespace, String inputName) {
        return Flow.builder()
            .id(friendlyId)
            .namespace(namespace)
            .inputs(ImmutableList.of(StringInput.builder().type(Type.STRING).id(inputName).build()))
            .tasks(Collections.singletonList(generateTask("test", "test")))
            .build();
    }

    private Flow generateFlowWithFlowable(String friendlyId, String namespace, String format) {
        return Flow.builder()
            .id(friendlyId)
            .namespace(namespace)
            .tasks(
                Collections.singletonList(
                    Sequential.builder()
                        .id("seq")
                        .type(Sequential.class.getName())
                        .tasks(
                            Arrays.asList(
                                generateTask("test1", "test"),
                                generateTask("test2", format)
                            )
                        )
                        .build()
                )
            )
            .build();
    }

    private Task generateTask(String id, String format) {
        return Return.builder()
            .id(id)
            .type(Return.class.getName())
            .format(Property.ofValue(format))
            .build();
    }

    private Flow parseFlow(String flow) {
        return YamlParser.parse(flow, Flow.class);
    }

    private String generateFlowAsString(String id, String namespace, String format) {
        return """
            id: %s
            # Comment i added
            namespace: %s
            inputs:
              - id: %s
                type: STRING
            tasks:
              - id: test
                type: io.kestra.plugin.core.debug.Return
                format: test
            disabled: false
            deleted: false
            """.formatted(id, namespace, format);
    }

    private String generateFlowAsString(String namespace, String format) {
        return generateFlowAsString(IdUtils.create(), namespace, format);

    }

    private String generateInvalidFlowAsString(String id, String namespace) {
        return """
            id: %s
            # Comment i added
            namespace: %s
            tasks:
              - id: test
                type: io.kestra.plugin.core.debug.Invalid
                format: test
            disabled: false
            deleted: false
            """.formatted(id, namespace);
    }

    private String generateInvalidFlowAsStringForStrictParsing1(String id, String namespace) {
        return """
            id: %s
            namespace: %s

            tasks:
              - id: updateTargetTable
                type: io.kestra.plugin.core.log.Log
                message: "Test"

            triggers:
              - id: dailyEvery1Hour
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "10 */1 * * *"
                recoverMissedSchedules: LAST
                # 'mergeMethod' is not a trigger property
                mergeMethod: "{{ now().hour == 0 ? 3 : 2 }}"\s
            """.formatted(id, namespace);
    }

    private String generateInvalidFlowAsStringForStrictParsing2(String id, String namespace) {
        return """
            id: %s
            namespace: %s
            tasks:
                - id: download
                  type: io.kestra.plugin.core.http.Download
                  # Missing uri property for Download
            """.formatted(id, namespace);
    }

    private String postFlow(String friendlyId, String namespace, String format) {
        return client.toBlocking().retrieve(
            POST("/api/v1/main/flows", generateFlow(friendlyId, namespace, format).sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML),
            String.class
        );
    }

    private boolean isFlowDisabled(String namespace, String id) {
        return parseFlow(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/flows/" + namespace + "/" + id), String.class)).isDisabled();
    }

    protected FlowTopology createSimpleFlowTopology(String flowA, String flowB) {
        return FlowTopology.builder()
            .relation(FlowRelation.FLOW_TASK)
            .source(
                FlowNode.builder()
                    .id(flowA)
                    .namespace("io.kestra.tests")
                    .tenantId("main")
                    .uid(flowA)
                    .build()
            )
            .destination(
                FlowNode.builder()
                    .id(flowB)
                    .namespace("io.kestra.tests")
                    .tenantId("main")
                    .uid(flowB)
                    .build()
            )
            .build();
    }

    private static String errorLines(ValidateConstraintViolation violation) {
        return violation.getErrors().stream().map(ValidationError::toLine).collect(Collectors.joining("\n"));
    }
}
