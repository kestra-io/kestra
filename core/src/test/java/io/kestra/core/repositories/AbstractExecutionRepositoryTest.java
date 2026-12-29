package io.kestra.core.repositories;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.event.Level;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.contexts.configuration.SystemFlowsConfiguration;
import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.models.Label;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Field;
import io.kestra.core.models.QueryFilter.Logical;
import io.kestra.core.models.QueryFilter.Op;
import io.kestra.core.models.dashboards.AggregationType;
import io.kestra.core.models.dashboards.ChartQuery;
import io.kestra.core.models.dashboards.ColumnDescriptor;
import io.kestra.core.models.dashboards.filters.EqualTo;
import io.kestra.core.models.dashboards.filters.GreaterThan;
import io.kestra.core.models.dashboards.filters.In;
import io.kestra.core.models.dashboards.filters.Or;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.State.Type;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.model.NotificationItem;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.repositories.ExecutionRepositoryInterface.ChildFilter;
import io.kestra.core.repositories.ExecutionRepositoryInterface.DateFilter;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.dashboard.data.Executions;
import io.kestra.plugin.core.dashboard.data.ExecutionsKPI;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;

import static io.kestra.core.models.flows.FlowScope.SYSTEM;
import static io.kestra.core.models.flows.FlowScope.USER;
import static java.time.temporal.ChronoUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

@MicronautTest
public abstract class AbstractExecutionRepositoryTest {
    public static final String NAMESPACE = "io.kestra.unittest";
    public static final String FLOW = "full";

    @Inject
    protected ExecutionRepositoryInterface executionRepository;

    @Inject
    protected NotificationItemRepositoryInterface notificationItemRepository;

    public static Execution.ExecutionBuilder builder(String tenantId, State.Type state, String flowId) {
        return builder(tenantId, state, flowId, NAMESPACE);
    }

    public static Execution.ExecutionBuilder builder(String tenantId, State.Type state, String flowId, String namespace) {
        State finalState = randomDuration(state);

        Execution.ExecutionBuilder execution = Execution.builder()
            .id(IdUtils.create())
            .namespace(namespace)
            .tenantId(tenantId)
            .flowId(flowId == null ? FLOW : flowId)
            .flowRevision(1)
            .kind(ExecutionKind.NORMAL)
            .state(finalState);

        List<TaskRun> taskRuns = Arrays.asList(
            TaskRun.of(
                execution.build(), ResolvedTask.of(
                    Return.builder().id("first").type(Return.class.getName()).format(Property.ofValue("test")).build()
                )
            )
                .withState(State.Type.SUCCESS),
            spyTaskRun(
                TaskRun.of(
                    execution.build(), ResolvedTask.of(
                        Return.builder().id("second").type(Return.class.getName()).format(Property.ofValue("test")).build()
                    )
                )
                    .withState(state),
                state
            ),
            TaskRun.of(
                execution.build(), ResolvedTask.of(
                    Return.builder().id("third").type(Return.class.getName()).format(Property.ofValue("test")).build()
                )
            ).withState(state)
        );

        if (flowId == null) {
            return execution.taskRunList(List.of(taskRuns.getFirst(), taskRuns.get(1), taskRuns.get(2)));
        }

        return execution.taskRunList(List.of(taskRuns.getFirst(), taskRuns.get(1)));
    }

    static TaskRun spyTaskRun(TaskRun taskRun, State.Type state) {
        TaskRun spy = spy(taskRun);

        doReturn(randomDuration(state))
            .when(spy)
            .getState();

        return spy;
    }

    static State randomDuration(State.Type state) {
        State finalState = new State();

        finalState = spy(
            finalState
                .withState(state != null ? state : State.Type.SUCCESS)
        );

        Random rand = new Random();
        doReturn(Optional.of(Duration.ofSeconds(rand.nextInt(150))))
            .when(finalState)
            .getDuration();

        return finalState;
    }

    protected void inject(String tenantId) {
        inject(tenantId, null);
    }

    protected void inject(String tenantId, String executionTriggerId) {
        ExecutionTrigger executionTrigger = null;

        if (executionTriggerId != null) {
            executionTrigger = ExecutionTrigger.builder()
                .variables(Map.of("executionId", executionTriggerId))
                .build();
        }

        executionRepository.save(
            builder(tenantId, State.Type.RUNNING, null)
                .labels(
                    List.of(
                        new Label("key", "value"),
                        new Label("key2", "value2")
                    )
                )
                .trigger(executionTrigger)
                .build()
        );
        for (int i = 1; i < 28; i++) {
            executionRepository.save(
                builder(
                    tenantId,
                    i < 5 ? State.Type.RUNNING : (i < 8 ? State.Type.FAILED : State.Type.SUCCESS),
                    i < 15 ? null : "second"
                ).trigger(executionTrigger).build()
            );
        }

        // add a NORMAL kind execution, it should be fetched correctly
        executionRepository.save(
            builder(
                tenantId,
                State.Type.SUCCESS,
                null
            )
                .trigger(executionTrigger)
                .kind(ExecutionKind.NORMAL)
                .build()
        );

        // add a test execution, this should be ignored in search & statistics
        executionRepository.save(
            builder(
                tenantId,
                State.Type.SUCCESS,
                null
            )
                .trigger(executionTrigger)
                .kind(ExecutionKind.TEST)
                .build()
        );
    }

    @ParameterizedTest
    @MethodSource("filterCombinations")
    void should_find_all(QueryFilter filter, int expectedSize) {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant, "executionTriggerId");

        ArrayListTotal<Execution> entries = executionRepository.find(Pageable.UNPAGED, tenant, List.of(filter));

        assertThat(entries).hasSize(expectedSize);
    }

    static Stream<Arguments> filterCombinations() {
        return Stream.of(
            Arguments.of(QueryFilter.builder().field(Field.QUERY).value("unittest").operation(Op.EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.QUERY).value("unused").operation(Op.NOT_EQUALS).build(), 29),

            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(USER).operation(Op.EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(SYSTEM).operation(Op.NOT_EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(USER)).operation(Op.IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(SYSTEM)).operation(Op.IN).build(), 0),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(USER, SYSTEM)).operation(Op.IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(USER)).operation(Op.NOT_IN).build(), 0),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(SYSTEM)).operation(Op.NOT_IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.SCOPE).value(List.of(USER, SYSTEM)).operation(Op.NOT_IN).build(), 0),

            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("io.kestra.unittest").operation(Op.EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("not.this.one").operation(Op.NOT_EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("o.kestra.unittes").operation(Op.CONTAINS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("io.kestra.uni").operation(Op.STARTS_WITH).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("o.kestra.unittest").operation(Op.ENDS_WITH).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("io\\.kestra\\.unittest").operation(Op.REGEX).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value(List.of("io.kestra.unittest", "unused")).operation(Op.IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value(List.of("unused.first", "unused.second")).operation(Op.NOT_IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.NAMESPACE).value("io.kestra").operation(Op.PREFIX).build(), 29),

            Arguments.of(QueryFilter.builder().field(Field.KIND).value(ExecutionKind.NORMAL).operation(Op.EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.KIND).value(ExecutionKind.TEST).operation(Op.NOT_EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.KIND).value(List.of(ExecutionKind.NORMAL, ExecutionKind.PLAYGROUND)).operation(Op.IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.KIND).value(List.of(ExecutionKind.PLAYGROUND, ExecutionKind.TEST)).operation(Op.NOT_IN).build(), 29),

            Arguments.of(QueryFilter.builder().field(Field.LABELS).value(Map.of("key", "value")).operation(Op.EQUALS).build(), 1),
            Arguments.of(QueryFilter.builder().field(Field.LABELS).value(Map.of("key", "unknown")).operation(Op.NOT_EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.LABELS).value(Map.of("key", "value", "key2", "value2")).operation(Op.IN).build(), 1),
            Arguments.of(QueryFilter.builder().field(Field.LABELS).value(Map.of("key1", "value1")).operation(Op.NOT_IN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.LABELS).value("value").operation(Op.CONTAINS).build(), 1),

            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value(FLOW).operation(Op.EQUALS).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value(FLOW).operation(Op.NOT_EQUALS).build(), 13),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value("ul").operation(Op.CONTAINS).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value("ful").operation(Op.STARTS_WITH).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value("ull").operation(Op.ENDS_WITH).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value("[ful]{4}").operation(Op.REGEX).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value(List.of(FLOW, "other")).operation(Op.IN).build(), 16),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value(List.of(FLOW, "other2")).operation(Op.NOT_IN).build(), 13),
            Arguments.of(QueryFilter.builder().field(Field.FLOW_ID).value(FLOW).operation(Op.PREFIX).build(), 16),

            Arguments.of(QueryFilter.builder().field(Field.START_DATE).value(ZonedDateTime.now().minusMinutes(1)).operation(Op.GREATER_THAN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.END_DATE).value(ZonedDateTime.now().plusMinutes(1)).operation(Op.LESS_THAN).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.STATE).value(Type.RUNNING).operation(Op.EQUALS).build(), 5),
            Arguments.of(QueryFilter.builder().field(Field.TRIGGER_EXECUTION_ID).value("executionTriggerId").operation(Op.EQUALS).build(), 29),

            Arguments.of(QueryFilter.builder().field(Field.CHILD_FILTER).value(ChildFilter.CHILD).operation(Op.EQUALS).build(), 29),
            Arguments.of(QueryFilter.builder().field(Field.CHILD_FILTER).value(ChildFilter.CHILD).operation(Op.NOT_EQUALS).build(), 0)
        );
    }

    @Test
    void should_find_executions_by_id_filter() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution first = executionRepository.save(builder(tenant, State.Type.SUCCESS, null).build());
        Execution second = executionRepository.save(builder(tenant, State.Type.SUCCESS, null).build());
        Execution third = executionRepository.save(builder(tenant, State.Type.SUCCESS, null).build());

        var in = executionRepository.find(Pageable.UNPAGED, tenant, List.of(QueryFilter.builder().field(Field.ID).operation(Op.IN).value(List.of(first.getId(), second.getId())).build()));
        var notIn = executionRepository.find(Pageable.UNPAGED, tenant, List.of(QueryFilter.builder().field(Field.ID).operation(Op.NOT_IN).value(List.of(first.getId(), second.getId())).build()));
        var emptyIn = executionRepository.find(Pageable.UNPAGED, tenant, List.of(QueryFilter.builder().field(Field.ID).operation(Op.IN).value(List.of()).build()));
        var emptyNotIn = executionRepository.find(Pageable.UNPAGED, tenant, List.of(QueryFilter.builder().field(Field.ID).operation(Op.NOT_IN).value(List.of()).build()));

        assertThat(in).extracting(Execution::getId).containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(notIn).extracting(Execution::getId).containsExactly(third.getId());
        assertThat(emptyIn).isEmpty();
        assertThat(emptyNotIn).hasSize(3);
    }

    @ParameterizedTest
    @MethodSource("complexFilterCombinations")
    void should_find_all_with_complex_filters(String description, List<QueryFilter> filters, int expectedSize) {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        ArrayListTotal<Execution> entries = executionRepository.find(Pageable.UNPAGED, tenant, filters);

        assertThat(entries).as(description).hasSize(expectedSize);
    }

    static Stream<Arguments> complexFilterCombinations() {
        QueryFilter runningState = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value(Type.RUNNING).build();
        QueryFilter failedState = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value(Type.FAILED).build();
        QueryFilter successState = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value(Type.SUCCESS).build();
        QueryFilter flowFull = QueryFilter.builder().field(Field.FLOW_ID).operation(Op.EQUALS).value(FLOW).build();
        QueryFilter flowSecond = QueryFilter.builder().field(Field.FLOW_ID).operation(Op.EQUALS).value("second").build();
        QueryFilter namespaceEq = QueryFilter.builder().field(Field.NAMESPACE).operation(Op.EQUALS).value(NAMESPACE).build();

        return Stream.of(
            // OR at root: state = RUNNING OR state = FAILED -> 5 + 3 = 8
            Arguments.of(
                "RUNNING OR FAILED",
                List.of(
                    QueryFilter.builder()
                        .logical(Logical.OR)
                        .children(List.of(runningState, failedState))
                        .build()
                ),
                8
            ),

            // (state=RUNNING AND flow=full) OR (state=SUCCESS AND flow=second) -> 5 + 13 = 18
            Arguments.of(
                "(RUNNING AND flow=full) OR (SUCCESS AND flow=second)",
                List.of(
                    QueryFilter.builder()
                        .logical(Logical.OR)
                        .children(
                            List.of(
                                QueryFilter.builder()
                                    .logical(Logical.AND)
                                    .children(List.of(runningState, flowFull))
                                    .build(),
                                QueryFilter.builder()
                                    .logical(Logical.AND)
                                    .children(List.of(successState, flowSecond))
                                    .build()
                            )
                        )
                        .build()
                ),
                18
            ),

            // Mixed root: namespace=X (global AND) + (RUNNING OR FAILED) -> 8
            Arguments.of(
                "namespace AND (RUNNING OR FAILED)",
                List.of(
                    namespaceEq,
                    QueryFilter.builder()
                        .logical(Logical.OR)
                        .children(List.of(runningState, failedState))
                        .build()
                ),
                8
            ),

            // 3-way OR with mixed leaves and AND children:
            // (RUNNING AND flow=full) OR FAILED OR (SUCCESS AND flow=second) -> 5 + 3 + 13 = 21
            Arguments.of(
                "(RUNNING AND flow=full) OR FAILED OR (SUCCESS AND flow=second)",
                List.of(
                    QueryFilter.builder()
                        .logical(Logical.OR)
                        .children(
                            List.of(
                                QueryFilter.builder()
                                    .logical(Logical.AND)
                                    .children(List.of(runningState, flowFull))
                                    .build(),
                                failedState,
                                QueryFilter.builder()
                                    .logical(Logical.AND)
                                    .children(List.of(successState, flowSecond))
                                    .build()
                            )
                        )
                        .build()
                ),
                21
            ),

            // Deeply nested OR-in-AND-in-OR: namespace AND ((RUNNING AND flow=full) OR FAILED) -> 5 + 3 = 8
            Arguments.of(
                "namespace AND ((RUNNING AND flow=full) OR FAILED)",
                List.of(
                    namespaceEq,
                    QueryFilter.builder()
                        .logical(Logical.OR)
                        .children(
                            List.of(
                                QueryFilter.builder()
                                    .logical(Logical.AND)
                                    .children(List.of(runningState, flowFull))
                                    .build(),
                                failedState
                            )
                        )
                        .build()
                ),
                8
            ),

            // Single-child AND wrapper -> behaves identically to the leaf -> 5
            Arguments.of(
                "AND wrapper containing only RUNNING",
                List.of(
                    QueryFilter.builder()
                        .logical(Logical.AND)
                        .children(List.of(runningState))
                        .build()
                ),
                5
            )
        );
    }

    @ParameterizedTest
    @MethodSource("errorFilterCombinations")
    void should_fail_to_find_all(QueryFilter filter) {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        assertThrows(InvalidQueryFiltersException.class, () -> executionRepository.find(Pageable.UNPAGED, tenant, List.of(filter)));
    }

    static Stream<QueryFilter> errorFilterCombinations() {
        return Stream.of(
            QueryFilter.builder().field(Field.TIME_RANGE).value("test").operation(Op.EQUALS).build(),
            QueryFilter.builder().field(Field.EXECUTION_ID).value("test").operation(Op.EQUALS).build(),
            QueryFilter.builder().field(Field.WORKER_ID).value("test").operation(Op.EQUALS).build(),
            QueryFilter.builder().field(Field.LEVEL).value(Level.DEBUG).operation(Op.GREATER_THAN_OR_EQUAL_TO).build()
        );
    }

    private NotificationItem notificationItem(String operationId, String resourceId, String tenantId) {
        return notificationItem(operationId, resourceId, tenantId, NotificationItemOutcome.PENDING);
    }

    private NotificationItem notificationItem(String operationId, String resourceId, String tenantId, NotificationItemOutcome outcome) {
        return NotificationItem.builder()
            .operationId(operationId)
            .tenantId(tenantId)
            .resourceId(resourceId)
            .outcome(outcome)
            .updated(Instant.now())
            .build();
    }

    @Test
    void shouldFilterExecutionsByOperationId() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution matching = executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());
        executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());

        String operationId = TestsUtils.randomString(this.getClass().getSimpleName());
        notificationItemRepository.create(List.of(notificationItem(operationId, matching.getId(), tenant)));

        QueryFilter filter = QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value(operationId).build();
        ArrayListTotal<Execution> entries = executionRepository.find(Pageable.UNPAGED, tenant, List.of(filter));

        assertThat(entries).extracting(Execution::getId).containsExactly(matching.getId());
    }

    @Test
    void shouldFilterExecutionsByOperationIdAndOperationOutcome() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution failed = executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());
        Execution succeeded = executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());

        String operationId = TestsUtils.randomString(this.getClass().getSimpleName());
        notificationItemRepository.create(
            List.of(
                notificationItem(operationId, failed.getId(), tenant, NotificationItemOutcome.FAILED),
                notificationItem(operationId, succeeded.getId(), tenant, NotificationItemOutcome.SUCCEEDED)
            )
        );

        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value(operationId).build(),
            QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value(NotificationItemOutcome.FAILED.name()).build()
        );
        ArrayListTotal<Execution> entries = executionRepository.find(Pageable.UNPAGED, tenant, filters);

        assertThat(entries).extracting(Execution::getId).containsExactly(failed.getId());
    }

    @Test
    void shouldRejectOperationOutcomeFilterWithoutOperationId() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        QueryFilter filter = QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value(NotificationItemOutcome.FAILED.name()).build();

        assertThrows(InvalidQueryFiltersException.class, () -> executionRepository.find(Pageable.UNPAGED, tenant, List.of(filter)));
    }

    @Test
    void shouldFilterExecutionsByOperationIdAndOperationOutcomeOnTheSameOperation() {
        // Given an execution that SUCCEEDED under operation A and separately FAILED under a later operation B
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution execution = executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());

        String operationA = TestsUtils.randomString(this.getClass().getSimpleName() + "-a");
        String operationB = TestsUtils.randomString(this.getClass().getSimpleName() + "-b");
        notificationItemRepository.create(List.of(notificationItem(operationA, execution.getId(), tenant, NotificationItemOutcome.SUCCEEDED)));
        notificationItemRepository.create(List.of(notificationItem(operationB, execution.getId(), tenant, NotificationItemOutcome.FAILED)));

        // When filtering for "failed in operation A" — a combination that doesn't exist on any single row
        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value(operationA).build(),
            QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value(NotificationItemOutcome.FAILED.name()).build()
        );

        // Then it must not match, proving the two predicates are evaluated against the same notification_items row
        assertThat(executionRepository.find(Pageable.UNPAGED, tenant, filters)).isEmpty();

        // And filtering for "failed in operation B" does match
        List<QueryFilter> matchingFilters = List.of(
            QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value(operationB).build(),
            QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value(NotificationItemOutcome.FAILED.name()).build()
        );
        assertThat(executionRepository.find(Pageable.UNPAGED, tenant, matchingFilters))
            .extracting(Execution::getId)
            .containsExactly(execution.getId());
    }

    @Test
    void shouldReturnEmptyWhenOperationIdIsUnknown() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW).build());

        QueryFilter filter = QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value("unknown-operation-id").build();

        assertThat(executionRepository.find(Pageable.UNPAGED, tenant, List.of(filter))).isEmpty();
    }

    @Test
    void givenSeededExecutions_whenFindDistinctFieldValuesWithoutFilters_thenReturnsAllDistinctValues() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(tenant, Field.FLOW_ID, null, Pageable.from(0, 100));

        // Then — inject() seeds executions with two flow ids: FLOW ("full") and "second"
        assertThat(ids).containsExactlyInAnyOrder(FLOW, "second");
    }

    @Test
    void givenSeededExecutions_whenFindDistinctFieldValuesNarrowedBySameFieldContains_thenReturnsMatchingValueOnly() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);
        QueryFilter narrow = QueryFilter.builder()
            .field(Field.FLOW_ID).operation(Op.CONTAINS).value("cond")
            .build();

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(tenant, Field.FLOW_ID, List.of(narrow), Pageable.from(0, 100));

        // Then
        assertThat(ids).containsExactly("second");
    }

    @Test
    void givenSeededExecutions_whenFindDistinctFieldValuesNarrowedByOtherField_thenReturnsValuesMatchingThatField() {
        // Given — only the running executions all have flowId="full" (first 5 in inject() are RUNNING)
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);
        QueryFilter narrow = QueryFilter.builder()
            .field(Field.STATE).operation(Op.IN).value(List.of(State.Type.RUNNING.name()))
            .build();

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(tenant, Field.FLOW_ID, List.of(narrow), Pageable.from(0, 100));

        // Then
        assertThat(ids).containsExactly(FLOW);
    }

    @Test
    void givenSeededExecutions_whenFindDistinctFieldValuesWithNonMatchingFilter_thenReturnsEmpty() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);
        QueryFilter narrow = QueryFilter.builder()
            .field(Field.FLOW_ID).operation(Op.CONTAINS).value("no-such-flow-id")
            .build();

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(tenant, Field.FLOW_ID, List.of(narrow), Pageable.from(0, 100));

        // Then
        assertThat(ids).isEmpty();
    }

    @Test
    void givenSeededExecutions_whenFindDistinctFieldValuesWithSizeOne_thenReturnsAtMostOneValue() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(tenant, Field.FLOW_ID, null, Pageable.from(0, 1));

        // Then
        assertThat(ids).hasSize(1);
    }

    @Test
    void givenSeededExecutionsForOneTenant_whenFindDistinctFieldValuesForOtherTenant_thenReturnsEmpty() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var otherTenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        // When
        List<String> ids = executionRepository.findDistinctFieldValues(otherTenant, Field.FLOW_ID, null, Pageable.from(0, 100));

        // Then
        assertThat(ids).isEmpty();
    }

    @Test
    protected void find() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        ArrayListTotal<Execution> executions = executionRepository.find(Pageable.from(1, 10), tenant, null);
        assertThat(executions.getTotal()).isEqualTo(29L);
        assertThat(executions.size()).isEqualTo(10);

        List<QueryFilter> filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.STATE)
                .operation(QueryFilter.Op.EQUALS)
                .value(List.of(State.Type.RUNNING, State.Type.FAILED))
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(8L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.EQUALS)
                .value(Map.of("key", "value"))
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(1L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.EQUALS)
                .value(Map.of("key", "value2"))
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(0L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.EQUALS)
                .value(Map.of("key", "value", "keyTest", "valueTest"))
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(0L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.FLOW_ID)
                .operation(QueryFilter.Op.EQUALS)
                .value("second")
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(13L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.FLOW_ID)
                .operation(QueryFilter.Op.EQUALS)
                .value("second")
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.NAMESPACE)
                .operation(QueryFilter.Op.EQUALS)
                .value(NAMESPACE)
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(13L);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.NAMESPACE)
                .operation(QueryFilter.Op.STARTS_WITH)
                .value("io.kestra")
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(29L);
    }

    @Test
    protected void findTriggerExecutionId() {
        String executionTriggerId = IdUtils.create();

        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant, executionTriggerId);
        inject(tenant);

        var filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.TRIGGER_EXECUTION_ID)
                .operation(QueryFilter.Op.EQUALS)
                .value(executionTriggerId)
                .build()
        );
        ArrayListTotal<Execution> executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(29L);
        assertThat(executions.size()).isEqualTo(10);
        assertThat(executions.getFirst().getTrigger().getVariables().get("executionId")).isEqualTo(executionTriggerId);
        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.CHILD_FILTER)
                .operation(QueryFilter.Op.EQUALS)
                .value(ExecutionRepositoryInterface.ChildFilter.CHILD)
                .build()
        );

        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(29L);
        assertThat(executions.size()).isEqualTo(10);
        assertThat(executions.getFirst().getTrigger().getVariables().get("executionId")).isEqualTo(executionTriggerId);

        filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.CHILD_FILTER)
                .operation(QueryFilter.Op.EQUALS)
                .value(ExecutionRepositoryInterface.ChildFilter.MAIN)
                .build()
        );

        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(29L);
        assertThat(executions.size()).isEqualTo(10);
        assertThat(executions.getFirst().getTrigger()).isNull();

        executions = executionRepository.find(Pageable.from(1, 10), tenant, null);
        assertThat(executions.getTotal()).isEqualTo(58L);
    }

    @Test
    protected void findWithSort() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        ArrayListTotal<Execution> executions = executionRepository.find(Pageable.from(1, 10, Sort.of(Sort.Order.desc("id"))), tenant, null);
        assertThat(executions.getTotal()).isEqualTo(29L);
        assertThat(executions.size()).isEqualTo(10);

        var filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.STATE)
                .operation(QueryFilter.Op.EQUALS)
                .value(List.of(State.Type.RUNNING, State.Type.FAILED))
                .build()
        );
        executions = executionRepository.find(Pageable.from(1, 10), tenant, filters);
        assertThat(executions.getTotal()).isEqualTo(8L);
    }

    @Test
    protected void findById() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var execution1 = ExecutionFixture.EXECUTION_1(tenant);
        executionRepository.save(execution1);

        Optional<Execution> full = executionRepository.findById(tenant, execution1.getId());
        assertThat(full.isPresent()).isTrue();

        full.ifPresent(current ->
        {
            assertThat(full.get().getId()).isEqualTo(execution1.getId());
        });
    }

    @Test
    protected void shouldFindByIdTestExecution() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionTest = ExecutionFixture.EXECUTION_TEST(tenant);
        executionRepository.save(executionTest);

        Optional<Execution> full = executionRepository.findById(tenant, executionTest.getId());
        assertThat(full.isPresent()).isTrue();

        full.ifPresent(current ->
        {
            assertThat(full.get().getId()).isEqualTo(executionTest.getId());
        });
    }

    @Test
    protected void purge() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var execution1 = ExecutionFixture.EXECUTION_1(tenant);
        executionRepository.save(execution1);

        Optional<Execution> full = executionRepository.findById(tenant, execution1.getId());
        assertThat(full.isPresent()).isTrue();

        executionRepository.purge(execution1);

        full = executionRepository.findById(tenant, execution1.getId());
        assertThat(full.isPresent()).isFalse();
    }

    @Test
    protected void purgeExecutions() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var execution1 = ExecutionFixture.EXECUTION_1(tenant);
        executionRepository.save(execution1);
        var execution2 = ExecutionFixture.EXECUTION_2(tenant);
        executionRepository.save(execution2);

        var results = executionRepository.purge(List.of(execution1, execution2));
        assertThat(results).isEqualTo(2);

        assertThat(executionRepository.findById(tenant, execution1.getId())).isEmpty();
        assertThat(executionRepository.findById(tenant, execution2.getId())).isEmpty();
    }

    @Test
    protected void delete() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var execution1 = ExecutionFixture.EXECUTION_1(tenant);
        executionRepository.save(execution1);

        Optional<Execution> full = executionRepository.findById(tenant, execution1.getId());
        assertThat(full.isPresent()).isTrue();

        executionRepository.delete(execution1);

        full = executionRepository.findById(tenant, execution1.getId());
        assertThat(full.isPresent()).isFalse();
    }

    @Test
    protected void mappingConflict() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(ExecutionFixture.EXECUTION_2(tenant));
        executionRepository.save(ExecutionFixture.EXECUTION_1(tenant));

        ArrayListTotal<Execution> page1 = executionRepository.findByFlowId(tenant, NAMESPACE, FLOW, Pageable.from(1, 10));

        assertThat(page1.size()).isEqualTo(2);
    }

    @Test
    void shouldNotFindExecutionsOfOtherNamespaceWhenNamespacesDifferOnlyByCase() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW, "company.a").build());
        executionRepository.save(builder(tenant, State.Type.SUCCESS, FLOW, "company.A").build());

        ArrayListTotal<Execution> found = executionRepository.findByFlowId(tenant, "company.a", FLOW, Pageable.from(1, 10));

        assertThat(found).extracting(Execution::getNamespace).containsExactly("company.a");
    }

    @Test
    void shouldFindLatestExecutionGivenState() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution earliest = buildWithCreatedDate(tenant, Instant.now().minus(Duration.ofMinutes(10)));
        Execution latest = buildWithCreatedDate(tenant, Instant.now().minus(Duration.ofMinutes(5)));

        executionRepository.save(earliest);
        executionRepository.save(latest);

        Optional<Execution> result = executionRepository.findLatestForStates(tenant, "io.kestra.unittest", "full", List.of(State.Type.CREATED));
        assertThat(result.isPresent()).isTrue();
        assertThat(result.get().getId()).isEqualTo(latest.getId());
    }

    @Test
    protected void dashboard_fetchData() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionDuration = Duration.ofMinutes(220);
        var executionCreateDate = Instant.now();
        Execution execution = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "FR")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.SUCCESS, executionCreateDate.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .build();
        execution = executionRepository.save(execution);

        // test executions should not be returned
        Execution testExecution = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "FR")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.SUCCESS, executionCreateDate.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .kind(ExecutionKind.TEST)
            .build();
        executionRepository.save(testExecution);

        Execution playgroundExecution = executionRepository.save(
            testExecution.toBuilder()
                .id(IdUtils.create())
                .kind(ExecutionKind.PLAYGROUND)
                .build()
        );

        var now = ZonedDateTime.now();
        var dataFilter = Executions.builder()
            .type(Executions.class.getName())
            .columns(
                Map.of(
                    "count", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).agg(AggregationType.COUNT).build(),
                    "id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build(),
                    "date", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.START_DATE).build(),
                    "duration", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).build()
                )
            ).build();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            dataFilter,
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)
        );

        assertThat(data.getTotal()).isEqualTo(1L);
        assertThat(data).first().hasFieldOrProperty("count");
        assertThat(data).first().extracting("count").hasToString("1");
        assertThat(data).first().hasFieldOrPropertyWithValue("id", execution.getId());

        var playgroundFilter = QueryFilter.builder().field(Field.KIND).operation(Op.EQUALS).value(ExecutionKind.PLAYGROUND).build();
        data = executionRepository.fetchData(dataFilter, new ChartQuery(tenantId, List.of(playgroundFilter), now.minusHours(1), now, null));

        assertThat(data).singleElement().hasFieldOrPropertyWithValue("id", playgroundExecution.getId());
    }

    @Test
    protected void dashboard_fetchData_parentId() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution parent = executionRepository.save(builder(tenantId, State.Type.SUCCESS, null).build());
        Execution child = executionRepository.save(builder(tenantId, State.Type.SUCCESS, null).parentId(parent.getId()).build());
        executionRepository.save(builder(tenantId, State.Type.SUCCESS, null).parentId(IdUtils.create()).build());

        var now = ZonedDateTime.now();
        var dataFilter = Executions.builder()
            .type(Executions.class.getName())
            .columns(
                Map.of(
                    "count", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).agg(AggregationType.COUNT).build(),
                    "id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build(),
                    "date", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.START_DATE).build()
                )
            )
            .build();
        var parentIdFilter = QueryFilter.builder().field(Field.PARENT_ID).operation(Op.EQUALS).value(parent.getId()).build();

        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(dataFilter, new ChartQuery(tenantId, List.of(parentIdFilter), now.minusHours(1), now, null));

        assertThat(data).singleElement().hasFieldOrPropertyWithValue("id", child.getId());
    }

    @Test
    protected void dashboard_fetchData_durationAggregationInSeconds() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionCreateDate = Instant.now().minus(Duration.ofMinutes(5));

        // verify multi-minute durations keep both their minutes and sub-seconds parts
        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(500)));
        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(65500)));

        var now = ZonedDateTime.now();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            Executions.builder()
                .type(Executions.class.getName())
                .columns(
                    Map.of(
                        "state", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.STATE).build(),
                        "total", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).agg(AggregationType.COUNT).build(),
                        "duration", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).agg(AggregationType.SUM).build()
                    )
                ).build(),
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)
        );

        assertThat(data.getTotal()).isEqualTo(1L);
        assertThat(data).first().extracting("total").hasToString("2");
        // the DURATION column is exposed in seconds, keeping both minutes and sub-seconds: 0.5s + 65.5s = 66.0s
        assertThat(((Number) data.getFirst().get("duration")).doubleValue()).isCloseTo(66.0d, within(0.001d));
    }

    @Test
    protected void dashboard_fetchData_durationMinMaxSumAvgKeepSubSecondPrecision() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionCreateDate = Instant.now().minus(Duration.ofMinutes(5));

        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(774)));
        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(56)));
        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(2081)));

        var now = ZonedDateTime.now();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            Executions.builder()
                .type(Executions.class.getName())
                .columns(
                    Map.of(
                        "state", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.STATE).build(),
                        "min", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).agg(AggregationType.MIN).build(),
                        "max", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).agg(AggregationType.MAX).build(),
                        "sum", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).agg(AggregationType.SUM).build(),
                        "avg", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).agg(AggregationType.AVG).build()
                    )
                ).build(),
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)
        );

        assertThat(data.getTotal()).isEqualTo(1L);
        // durations are exposed in seconds and aggregated without being floored to whole seconds first
        assertThat(((Number) data.getFirst().get("min")).doubleValue()).isCloseTo(0.056d, within(0.001d));
        assertThat(((Number) data.getFirst().get("max")).doubleValue()).isCloseTo(2.081d, within(0.001d));
        assertThat(((Number) data.getFirst().get("sum")).doubleValue()).isCloseTo(2.911d, within(0.001d));
        assertThat(((Number) data.getFirst().get("avg")).doubleValue()).isCloseTo(0.970d, within(0.001d));
    }

    @Test
    protected void shouldFilterOnDurationGivenAnIso8601Value() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionCreateDate = Instant.now().minus(Duration.ofMinutes(5));

        executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(500)));
        Execution slowExecution = executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofMillis(1500)));

        var now = ZonedDateTime.now();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            Executions.builder()
                .type(Executions.class.getName())
                .columns(Map.of("id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()))
                .where(List.of(GreaterThan.<Executions.Fields> builder().field(Executions.Fields.DURATION).value("PT1S").build()))
                .build(),
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)
        );

        assertThat(data).hasSize(1);
        assertThat(data).first().hasFieldOrPropertyWithValue("id", slowExecution.getId());
    }

    @Test
    protected void shouldNarrowOnEveryStateFilter() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionCreateDate = Instant.now().minus(Duration.ofMinutes(5));

        Execution succeeded = executionRepository.save(executionWithDuration(tenantId, executionCreateDate, Duration.ofSeconds(1)));
        executionRepository.save(
            Execution.builder()
                .tenantId(tenantId)
                .id(IdUtils.create())
                .namespace("io.kestra.unittest")
                .flowId("some-execution")
                .flowRevision(1)
                .state(
                    new State(
                        Type.FAILED,
                        List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.FAILED, executionCreateDate.plusSeconds(1)))
                    )
                )
                .taskRunList(List.of())
                .build()
        );

        var now = ZonedDateTime.now();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            Executions.builder()
                .type(Executions.class.getName())
                .columns(Map.of("id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()))
                .where(
                    List.of(
                        In.<Executions.Fields> builder().field(Executions.Fields.STATE).values(List.of("SUCCESS", "FAILED")).build(),
                        EqualTo.<Executions.Fields> builder().field(Executions.Fields.STATE).value("SUCCESS").build()
                    )
                )
                .build(),
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)
        );

        assertThat(data).hasSize(1);
        assertThat(data).first().hasFieldOrPropertyWithValue("id", succeeded.getId());
    }

    @Test
    protected void shouldRejectADurationFilterThatIsNotADuration() {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var now = ZonedDateTime.now();
        Executions<ColumnDescriptor<Executions.Fields>> dataFilter = Executions.<ColumnDescriptor<Executions.Fields>> builder()
            .type(Executions.class.getName())
            .columns(Map.of("id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()))
            .where(List.of(GreaterThan.<Executions.Fields> builder().field(Executions.Fields.DURATION).value("1 second").build()))
            .build();

        assertThrows(InvalidQueryFiltersException.class, () -> executionRepository.fetchData(dataFilter, new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null)));
    }

    private Execution executionWithDuration(String tenantId, Instant createDate, Duration duration) {
        return Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, createDate), new State.History(Type.SUCCESS, createDate.plus(duration)))
                )
            )
            .taskRunList(List.of())
            .build();
    }

    @Test
    protected void dashboard_fetchValue() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionDuration = Duration.ofMinutes(220);
        var executionCreateDate = Instant.now();
        Execution execution = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "FR")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.SUCCESS, executionCreateDate.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .build();
        executionRepository.save(execution);

        // test executions should not be returned
        Execution testExecution = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "FR")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.SUCCESS, executionCreateDate.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .kind(ExecutionKind.TEST)
            .build();
        executionRepository.save(testExecution);

        executionRepository.save(
            testExecution.toBuilder()
                .id(IdUtils.create())
                .kind(ExecutionKind.PLAYGROUND)
                .build()
        );
        executionRepository.save(
            testExecution.toBuilder()
                .id(IdUtils.create())
                .kind(ExecutionKind.PLAYGROUND)
                .build()
        );

        var now = ZonedDateTime.now();
        var dataFilter = ExecutionsKPI.builder()
            .type(ExecutionsKPI.class.getName())
            .columns(ColumnDescriptor.<ExecutionsKPI.Fields> builder().field(ExecutionsKPI.Fields.ID).agg(AggregationType.COUNT).build())
            .build();
        Double value = executionRepository.fetchValue(
            dataFilter,
            new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null),
            false
        );
        assertEquals(1.0, value);
    }

    @Test
    protected void shouldApplyScopeGlobalFilterOnExecutionsChart() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(scopeUserExecution.toBuilder().tenantId(tenantId).build());
        executionRepository.save(scopeSystemExecution.toBuilder().tenantId(tenantId).build());

        assertThat(executionsChartIds(tenantId, List.of(scopeFilter(Op.EQUALS, USER))))
            .containsExactly(SCOPE_USER_EXECUTION_ID);
    }

    @Test
    protected void shouldApplyLabelGlobalFiltersOnExecutionsChart() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution french = executionRepository.save(builder(tenantId, Type.SUCCESS, null).labels(Label.from(Map.of("country", "FR"))).build());
        executionRepository.save(builder(tenantId, Type.SUCCESS, null).labels(Label.from(Map.of("country", "US"))).build());
        Execution production = executionRepository.save(builder(tenantId, Type.SUCCESS, null).labels(Label.from(Map.of("env", "prod"))).build());

        var equalsFilter = QueryFilter.builder().field(Field.LABELS).operation(Op.EQUALS).value(Map.of("country", "FR")).build();
        var inFilter = QueryFilter.builder().field(Field.LABELS).operation(Op.IN).value(Map.of("country", "FR", "env", "prod")).build();

        assertThat(executionsChartIds(tenantId, List.of(equalsFilter))).containsExactly(french.getId());
        assertThat(executionsChartIds(tenantId, List.of(inFilter))).containsExactlyInAnyOrder(french.getId(), production.getId());
    }

    @Test
    protected void shouldApplyOrGroupGlobalFilterOnExecutionsChart() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution failed = executionRepository.save(builder(tenantId, Type.FAILED, null).build());
        Execution otherNamespace = executionRepository.save(builder(tenantId, Type.SUCCESS, null, "io.kestra.other").build());
        executionRepository.save(builder(tenantId, Type.SUCCESS, null).build());

        var orFilter = QueryFilter.builder()
            .logical(Logical.OR)
            .children(
                List.of(
                    QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value(Type.FAILED).build(),
                    QueryFilter.builder().field(Field.NAMESPACE).operation(Op.EQUALS).value("io.kestra.other").build()
                )
            )
            .build();

        assertThat(executionsChartIds(tenantId, List.of(orFilter))).containsExactlyInAnyOrder(failed.getId(), otherNamespace.getId());
    }

    @Test
    protected void shouldLiftNormalKindDefaultWhenGlobalFiltersHoldKind() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(builder(tenantId, Type.SUCCESS, null).build());
        Execution firstPlayground = executionRepository.save(builder(tenantId, Type.SUCCESS, null).kind(ExecutionKind.PLAYGROUND).build());
        Execution secondPlayground = executionRepository.save(builder(tenantId, Type.SUCCESS, null).kind(ExecutionKind.PLAYGROUND).build());

        var now = ZonedDateTime.now();
        var kpi = ExecutionsKPI.builder()
            .type(ExecutionsKPI.class.getName())
            .columns(ColumnDescriptor.<ExecutionsKPI.Fields> builder().field(ExecutionsKPI.Fields.ID).agg(AggregationType.COUNT).build())
            .build();
        var playgroundFilter = QueryFilter.builder().field(Field.KIND).operation(Op.EQUALS).value(ExecutionKind.PLAYGROUND).build();

        assertThat(executionRepository.fetchValue(kpi, new ChartQuery(tenantId, List.of(), now.minusHours(1), now, null), false)).isEqualTo(1.0);
        assertThat(executionRepository.fetchValue(kpi, new ChartQuery(tenantId, List.of(playgroundFilter), now.minusHours(1), now, null), false)).isEqualTo(2.0);
        assertThat(executionsChartIds(tenantId, List.of(playgroundFilter))).containsExactlyInAnyOrder(firstPlayground.getId(), secondPlayground.getId());
    }

    @Test
    protected void shouldKeepChartFilterWhenGlobalFilterTargetsTheSameField() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(builder(tenantId, Type.SUCCESS, null, "io.kestra.a").build());
        executionRepository.save(builder(tenantId, Type.SUCCESS, null, "io.kestra.b").build());

        var now = ZonedDateTime.now();
        var chart = Executions.builder()
            .type(Executions.class.getName())
            .columns(Map.of("id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()))
            .where(List.of(EqualTo.<Executions.Fields> builder().field(Executions.Fields.NAMESPACE).value("io.kestra.a").build()))
            .build();
        var globalFilter = QueryFilter.builder().field(Field.NAMESPACE).operation(Op.EQUALS).value("io.kestra.b").build();

        assertThat(executionRepository.fetchData(chart, new ChartQuery(tenantId, List.of(globalFilter), now.minusHours(1), now, null))).isEmpty();
    }

    private List<String> executionsChartIds(String tenantId, List<QueryFilter> globalFilters) throws IOException {
        var now = ZonedDateTime.now();
        var chart = Executions.builder()
            .type(Executions.class.getName())
            .columns(Map.of("id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()))
            .build();

        return executionRepository.fetchData(chart, new ChartQuery(tenantId, globalFilters, now.minusHours(1), now, null)).stream()
            .map(row -> (String) row.get("id"))
            .toList();
    }

    @Test
    void dashboard_fetchData_365Days_verifiesDateGrouping() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var executionDuration = Duration.ofMinutes(220);
        var executionCreateDate = Instant.now();

        // Create an execution within the 365-day range
        Execution execution = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "FR")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDate), new State.History(Type.SUCCESS, executionCreateDate.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .build();

        execution = executionRepository.save(execution);

        // Create an execution BEYOND 365 days (400 days ago) - should be filtered out
        var executionCreateDateOld = Instant.now().minus(Duration.ofDays(400));
        Execution executionOld = Execution.builder()
            .tenantId(tenantId)
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .flowId("some-execution-old")
            .flowRevision(1)
            .labels(Label.from(Map.of("country", "US")))
            .state(
                new State(
                    Type.SUCCESS,
                    List.of(new State.History(State.Type.CREATED, executionCreateDateOld), new State.History(Type.SUCCESS, executionCreateDateOld.plus(executionDuration)))
                )
            )
            .taskRunList(List.of())
            .build();

        executionRepository.save(executionOld);

        var now = ZonedDateTime.now();
        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(
            Executions.builder()
                .type(Executions.class.getName())
                .columns(
                    Map.of(
                        "count", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).agg(AggregationType.COUNT).build(),
                        "id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build(),
                        "date", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.START_DATE).build(),
                        "duration", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.DURATION).build()
                    )
                ).build(),
            new ChartQuery(tenantId, List.of(), now.minusDays(365), now, null)
        );

        // Should only return 1 execution (the recent one), not the 400-day-old execution
        assertThat(data.getTotal()).isGreaterThanOrEqualTo(1L);
        assertThat(data).isNotEmpty();
        assertThat(data).first().hasFieldOrProperty("count");
    }

    private static Execution buildWithCreatedDate(String tenant, Instant instant) {
        return Execution.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.unittest")
            .tenantId(tenant)
            .flowId("full")
            .flowRevision(1)
            .state(new State(State.Type.CREATED, List.of(new State.History(State.Type.CREATED, instant))))
            .inputs(ImmutableMap.of("test", "value"))
            .taskRunList(List.of())
            .build();
    }

    @Test
    protected void findAllAsync() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        List<Execution> executions = executionRepository.findAllAsync(tenant).collectList().block();
        assertThat(executions).hasSize(30); // used by the backup so it contains TEST executions
    }

    @Test
    protected void shouldFindByParentId() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());

        Execution parent = executionRepository.save(
            builder(tenant, State.Type.SUCCESS, null).build()
        );

        for (int i = 0; i < 3; i++) {
            executionRepository.save(
                builder(tenant, State.Type.SUCCESS, null)
                    .parentId(parent.getId())
                    .build()
            );
        }

        // Save an execution with a different parent — must not appear in results
        Execution otherParent = executionRepository.save(
            builder(tenant, State.Type.SUCCESS, null).build()
        );
        executionRepository.save(
            builder(tenant, State.Type.SUCCESS, null)
                .parentId(otherParent.getId())
                .build()
        );

        // When
        ArrayListTotal<Execution> result = executionRepository.find(
            Pageable.UNPAGED,
            tenant,
            List.of(QueryFilter.builder().field(Field.PARENT_ID).operation(Op.EQUALS).value(parent.getId()).build())
        );

        // Then
        assertThat(result.getTotal()).isEqualTo(3L);
        assertThat(result).hasSize(3)
            .allMatch(e -> parent.getId().equals(e.getParentId()));
    }

    @Test
    protected void shouldFindLoopSubExecutionsScopedByTaskId() {
        // Given a parent execution with iterations from two distinct Loop tasks
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution parent = executionRepository.save(builder(tenant, State.Type.SUCCESS, null).build());

        TaskRun loop1TaskRun = TaskRun.of(
            parent, ResolvedTask.of(
                Return.builder().id("loop1").type(Return.class.getName()).format(Property.ofValue("test")).build()
            )
        );
        TaskRun loop2TaskRun = TaskRun.of(
            parent, ResolvedTask.of(
                Return.builder().id("loop2").type(Return.class.getName()).format(Property.ofValue("test")).build()
            )
        );

        for (int i = 0; i < 2; i++) {
            executionRepository.save(parent.loopExecution(loop1TaskRun, i, null, "value" + i, false, false));
        }
        for (int i = 0; i < 3; i++) {
            executionRepository.save(parent.loopExecution(loop2TaskRun, i, null, "value" + i, false, false));
        }

        // When / Then: scoping to a single loop task returns only that task's iterations
        List<Execution> loop1Subs = executionRepository.findLoopSubExecutions(tenant, parent.getId(), "loop1");
        assertThat(loop1Subs).hasSize(2)
            .allMatch(e -> "loop1".equals(e.getLoopRun().taskId()));

        List<Execution> loop2Subs = executionRepository.findLoopSubExecutions(tenant, parent.getId(), "loop2");
        assertThat(loop2Subs).hasSize(3)
            .allMatch(e -> "loop2".equals(e.getLoopRun().taskId()));

        // A null taskId returns every loop task's iterations
        List<Execution> allSubs = executionRepository.findLoopSubExecutions(tenant, parent.getId(), null);
        assertThat(allSubs).hasSize(5);
    }

    @Test
    protected void shouldFilterLoopSubExecutionsByLoopRunValue() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution parent = executionRepository.save(builder(tenant, State.Type.SUCCESS, null).build());
        TaskRun loopTaskRun = TaskRun.of(
            parent, ResolvedTask.of(
                Return.builder().id("loop").type(Return.class.getName()).format(Property.ofValue("test")).build()
            )
        );
        for (int i = 0; i < 3; i++) {
            executionRepository.save(parent.loopExecution(loopTaskRun, i, null, "CUST-" + i, false, false));
        }
        QueryFilter parentFilter = QueryFilter.builder().field(QueryFilter.Field.PARENT_ID).operation(QueryFilter.Op.EQUALS).value(parent.getId()).build();
        QueryFilter kindFilter = QueryFilter.builder().field(QueryFilter.Field.KIND).operation(QueryFilter.Op.EQUALS).value(ExecutionKind.LOOP).build();

        List<Execution> equals = executionRepository.find(
            Pageable.UNPAGED, tenant,
            List.of(parentFilter, kindFilter, QueryFilter.builder().field(QueryFilter.Field.LOOP_RUN_VALUE).operation(QueryFilter.Op.EQUALS).value("CUST-1").build())
        );
        assertThat(equals).hasSize(1);
        assertThat(equals.getFirst().getLoopRun().value()).isEqualTo("CUST-1");

        List<Execution> in = executionRepository.find(
            Pageable.UNPAGED, tenant,
            List.of(parentFilter, kindFilter, QueryFilter.builder().field(QueryFilter.Field.LOOP_RUN_VALUE).operation(QueryFilter.Op.IN).value(List.of("CUST-0", "CUST-2")).build())
        );
        assertThat(in).hasSize(2);

        List<Execution> notEquals = executionRepository.find(
            Pageable.UNPAGED, tenant,
            List.of(parentFilter, kindFilter, QueryFilter.builder().field(QueryFilter.Field.LOOP_RUN_VALUE).operation(QueryFilter.Op.NOT_EQUALS).value("CUST-1").build())
        );
        assertThat(notEquals).hasSize(2);

        List<Execution> failed = executionRepository.find(
            Pageable.UNPAGED, tenant,
            List.of(
                parentFilter, kindFilter, QueryFilter.builder().field(QueryFilter.Field.LOOP_RUN_VALUE).operation(QueryFilter.Op.EQUALS).value("CUST-1").build(),
                QueryFilter.builder().field(QueryFilter.Field.STATE).operation(QueryFilter.Op.EQUALS).value(State.Type.FAILED).build()
            )
        );
        assertThat(failed).isEmpty();

        List<String> distinct = executionRepository.findDistinctFieldValues(
            tenant, QueryFilter.Field.LOOP_RUN_VALUE, List.of(parentFilter, kindFilter), Pageable.from(1, 10)
        );
        assertThat(distinct).containsExactly("CUST-0", "CUST-1", "CUST-2");
    }

    @Test
    protected void shouldFindByLabel() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var exec1 = executionRepository.save(
            builder(tenant, State.Type.RUNNING, null)
                .labels(
                    List.of(
                        new Label("labelkey1", "labelvalue1")
                    )
                )
                .build()
        );
        var exec2 = executionRepository.save(
            builder(tenant, State.Type.RUNNING, null)
                .labels(
                    List.of(
                        new Label("labelkey2", "labelvalue2")
                    )
                )
                .build()
        );
        var exec3 = executionRepository.save(
            builder(tenant, State.Type.RUNNING, null)
                .labels(
                    List.of(
                        new Label("labelkey2", "labelvalue2"),
                        new Label("labelkey3", "labelvalue3")
                    )
                )
                .build()
        );

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(QueryFilter.Op.EQUALS)
                        .value(Map.of("labelkey1", "labelvalue1"))
                        .build()
                )
            )
        ).as("find execution EQUALS LABELS")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(QueryFilter.Op.EQUALS)
                        .value(Map.of("unexisting_label", "unexisting_value"))
                        .build()
                )
            )
        ).as("find no execution EQUALS non existing LABELS")
            .isEmpty();

        // Filtering by two pairs of labels, since now its a and behavior, it should not return anything
        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(QueryFilter.Op.EQUALS)
                        .value(Map.of("labelkey1", "labelvalue1", "keyother", "valueother"))
                        .build()
                )
            )
        ).as("find no execution that EQUALS labelA AND labelB")
            .isEmpty();

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.NOT_EQUALS)
                        .value(Map.of("labelkey1", "labelvalue1"))
                        .build()
                )
            )
        ).as("find execution NOT_EQUALS LABELS")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec2, exec3);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.IN)
                        .value(Map.of("labelkey1", "labelvalue1", "labelkey3", "labelvalue3", "keyother", "valueother"))
                        .build()
                )
            )
        )
            .as("find two execution IN LABELS")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1, exec3);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.NOT_IN)
                        .value(Map.of("labelkey2", "labelvalue2"))
                        .build()
                )
            )
        )
            .as("find one execution NOT IN LABELS")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.CONTAINS)
                        .value("alue2")
                        .build()
                )
            )
        )
            .as("find execution CONTAINS LABELS value")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec2, exec3);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.CONTAINS)
                        .value("ey1")
                        .build()
                )
            )
        )
            .as("find execution CONTAINS LABELS key")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.NOT_CONTAINS)
                        .value("alue2")
                        .build()
                )
            )
        )
            .as("find execution NOT_CONTAINS LABELS")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.IS_NOT_NULL)
                        .value("labelkey2")
                        .build()
                )
            )
        )
            .as("find execution IS_NOT_NULL LABELS key")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec2, exec3);

        assertThat(
            executionRepository.find(
                Pageable.from(1, 10), tenant,
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(Op.IS_NULL)
                        .value("labelkey2")
                        .build()
                )
            )
        )
            .as("find execution IS_NULL LABELS key")
            .usingRecursiveFieldByFieldElementComparatorOnFields("id")
            .containsOnly(exec1);
    }

    record ExecutionSortTestData(Execution createdExecution, Execution successExecution, Execution runningExecution, Execution failedExecution) {
        static ExecutionSortTestData insertExecutionsTestData(String tenant, ExecutionRepositoryInterface executionRepository) {
            final Instant clock = Instant.now();
            final AtomicInteger passedTime = new AtomicInteger();
            var ten = 10;

            var createdExecution = Execution.builder()
                .id("createdExecution__" + IdUtils.create())
                .namespace(NAMESPACE)
                .tenantId(tenant)
                .flowId(FLOW)
                .flowRevision(1)
                .state(
                    State.of(
                        State.Type.CREATED,
                        List.of(
                            new State.History(State.Type.CREATED, clock)
                        )
                    )
                ).build();
            executionRepository.save(createdExecution);

            var successExecution = Execution.builder()
                .id("successExecution__" + IdUtils.create())
                .namespace(NAMESPACE)
                .tenantId(tenant)
                .flowId(FLOW)
                .flowRevision(1)
                .state(
                    State.of(
                        State.Type.SUCCESS,
                        List.of(
                            new State.History(State.Type.CREATED, clock.plus(passedTime.addAndGet(ten), SECONDS)),
                            new State.History(Type.QUEUED, clock.plus(passedTime.get(), SECONDS)),
                            new State.History(State.Type.RUNNING, clock.plus(passedTime.addAndGet(ten), SECONDS)),
                            new State.History(State.Type.SUCCESS, clock.plus(passedTime.addAndGet(ten), SECONDS))
                        )
                    )
                ).build();

            assertThat(successExecution.getState().getDuration().get()).isCloseTo(Duration.ofSeconds(20), Duration.ofMillis(3));
            executionRepository.save(successExecution);

            var runningExecution = Execution.builder()
                .id("runningExecution__" + IdUtils.create())
                .namespace(NAMESPACE)
                .tenantId(tenant)
                .flowId(FLOW)
                .flowRevision(1)
                .state(
                    State.of(
                        State.Type.RUNNING,
                        List.of(
                            new State.History(State.Type.CREATED, clock.plus(passedTime.addAndGet(ten), SECONDS)),
                            new State.History(State.Type.RUNNING, clock.plus(passedTime.addAndGet(ten), SECONDS))
                        )
                    )
                ).build();
            assertThat(runningExecution.getState().getDuration()).isEmpty();
            executionRepository.save(runningExecution);

            var failedExecution = Execution.builder()
                .id("failedExecution__" + IdUtils.create())
                .namespace(NAMESPACE)
                .tenantId(tenant)
                .flowId(FLOW)
                .flowRevision(1)
                .state(
                    State.of(
                        Type.FAILED,
                        List.of(
                            new State.History(State.Type.CREATED, clock.plus(passedTime.addAndGet(ten), SECONDS)),
                            new State.History(Type.FAILED, clock.plus(passedTime.addAndGet(ten), SECONDS))
                        )
                    )
                ).build();
            assertThat(failedExecution.getState().getDuration().get()).isCloseTo(Duration.ofSeconds(10), Duration.ofMillis(3));
            executionRepository.save(failedExecution);

            return new ExecutionSortTestData(createdExecution, successExecution, runningExecution, failedExecution);
        }
    }

    @Test
    protected void findShouldSortCorrectlyOnDurationAsc() {
        // given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var testData = ExecutionSortTestData.insertExecutionsTestData(tenant, executionRepository);

        // when
        List<QueryFilter> emptyFilters = null;
        var sort = createSortLikeInControllers(List.of("state.duration:asc"), executionRepository.sortMapping());
        var sortedByShortestDuration = executionRepository.find(Pageable.from(sort), tenant, emptyFilters);

        // then
        assertThat(sortedByShortestDuration.stream())
            .as("assert non-terminated are at the top (list position 0 and 1)")
            .map(Execution::getId)
            .elements(0, 1).containsExactlyInAnyOrder(
                testData.runningExecution().getId(),
                testData.createdExecution().getId()
            );
        assertThat(sortedByShortestDuration.stream())
            .as("assert terminated are at the bot and sorted")
            .map(Execution::getId)
            .elements(2, 3).containsExactly(
                testData.failedExecution().getId(),
                testData.successExecution().getId()
            );
    }

    @Test
    protected void findShouldSortCorrectlyOnDurationDesc() {
        // given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var testData = ExecutionSortTestData.insertExecutionsTestData(tenant, executionRepository);

        // when
        List<QueryFilter> emptyFilters = null;
        var sort = createSortLikeInControllers(List.of("state.duration:desc"), executionRepository.sortMapping());
        var sortedByLongestDuration = executionRepository.find(Pageable.from(sort), tenant, emptyFilters);

        // then
        assertThat(sortedByLongestDuration.stream())
            .as("assert terminated are at the top and sorted")
            .map(Execution::getId)
            .elements(0, 1).containsExactly(
                testData.successExecution().getId(),
                testData.failedExecution().getId()
            );

        assertThat(sortedByLongestDuration.stream())
            .as("assert non-terminated are at the bottom (list position 2 and 3)")
            .map(Execution::getId)
            .elements(2, 3).containsExactlyInAnyOrder(
                testData.runningExecution().getId(),
                testData.createdExecution().getId()
            );
    }

    @Test
    protected void findShouldSortByTotalDurationAcrossMinuteBoundary() {
        // given - two terminated executions whose durations straddle the one-minute boundary.
        // This guards against backends that only compare the sub-minute part of the duration
        // (e.g. the former Postgres EXTRACT(MILLISECONDS FROM interval) generated column), which
        // would sort the multi-minute execution below the sub-minute one.
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        final Instant clock = Instant.now();

        var longExecution = Execution.builder()
            .id("longExecution__" + IdUtils.create())
            .namespace(NAMESPACE)
            .tenantId(tenant)
            .flowId(FLOW)
            .flowRevision(1)
            .state(
                State.of(
                    State.Type.SUCCESS,
                    List.of(
                        new State.History(State.Type.CREATED, clock),
                        new State.History(State.Type.SUCCESS, clock.plus(Duration.ofMinutes(5)))
                    )
                )
            ).build();
        executionRepository.save(longExecution);

        var shortExecution = Execution.builder()
            .id("shortExecution__" + IdUtils.create())
            .namespace(NAMESPACE)
            .tenantId(tenant)
            .flowId(FLOW)
            .flowRevision(1)
            .state(
                State.of(
                    State.Type.SUCCESS,
                    List.of(
                        new State.History(State.Type.CREATED, clock),
                        new State.History(State.Type.SUCCESS, clock.plus(Duration.ofSeconds(20)))
                    )
                )
            ).build();
        executionRepository.save(shortExecution);

        // when / then
        List<QueryFilter> emptyFilters = null;
        var ascSort = createSortLikeInControllers(List.of("state.duration:asc"), executionRepository.sortMapping());
        assertThat(executionRepository.find(Pageable.from(ascSort), tenant, emptyFilters).stream())
            .as("shortest total duration first when sorting ascending")
            .map(Execution::getId)
            .containsExactly(shortExecution.getId(), longExecution.getId());

        var descSort = createSortLikeInControllers(List.of("state.duration:desc"), executionRepository.sortMapping());
        assertThat(executionRepository.find(Pageable.from(descSort), tenant, emptyFilters).stream())
            .as("longest total duration first when sorting descending")
            .map(Execution::getId)
            .containsExactly(longExecution.getId(), shortExecution.getId());
    }

    @Test
    protected void findShouldOrderByStartDateAsc() {
        // given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var testData = ExecutionSortTestData.insertExecutionsTestData(tenant, executionRepository);

        // when
        List<QueryFilter> emptyFilters = null;
        var sort = createSortLikeInControllers(List.of("state.startDate:asc"), executionRepository.sortMapping());
        var page = Pageable.from(1, 1, sort);
        var findByMoreRecentStartDate = executionRepository.find(
            page,
            tenant,
            emptyFilters
        );

        // then
        assertThat(findByMoreRecentStartDate.stream())
            .as("assert order when finding by first start date")
            .map(Execution::getId)
            .containsExactly(testData.createdExecution().getId());
    }

    @Test
    protected void findShouldOrderByStartDateDesc() {
        // given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        var testData = ExecutionSortTestData.insertExecutionsTestData(tenant, executionRepository);

        // when
        List<QueryFilter> emptyFilters = null;
        var sort = createSortLikeInControllers(List.of("state.startDate:desc"), executionRepository.sortMapping());
        var page = Pageable.from(1, 1, sort);
        var findByMoreRecentStartDate = executionRepository.find(
            page,
            tenant,
            emptyFilters
        );

        // then
        assertThat(findByMoreRecentStartDate.stream())
            .as("assert order when finding by last start date")
            .map(Execution::getId)
            .containsExactly(testData.failedExecution().getId());
    }

    // duplicated from PageableUtils, because mapping is different between PG and ES
    private Sort createSortLikeInControllers(List<String> sort, Function<String, String> sortMapper) {
        return sort == null ? null
            : Sort.of(
                sort
                    .stream()
                    .map(s ->
                    {
                        String[] split = s.split(":");
                        if (split.length != 2) {
                            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid sort parameter");
                        }
                        String col = split[0];

                        if (sortMapper != null) {
                            String mapped = sortMapper.apply(col);
                            if (mapped == null) {
                                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid sort field: " + col);
                            }
                            col = mapped;
                        }

                        return split[1].equals("asc") ? Sort.Order.asc(col) : Sort.Order.desc(col);
                    })
                    .toList()
            );
    }

    @Test
    protected void shouldReturnLastExecutionsWhenInputsAreNull() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        inject(tenant);

        List<Execution> lastExecutions = executionRepository.lastExecutions(tenant, null);

        assertThat(lastExecutions).isNotEmpty();
        Set<String> flowIds = lastExecutions.stream().map(Execution::getFlowId).collect(Collectors.toSet());
        assertThat(flowIds.size()).isEqualTo(lastExecutions.size());
    }

    @Test
    protected void shouldIncludeRunningExecutionsInLastExecutions() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());

        // Create an older finished execution for flow "full"
        Instant older = Instant.now().minus(Duration.ofMinutes(10));
        State finishedState = new State(
            State.Type.SUCCESS,
            List.of(
                new State.History(State.Type.CREATED, older.minus(Duration.ofMinutes(1))),
                new State.History(State.Type.SUCCESS, older)
            )
        );
        Execution finished = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .namespace(NAMESPACE)
            .flowId(FLOW)
            .flowRevision(1)
            .state(finishedState)
            .taskRunList(List.of())
            .build();
        executionRepository.save(finished);

        // Create a newer running execution for the same flow
        Instant newer = Instant.now().minus(Duration.ofMinutes(2));
        State runningState = new State(
            State.Type.RUNNING,
            List.of(
                new State.History(State.Type.CREATED, newer),
                new State.History(State.Type.RUNNING, newer)
            )
        );
        Execution running = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .namespace(NAMESPACE)
            .flowId(FLOW)
            .flowRevision(1)
            .state(runningState)
            .taskRunList(List.of())
            .build();
        executionRepository.save(running);

        List<Execution> last = executionRepository.lastExecutions(tenant, null);

        // Ensure we have one per flow and that for FLOW it is the running execution
        Map<String, Execution> byFlow = last.stream().collect(Collectors.toMap(Execution::getFlowId, e -> e));
        assertThat(byFlow.get(FLOW)).isNotNull();
        assertThat(byFlow.get(FLOW).getId()).isEqualTo(running.getId());
    }

    @Test
    void findAsync() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());

        Execution execA = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .namespace(NAMESPACE)
            .flowId("flowA")
            .flowRevision(1)
            .state(new State())
            .taskRunList(List.of())
            .build();

        Execution execB = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenant)
            .namespace(NAMESPACE)
            .flowId("flowB")
            .flowRevision(1)
            .state(new State())
            .taskRunList(List.of())
            .build();

        Execution savedA = executionRepository.save(execA);
        Execution savedB = executionRepository.save(execB);

        try {
            List<Execution> all = executionRepository.findAllAsync(tenant).collectList().block();
            assertThat(all).isNotNull();
            assertThat(all.stream().map(Execution::getId).toList())
                .containsExactlyInAnyOrder(savedA.getId(), savedB.getId());

            // filtered using repository find (pageable) since findAllAsync has no filters
            List<QueryFilter> filters = List.of(
                QueryFilter.builder()
                    .field(QueryFilter.Field.FLOW_ID)
                    .operation(QueryFilter.Op.EQUALS)
                    .value("flowA")
                    .build()
            );

            ArrayListTotal<Execution> filtered = executionRepository.find(Pageable.UNPAGED, tenant, filters);
            assertThat(filtered.getTotal()).isEqualTo(1L);
            assertThat(filtered.getFirst().getFlowId()).isEqualTo("flowA");
        } finally {
            executionRepository.delete(savedA);
            executionRepository.delete(savedB);
        }
    }

    @Test
    void shouldOnlyFindAsyncNormalKindWhenThereIsNoKindFilter() {
        // Given
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Execution normal = executionRepository.save(builder(tenant, State.Type.SUCCESS, "flowA").build());
        Execution playground = executionRepository.save(
            builder(tenant, State.Type.SUCCESS, "flowA").kind(ExecutionKind.PLAYGROUND).build()
        );

        try {
            List<QueryFilter> flowFilter = List.of(
                QueryFilter.builder()
                    .field(QueryFilter.Field.FLOW_ID)
                    .operation(QueryFilter.Op.EQUALS)
                    .value("flowA")
                    .build()
            );
            List<QueryFilter> kindFilter = List.of(
                QueryFilter.builder()
                    .field(QueryFilter.Field.KIND)
                    .operation(QueryFilter.Op.EQUALS)
                    .value(ExecutionKind.PLAYGROUND)
                    .build()
            );

            // When
            List<Execution> filtered = executionRepository.findAsync(tenant, flowFilter).collectList().block();
            List<Execution> unfiltered = executionRepository.findAsync(tenant, List.of()).collectList().block();
            List<Execution> byKind = executionRepository.findAsync(tenant, kindFilter).collectList().block();

            // Then
            assertThat(filtered).map(Execution::getId).containsExactly(normal.getId());
            assertThat(unfiltered).map(Execution::getId).containsExactly(normal.getId());
            assertThat(byKind).map(Execution::getId).containsExactly(playground.getId());
            assertThat(executionRepository.find(Pageable.UNPAGED, tenant, flowFilter)).hasSameSizeAs(filtered);
        } finally {
            executionRepository.delete(normal);
            executionRepository.delete(playground);
        }
    }

    // ---- SCOPE dashboard filter tests ----

    private static final String SCOPE_USER_EXECUTION_ID = "scope-user-exec";
    private static final String SCOPE_SYSTEM_EXECUTION_ID = "scope-system-exec";

    private static final Duration SCOPE_TEST_DURATION = Duration.ofSeconds(10);
    private static final Instant SCOPE_TEST_CREATE_DATE = Instant.now().minus(Duration.ofMinutes(5));

    private final Execution scopeUserExecution = Execution.builder()
        .id(SCOPE_USER_EXECUTION_ID)
        .namespace(NAMESPACE)
        .flowId("scope-test")
        .flowRevision(1)
        .state(
            new State(
                Type.SUCCESS, List.of(
                    new State.History(State.Type.CREATED, SCOPE_TEST_CREATE_DATE),
                    new State.History(Type.SUCCESS, SCOPE_TEST_CREATE_DATE.plus(SCOPE_TEST_DURATION))
                )
            )
        )
        .taskRunList(List.of())
        .build();

    private final Execution scopeSystemExecution = Execution.builder()
        .id(SCOPE_SYSTEM_EXECUTION_ID)
        .namespace(SystemFlowsConfiguration.DEFAULT_NAMESPACE)
        .flowId("scope-test")
        .flowRevision(1)
        .state(
            new State(
                Type.SUCCESS, List.of(
                    new State.History(State.Type.CREATED, SCOPE_TEST_CREATE_DATE),
                    new State.History(Type.SUCCESS, SCOPE_TEST_CREATE_DATE.plus(SCOPE_TEST_DURATION))
                )
            )
        )
        .taskRunList(List.of())
        .build();

    private record DashboardScopeFilterTestCase(
        QueryFilter queryFilter,
        List<String> expectedIds) {
    }

    private static QueryFilter scopeFilter(QueryFilter.Op op, Object value) {
        return QueryFilter.builder()
            .field(QueryFilter.Field.SCOPE)
            .operation(op)
            .value(value)
            .build();
    }

    static final List<DashboardScopeFilterTestCase> dashboardScopeFilterTestCases = List.of(
        new DashboardScopeFilterTestCase(scopeFilter(Op.EQUALS, USER), List.of(SCOPE_USER_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.EQUALS, SYSTEM), List.of(SCOPE_SYSTEM_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.NOT_EQUALS, USER), List.of(SCOPE_SYSTEM_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.NOT_EQUALS, SYSTEM), List.of(SCOPE_USER_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.IN, List.of(USER)), List.of(SCOPE_USER_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.IN, List.of(SYSTEM)), List.of(SCOPE_SYSTEM_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.IN, List.of(USER, SYSTEM)), List.of(SCOPE_USER_EXECUTION_ID, SCOPE_SYSTEM_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.NOT_IN, List.of(USER)), List.of(SCOPE_SYSTEM_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.NOT_IN, List.of(SYSTEM)), List.of(SCOPE_USER_EXECUTION_ID)),
        new DashboardScopeFilterTestCase(scopeFilter(Op.NOT_IN, List.of(USER, SYSTEM)), List.of())
    );

    @ParameterizedTest
    @FieldSource("dashboardScopeFilterTestCases")
    protected void dashboardFetchDataWithScopeFilter(DashboardScopeFilterTestCase testCase) throws IOException {
        // Given
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());

        executionRepository.save(scopeUserExecution.toBuilder().tenantId(tenantId).build());
        executionRepository.save(scopeSystemExecution.toBuilder().tenantId(tenantId).build());

        // When
        var now = ZonedDateTime.now();
        var dataFilter = Executions.builder()
            .type(Executions.class.getName())
            .columns(
                Map.of(
                    "id", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.ID).build()
                )
            )
            .build();
        dataFilter.updateWhereWithGlobalFilters(List.of(), now.minusHours(1), now);

        ArrayListTotal<Map<String, Object>> data = executionRepository.fetchData(dataFilter, new ChartQuery(tenantId, List.of(testCase.queryFilter()), now.minusHours(1), now, null));

        // Then
        List<String> returnedIds = data.stream().map(row -> (String) row.get("id")).toList();
        assertThat(returnedIds).containsExactlyInAnyOrderElementsOf(testCase.expectedIds());
    }

    @ParameterizedTest
    @FieldSource("dashboardScopeFilterTestCases")
    protected void dashboardFetchValueWithScopeFilter(DashboardScopeFilterTestCase testCase) throws IOException {
        // Given
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());

        executionRepository.save(scopeUserExecution.toBuilder().tenantId(tenantId).build());
        executionRepository.save(scopeSystemExecution.toBuilder().tenantId(tenantId).build());

        // When
        var now = ZonedDateTime.now();
        var dataFilter = ExecutionsKPI.builder()
            .type(ExecutionsKPI.class.getName())
            .columns(ColumnDescriptor.<ExecutionsKPI.Fields> builder().field(ExecutionsKPI.Fields.ID).agg(AggregationType.COUNT).build())
            .build();
        dataFilter.updateWhereWithGlobalFilters(List.of(), now.minusHours(1), now);

        Double value = executionRepository.fetchValue(dataFilter, new ChartQuery(tenantId, List.of(testCase.queryFilter()), now.minusHours(1), now, null), false);

        // Then
        assertThat(value).isEqualTo((double) testCase.expectedIds().size());
    }

    @ParameterizedTest
    @MethodSource("kindFilterExpectedTotals")
    protected void shouldCountTheSameExecutionsInChartAndTableForKindFilter(ExecutionKind kind, long expectedTotal) throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        Stream.of(
            Collections.nCopies(14, (ExecutionKind) null),
            Collections.nCopies(29, ExecutionKind.PLAYGROUND),
            Collections.nCopies(3, ExecutionKind.TEST)
        )
            .flatMap(List::stream)
            .forEach(executionKind -> executionRepository.save(builder(tenantId, Type.SUCCESS, "flowA").kind(executionKind).build()));

        List<QueryFilter> filters = kind == null ? List.of()
            : List.of(QueryFilter.builder().field(Field.KIND).operation(Op.EQUALS).value(kind).build());
        var startDate = ZonedDateTime.now().minusHours(1);
        var endDate = ZonedDateTime.now().plusMinutes(1);
        var chart = Executions.builder()
            .type(Executions.class.getName())
            .columns(
                Map.of(
                    "date", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.START_DATE).build(),
                    "state", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.STATE).build(),
                    "total", ColumnDescriptor.<Executions.Fields> builder().agg(AggregationType.COUNT).build()
                )
            )
            .build();
        chart.updateWhereWithGlobalFilters(List.of(), startDate, endDate);

        long tableTotal = executionRepository.find(Pageable.from(1, 1), tenantId, filters).getTotal();
        long chartTotal = executionRepository.fetchData(chart, new ChartQuery(tenantId, filters, startDate, endDate, null)).stream()
            .mapToLong(row -> ((Number) row.get("total")).longValue())
            .sum();

        assertThat(chartTotal).isEqualTo(tableTotal);
        assertThat(chartTotal).isEqualTo(expectedTotal);
    }

    static Stream<Arguments> kindFilterExpectedTotals() {
        return Stream.of(
            Arguments.of(null, 14L),
            // NORMAL currently matches 0 because normal executions have a null kind: https://github.com/kestra-io/kestra/issues/21536
            Arguments.of(ExecutionKind.NORMAL, 0L),
            Arguments.of(ExecutionKind.PLAYGROUND, 29L),
            Arguments.of(ExecutionKind.TEST, 3L)
        );
    }

    @Test
    protected void shouldCountNonNormalExecutionsWhenKindFilterIsNested() throws IOException {
        var tenantId = TestsUtils.randomTenant(this.getClass().getSimpleName());
        executionRepository.save(builder(tenantId, Type.SUCCESS, "flowA").kind(ExecutionKind.PLAYGROUND).build());
        executionRepository.save(builder(tenantId, Type.SUCCESS, "flowA").kind(ExecutionKind.TEST).build());

        var nestedKindFilter = Or.<Executions.Fields> builder()
            .field(Executions.Fields.STATE)
            .values(
                List.of(
                    Or.<Executions.Fields> builder()
                        .field(Executions.Fields.STATE)
                        .values(List.of(EqualTo.<Executions.Fields> builder().field(Executions.Fields.KIND).value(ExecutionKind.PLAYGROUND.name()).build()))
                        .build(),
                    EqualTo.<Executions.Fields> builder().field(Executions.Fields.KIND).value(ExecutionKind.TEST.name()).build()
                )
            )
            .build();
        var startDate = ZonedDateTime.now().minusHours(1);
        var endDate = ZonedDateTime.now().plusMinutes(1);
        var chart = Executions.builder()
            .type(Executions.class.getName())
            .columns(Map.of("total", ColumnDescriptor.<Executions.Fields> builder().agg(AggregationType.COUNT).build()))
            .where(List.of(nestedKindFilter))
            .build();
        var kpi = ExecutionsKPI.builder()
            .type(ExecutionsKPI.class.getName())
            .columns(ColumnDescriptor.<ExecutionsKPI.Fields> builder().field(ExecutionsKPI.Fields.ID).agg(AggregationType.COUNT).build())
            .where(List.of(nestedKindFilter))
            .build();

        assertThat(executionRepository.fetchData(chart, new ChartQuery(tenantId, List.of(), startDate, endDate, null)))
            .singleElement()
            .extracting(row -> ((Number) row.get("total")).longValue())
            .isEqualTo(2L);
        assertThat(executionRepository.fetchValue(kpi, new ChartQuery(tenantId, List.of(), startDate, endDate, null), false)).isEqualTo(2.0);
    }

    @Test
    protected void findWithDateFilter() {
        var tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());

        ZonedDateTime windowStart = ZonedDateTime.now().minusHours(3);
        ZonedDateTime windowEnd = ZonedDateTime.now().minusHours(2);
        // 2h30m ago — strictly inside [3h ago, 2h ago]
        ZonedDateTime midWindow = ZonedDateTime.now().minusMinutes(150);

        // Execution A: started inside window, ended after window
        State stateA = State.of(
            Type.SUCCESS, List.of(
                new State.History(Type.CREATED, midWindow.toInstant()),
                new State.History(Type.SUCCESS, Instant.now())
            )
        );
        var execA = Execution.builder()
            .id(IdUtils.create())
            .namespace(NAMESPACE)
            .tenantId(tenant)
            .flowId(FLOW)
            .flowRevision(1)
            .kind(ExecutionKind.NORMAL)
            .state(stateA)
            .build();
        executionRepository.save(execA);

        // Execution B: started before window, ended inside window
        State stateB = State.of(
            Type.SUCCESS, List.of(
                new State.History(Type.CREATED, ZonedDateTime.now().minusHours(4).toInstant()),
                new State.History(Type.SUCCESS, midWindow.toInstant())
            )
        );
        var execB = Execution.builder()
            .id(IdUtils.create())
            .namespace(NAMESPACE)
            .tenantId(tenant)
            .flowId(FLOW)
            .flowRevision(1)
            .kind(ExecutionKind.NORMAL)
            .state(stateB)
            .build();
        executionRepository.save(execB);

        List<QueryFilter> windowFilters = List.of(
            QueryFilter.builder().field(Field.START_DATE).operation(Op.GREATER_THAN_OR_EQUAL_TO).value(windowStart).build(),
            QueryFilter.builder().field(Field.END_DATE).operation(Op.LESS_THAN_OR_EQUAL_TO).value(windowEnd).build()
        );

        // START_DATE mode: only A (A.start in window; B.start before window)
        var resultStart = executionRepository.find(Pageable.UNPAGED, tenant, windowFilters, DateFilter.START_DATE);
        assertThat(resultStart).hasSize(1);
        assertThat(resultStart.getFirst().getId()).isEqualTo(execA.getId());

        // END_DATE mode: only B (B.end in window; A.end after window)
        var resultEnd = executionRepository.find(Pageable.UNPAGED, tenant, windowFilters, DateFilter.END_DATE);
        assertThat(resultEnd).hasSize(1);
        assertThat(resultEnd.getFirst().getId()).isEqualTo(execB.getId());

        // START_OR_END_DATE mode: both A and B
        var resultBoth = executionRepository.find(Pageable.UNPAGED, tenant, windowFilters, DateFilter.START_OR_END_DATE);
        assertThat(resultBoth).hasSize(2);
        assertThat(resultBoth).extracting(Execution::getId)
            .containsExactlyInAnyOrder(execA.getId(), execB.getId());
    }
}
