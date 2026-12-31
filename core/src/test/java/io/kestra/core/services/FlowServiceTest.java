package io.kestra.core.services;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.reflect.FieldUtils;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.validations.ValidateConstraintViolation;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.ConcurrencyLimitRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.FlowTopologyRepositoryInterface;
import io.kestra.core.runners.ConcurrencyLimit;
import io.kestra.core.runners.pebble.PebbleExpressionService;
import io.kestra.core.runners.pebble.PebbleFunction;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.scheduler.events.TriggerCreated;
import io.kestra.core.scheduler.events.TriggerDeleted;
import io.kestra.core.scheduler.events.TriggerUpdated;
import io.kestra.core.scheduler.events.TriggerEvent;
import io.kestra.core.scheduler.events.TriggerFlowRevisionUpdated;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.flow.Subflow;
import io.kestra.plugin.core.trigger.Schedule;
import io.kestra.plugin.core.trigger.Webhook;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

@KestraTest
@Execution(ExecutionMode.SAME_THREAD)
class FlowServiceTest {
    private static final String TEST_NAMESPACE = "io.kestra.unittest";

    @Inject
    private FlowService flowService;
    @Inject
    private FlowRepositoryInterface flowRepository;
    @Inject
    private FlowTopologyRepositoryInterface flowTopologyRepository;
    @Inject
    private BroadcastQueueInterface<FlowInterface> flowQueue;
    @Inject
    private TriggerEventQueue triggerEventQueue;
    @Inject
    private ConcurrencyLimitRepositoryInterface concurrencyLimitRepository;
    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    private static FlowWithSource create(String flowId, String taskId, Integer revision) {
        return create(null, TEST_NAMESPACE, flowId, taskId, revision);
    }

    private static FlowWithSource create(String tenantId, String namespace, String flowId, String taskId, Integer revision) {
        FlowWithSource flow = FlowWithSource.builder()
            .id(flowId)
            .namespace(namespace)
            .tenantId(tenantId)
            .revision(revision)
            .tasks(
                Collections.singletonList(
                    Return.builder()
                        .id(taskId)
                        .type(Return.class.getName())
                        .format(Property.ofValue("test"))
                        .build()
                )
            )
            .build();

        return flow.toBuilder().source(flow.sourceOrGenerateIfNull()).build();
    }

    @Test
    void shouldReturnTrueWhenValidatingFlow() {
        // Given
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: This is a message
            """;
        // When
        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.getFirst()).isEqualTo(new ValidateConstraintViolation(0, null, "io.kestra.unittest", "test", false, List.of(), List.of(), List.of(), null));
    }

    @Test
    void shouldReturnTrueWhenValidatingFlowWithFilename() {
        // Given
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: This is a message
            """;
        // When
        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource("flow.yaml", source)));

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.getFirst()).isEqualTo(new ValidateConstraintViolation(0, "flow.yaml", "io.kestra.unittest", "test", false, List.of(), List.of(), List.of(), null));
    }

    @Test
    void shouldReturnConstraintWhenFlowUsesRemovedPluginDefaults() {
        // Given
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: This is a message
            pluginDefaults:
              - type: io.kestra.plugin.core.log.Log
                values:
                  level: WARN
            """;

        // When
        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getErrors()).extracting(ValidationError::toLine).anyMatch(line -> line.contains("pluginDefaults"));
    }

    @Test
    void importFlow() throws FlowProcessingException {
        String source = """
            id: import
            namespace: some.namespace
            tasks:
            - id: task
              type: io.kestra.plugin.core.log.Log
              message: Hello""";
        FlowWithSource importFlow = flowService.importFlow("my-tenant", source);

        assertThat(importFlow.getId()).isEqualTo("import");
        assertThat(importFlow.getNamespace()).isEqualTo("some.namespace");
        assertThat(importFlow.getRevision()).isEqualTo(1);
        assertThat(importFlow.getTasks().size()).isEqualTo(1);
        assertThat(importFlow.getTasks().getFirst().getId()).isEqualTo("task");

        Optional<FlowWithSource> fromDb = flowRepository.findByIdWithSource("my-tenant", "some.namespace", "import", Optional.empty());
        assertThat(fromDb.isPresent()).isTrue();
        assertThat(fromDb.get().getRevision()).isEqualTo(1);
        assertThat(fromDb.get().getSource()).isEqualTo(source);

        source = source.replace("id: task", "id: replaced_task");
        importFlow = flowService.importFlow("my-tenant", source);
        assertThat(importFlow.getRevision()).isEqualTo(2);
        assertThat(importFlow.getTasks().size()).isEqualTo(1);
        assertThat(importFlow.getTasks().getFirst().getId()).isEqualTo("replaced_task");

        fromDb = flowRepository.findByIdWithSource("my-tenant", "some.namespace", "import", Optional.empty());
        assertThat(fromDb.isPresent()).isTrue();
        assertThat(fromDb.get().getRevision()).isEqualTo(2);
        assertThat(fromDb.get().getSource()).isEqualTo(source);
    }

    @Test
    void importFlow_DryRun() throws FlowProcessingException {
        String oldSource = """
            id: import_dry
            namespace: some.namespace
            tasks:
            - id: task
              type: io.kestra.plugin.core.log.Log
              message: Hello""";
        FlowWithSource importFlow = flowService.importFlow("my-tenant", oldSource);

        assertThat(importFlow.getId()).isEqualTo("import_dry");
        assertThat(importFlow.getNamespace()).isEqualTo("some.namespace");
        assertThat(importFlow.getRevision()).isEqualTo(1);
        assertThat(importFlow.getTasks().size()).isEqualTo(1);
        assertThat(importFlow.getTasks().getFirst().getId()).isEqualTo("task");

        Optional<FlowWithSource> fromDb = flowRepository.findByIdWithSource("my-tenant", "some.namespace", "import_dry", Optional.empty());
        assertThat(fromDb.isPresent()).isTrue();
        assertThat(fromDb.get().getRevision()).isEqualTo(1);
        assertThat(fromDb.get().getSource()).isEqualTo(oldSource);

        String newSource = oldSource.replace("id: task", "id: replaced_task");
        importFlow = flowService.importFlow("my-tenant", newSource, true);
        assertThat(importFlow.getRevision()).isEqualTo(2);
        assertThat(importFlow.getTasks().size()).isEqualTo(1);
        assertThat(importFlow.getTasks().getFirst().getId()).isEqualTo("replaced_task");

        fromDb = flowRepository.findByIdWithSource("my-tenant", "some.namespace", "import_dry", Optional.empty());
        assertThat(fromDb.isPresent()).isTrue();
        assertThat(fromDb.get().getRevision()).isEqualTo(1);
        assertThat(fromDb.get().getSource()).isEqualTo(oldSource);
    }

    @Test
    void importFlow_ShouldEmitTriggerCreatedEventForNewTriggerInSyncedFlow() throws FlowProcessingException, QueueException {
        reset(triggerEventQueue);

        String source = """
            id: import_with_trigger
            namespace: some.namespace
            triggers:
              - id: daily
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 6 * * *"
            tasks:
              - id: task
                type: io.kestra.plugin.core.log.Log
                message: Hello""";

        flowService.importFlow("my-tenant", source);
        verify(triggerEventQueue).send(any());

    }

    @Test
    void shouldNotEmitTriggerEventWhenReimportingUnchangedFlow() throws FlowProcessingException, QueueException {
        String source = """
            id: %s
            namespace: %s
            triggers:
              - id: daily
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 6 * * *"
            tasks:
              - id: task
                type: io.kestra.plugin.core.log.Log
                message: Hello""".formatted(IdUtils.create(), TEST_NAMESPACE);

        FlowWithSource imported = flowService.importFlow("my-tenant", source);
        reset(triggerEventQueue);

        FlowWithSource reimported = flowService.importFlow("my-tenant", source);

        assertThat(reimported.getRevision()).isEqualTo(imported.getRevision());
        verify(triggerEventQueue, never()).send(any());
    }

    @Test
    void shouldNotEmitTriggerEventWhenUpdatingUnchangedFlow() throws FlowProcessingException, QueueException {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        reset(triggerEventQueue);

        FlowWithSource updated = flowService.update(GenericFlow.of(created), created);

        assertThat(updated.getRevision()).isEqualTo(created.getRevision());
        verify(triggerEventQueue, never()).send(any());
    }

    @Test
    void findByNamespacePrefix() {
        FlowWithSource exactMatch = create(null, "prefix.namespace", "prefixExact", "test", 1);
        flowRepository.create(GenericFlow.of(exactMatch));

        FlowWithSource childMatch = create(null, "prefix.namespace.child", "prefixChild", "test", 1);
        flowRepository.create(GenericFlow.of(childMatch));

        FlowWithSource similarPrefix = create(null, "prefix.namespace2", "prefixSimilar", "test", 1);
        flowRepository.create(GenericFlow.of(similarPrefix));

        FlowWithSource differentNs = create(null, "other.namespace", "prefixOther", "test", 1);
        flowRepository.create(GenericFlow.of(differentNs));

        List<Flow> results = flowService.findByNamespacePrefix(null, "prefix.namespace");

        assertThat(results)
            .hasSize(2)
            .extracting(Flow::getId)
            .containsExactlyInAnyOrder("prefixExact", "prefixChild");
    }

    @Test
    void findById() {
        FlowWithSource flow = create("findByIdTest", "test", 1);
        FlowWithSource saved = flowRepository.create(GenericFlow.of(flow));
        assertThat(flowService.findById(null, saved.getNamespace(), saved.getId()).isPresent()).isTrue();
    }

    @Test
    void shouldLocateAMissingPropertyOfANestedTaskByJsonPointer() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: seq
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: first
                    type: io.kestra.plugin.core.log.Log
                    message: ok
                  - id: second
                    type: io.kestra.plugin.core.log.Log
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer, ValidationError::detail)
            .containsExactly(tuple("/tasks/0/tasks/1/message", "must not be null"));
    }

    @Test
    void shouldLocateAnUnknownPropertyByJsonPointer() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: ok
                unknownProp: nope
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer)
            .containsExactly("/tasks/0/unknownProp");
    }

    @Test
    void shouldReportUnknownAndMissingPropertiesTogether() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: Hi
                colour: purple
              - id: nested
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: silent
                    type: io.kestra.plugin.core.log.Log
                    shade: dark
            triggers:
              - id: daily
                type: io.kestra.plugin.core.trigger.Schedule
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer)
            .containsExactlyInAnyOrder("/tasks/0/colour", "/tasks/1/tasks/0/shade", "/tasks/1/tasks/0/message", "/triggers/0/cron");
    }

    @Test
    void shouldReportEveryProblemAroundAnInvalidTypeAtItsSourcePosition() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: Hi
                colour: purple
              - id: ghost
                type: io.kestra.plugin.core.log.Nope
                shade: dark
              - id: silent
                type: io.kestra.plugin.core.log.Log
            triggers:
              - id: daily
                type: io.kestra.plugin.core.trigger.Schedule
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer)
            .containsExactlyInAnyOrder("/tasks/0/colour", "/tasks/1/type", "/tasks/2/message", "/triggers/0/cron");
    }

    @Test
    void shouldKeepUnknownPropertiesWhenAnotherParseErrorFollows() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            disabled: maybe
            tasks:
              - id: hello
                type: io.kestra.plugin.core.log.Log
                message: Hi
                colour: purple
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer)
            .containsExactlyInAnyOrder("/tasks/0/colour", "/disabled");
    }

    @Test
    void shouldReportAYamlSyntaxErrorAsAnError() {
        String source = """
            id: test
            namespace: [io.kestra.unittest
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors()).singleElement()
            .extracting(ValidationError::detail).asString().startsWith("YAML parsing error");
    }

    @Test
    void shouldLocateAnInvalidTypeOnItsTypeProperty() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            tasks:
              - id: log
                type: io.kestra.plugin.core.debug.UnknownTask
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .singleElement()
            .satisfies(error ->
            {
                assertThat(error.detail())
                    .startsWith("Invalid type: io.kestra.plugin.core.debug.UnknownTask\n")
                    .contains("No plugin registered for the defined type: 'io.kestra.plugin.core.debug.UnknownTask'");
                assertThat(error.pointer()).isEqualTo("/tasks/0/type");
                assertThat(error.path()).isEqualTo("tasks[0].type");
            });
    }

    @Test
    void shouldKeepInvalidTypeDetailsIndependentOfRecoveredListIndices() {
        String source = """
            id: test
            namespace: io.kestra.unittest
            inputs:
              - id: first
                type: BOOLEAN
              - id: second
                type: BOOLEAN
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: Hello
            """;

        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        assertThat(results.getFirst().getErrors())
            .extracting(ValidationError::pointer, ValidationError::path)
            .containsExactly(tuple("/inputs/0/type", "inputs[0].type"), tuple("/inputs/1/type", "inputs[1].type"));
        assertThat(results.getFirst().getErrors()).allSatisfy(error ->
        {
            assertThat(error.detail())
                .startsWith("Invalid type: BOOLEAN\nCould not resolve type id 'BOOLEAN'")
                .contains("known type ids = [", "BOOL,");
        });
        assertThat(results.getFirst().getErrors().get(1).detail()).doesNotContain("ArrayList[0]");
    }

    @Test
    void shouldReturnValidationForRunnablePropsOnFlowable() {
        // Given
        String source = """
            id: dolphin_164914
            namespace: company.team

            tasks:
              - id: for
                type: io.kestra.plugin.core.flow.Loop
                values: [1, 2, 3]
                workerSelector:
                  tags:
                    - toto
                timeout: PT10S
                taskCache:
                  enabled: true
                tasks:
                - id: hello
                  type: io.kestra.plugin.core.log.Log
                  message: Hello World! 🚀
                  workerSelector:
                    tags:
                      - toto
                  timeout: PT10S
                  taskCache:
                    enabled: true
            """;

        // When
        List<ValidateConstraintViolation> results = flowService.validate("my-tenant", List.of(new FlowSource(null, source)));

        // Then
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getWarnings()).hasSize(3);
        assertThat(results.getFirst().getWarnings()).containsExactlyInAnyOrder(
            "The task 'for' cannot use the 'timeout' property as it's only relevant for runnable tasks.",
            "The task 'for' cannot use the 'taskCache' property as it's only relevant for runnable tasks.",
            "The task 'for' cannot use the 'workerSelector' property as it's only relevant for runnable tasks."
        );
    }

    @Test
    void shouldReturnEmptyListGivenFlowWithNoChecks() {
        // Given
        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of());

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnCheckWhenConditionEvaluatesFalse() {
        // Given
        Check failingCheck = Check.builder()
            .when("{{ false }}")
            .message("fail")
            .behavior(Check.Behavior.FAIL_EXECUTION)
            .build();
        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(failingCheck));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).hasSize(1);
        assertThat(result.getFirst()).isEqualTo(failingCheck);
    }

    @Test
    void shouldReturnEmptyListWhenConditionEvaluatesTrue() {
        // Given
        Check passingCheck = Check.builder()
            .when("{{ true }}")
            .message("pass")
            .behavior(Check.Behavior.FAIL_EXECUTION)
            .build();
        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(passingCheck));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnCheckWithErrorMessageWhenExceptionThrown() {
        // Given
        Check check = Check.builder()
            .when("{{ invalidFunction() }}")
            .message("ignored")
            .behavior(Check.Behavior.FAIL_EXECUTION)
            .build();
        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(check));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).hasSize(1);
        Check errorCheck = result.getFirst();
        assertThat(errorCheck.getBehavior()).isEqualTo(Check.Behavior.BLOCK_EXECUTION);
        assertThat(errorCheck.getStyle()).isEqualTo(Check.Style.ERROR);
        assertThat(errorCheck.getMessage()).contains("Failed to evaluate check condition. Cause:");
        assertThat(flowService.getFailedChecks(flow, Map.of(), false))
            .extracting(Check::getMessage)
            .containsExactly("Failed to evaluate check condition.");
    }

    @Test
    void shouldHandleMultipleChecksWithMixedResults() {
        // Given
        Check passCheck = Check.builder().when("{{ true }}").message("pass").build();
        Check failCheck = Check.builder().when("{{ false }}").message("fail").build();
        Check exceptionCheck = Check.builder().when("{{ invalidFunction }}").message("exception").build();

        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(passCheck, failCheck, exceptionCheck));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).hasSize(2);
        assertThat(result).contains(failCheck);
        assertThat(result)
            .anyMatch(
                c -> c.getMessage().contains("Failed to evaluate check condition") &&
                    c.getBehavior() == Check.Behavior.BLOCK_EXECUTION &&
                    c.getStyle() == Check.Style.ERROR
            );
    }

    @Test
    void shouldAcceptExpressionWithFlowWhenRenderingChecks() {
        // Given
        Check passCheck = Check.builder().when("{{ flow.id == 'test' }}").message("pass").build();

        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(passCheck));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When
        List<Check> result = flowService.getFailedChecks(flow, Map.of());

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldResolveNestedFormInputPathWhenRenderingChecks() {
        // Given a check referencing a FORM child via its nested path, e.g. {{ inputs.environment.region }}
        Check check = Check.builder()
            .when("{{ inputs.environment.region == 'EU' }}")
            .message("region must be EU")
            .behavior(Check.Behavior.FAIL_EXECUTION)
            .build();
        Flow flow = mock(Flow.class);
        when(flow.getChecks()).thenReturn(List.of(check));
        when(flow.getNamespace()).thenReturn("io.kestra.unittest");
        when(flow.getId()).thenReturn("test");

        // When inputs are passed as the NESTED map (what ExecutionController/CreateExecutionForm hand in
        // for FORM inputs, via MapUtils.flattenToNestedMap), the nested path resolves...
        List<Check> nestedEu = flowService.getFailedChecks(flow, Map.of("environment", Map.of("region", "EU")));
        List<Check> nestedUs = flowService.getFailedChecks(flow, Map.of("environment", Map.of("region", "US")));

        // Then EU satisfies the condition (no failed check) and US fails it.
        assertThat(nestedEu).isEmpty();
        assertThat(nestedUs).containsExactly(check);

        // And a flat-dotted map (the un-nested form) cannot resolve the path — proving the nesting is required.
        List<Check> flatDotted = flowService.getFailedChecks(flow, Map.of("environment.region", "EU"));
        assertThat(flatDotted).isNotEmpty();
    }

    @Test
    void create() throws FlowProcessingException, QueueException, InterruptedException {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace("io.kestra.unittest").flowId(subflow.getId()).build()))
            .triggers(List.of(Schedule.builder().id("test").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();

        CountDownLatch countDownLatch = new CountDownLatch(1);
        flowQueue.addListener(f ->
        {
            if (f.getId().equals(flow.getId())) {
                countDownLatch.countDown();
            }
        });

        // The fixture flow is created through the repository, not the service: creating it through the
        // service would schedule a second topology recomputation that owns the flow->subflow edge in both
        // directions and can race with the recomputation asserted below (a separate, cross-flow race that
        // idempotent recomputation of a single flow does not address). This test asserts the recomputation
        // triggered by 'flow', not by 'subflow'.
        flowRepository.create(GenericFlow.of(subflow));
        flowService.create(GenericFlow.of(flow));

        // check that it has been created
        Optional<FlowWithSource> fromDb = flowRepository.findByIdWithSource(flow.getTenantId(), flow.getNamespace(), flow.getId(), Optional.empty());
        assertThat(fromDb).isPresent();
        assertThat(fromDb.get().getRevision()).isEqualTo(1);

        // check that topology has been inserted
        List<FlowTopology> topo = await()
            .atMost(Duration.ofSeconds(10))
            .until(
                () -> flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false),
                it -> !it.isEmpty()
            );
        assertThat(topo).hasSize(1);
        assertThat(topo.getFirst().getSource().getId()).isEqualTo(flow.getId());
        assertThat(topo.getFirst().getDestination().getId()).isEqualTo(subflow.getId());

        // check that triggers have been sent
        verify(triggerEventQueue).send(any());

        // check that the flow has been sent to the queue
        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
    }

    @Test
    void update() throws FlowProcessingException, QueueException, InterruptedException {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();

        CountDownLatch countDownLatch = new CountDownLatch(2);
        flowQueue.addListener(f ->
        {
            if (f.getId().equals(flow.getId())) {
                countDownLatch.countDown();
            }
        });

        // See create() above for why the fixture is created through the repository, not the service.
        flowRepository.create(GenericFlow.of(subflow));
        flowService.create(GenericFlow.of(flow));
        Flow updated = flow.toBuilder()
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace("io.kestra.unittest").flowId(subflow.getId()).build()))
            .triggers(List.of(Schedule.builder().id("test").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();
        flowService.update(GenericFlow.of(updated), GenericFlow.of(flow));

        // check that it has been created then updated
        Optional<FlowWithSource> fromDb = flowRepository.findByIdWithSource(flow.getTenantId(), flow.getNamespace(), flow.getId(), Optional.empty());
        assertThat(fromDb).isPresent();
        assertThat(fromDb.get().getRevision()).isEqualTo(2);

        // check that topology has been inserted
        List<FlowTopology> topo = await()
            .atMost(Duration.ofSeconds(10))
            .until(
                () -> flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false),
                it -> !it.isEmpty()
            );
        assertThat(topo).hasSize(1);
        assertThat(topo.getFirst().getSource().getId()).isEqualTo(flow.getId());
        assertThat(topo.getFirst().getDestination().getId()).isEqualTo(subflow.getId());

        // check that triggers have been sent
        verify(triggerEventQueue).send(any());

        // check that the flow has been sent to the queue 2x
        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
    }

    @Test
    void delete() throws FlowProcessingException, QueueException, InterruptedException {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace("io.kestra.unittest").flowId(subflow.getId()).build()))
            .triggers(List.of(Schedule.builder().id("test").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();

        CountDownLatch countDownLatch = new CountDownLatch(2);
        flowQueue.addListener(f ->
        {
            if (f.getId().equals(flow.getId())) {
                countDownLatch.countDown();
            }
        });

        // See create() above for why the fixture is created through the repository, not the service.
        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource created = flowService.create(GenericFlow.of(flow));

        // be sure that topology and triggers have been computed
        await()
            .atMost(Duration.ofSeconds(10))
            .until(() -> !flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false).isEmpty());
        verify(triggerEventQueue).send(any());
        reset(triggerEventQueue);

        flowService.delete(created);

        // check that it has been deleted
        Optional<FlowWithSource> fromDb = flowRepository.findByIdWithSource(flow.getTenantId(), flow.getNamespace(), flow.getId(), Optional.empty());
        assertThat(fromDb).isEmpty();

        // check that topology has been removed
        await()
            .atMost(Duration.ofSeconds(10))
            .until(() -> flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false).isEmpty());

        // check that triggers have been removed
        verify(triggerEventQueue).send(any());

        // check that the flow has been sent to the queue 2x
        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
    }

    @Test
    void shouldRejectSubflowCycleAcrossTwoFlows() throws FlowProcessingException, QueueException {
        // Given flow B, which Subflow-calls a not-yet-created flow A (#18491/#18492: two flows calling
        // each other via Subflow save fine today and recurse without bound)
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(flowAId).build()))
            .build();
        flowService.create(GenericFlow.of(flowB));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId)));

        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(flowBId).build()))
            .build();

        // When saving flow A closes the A -> B -> A cycle, then it must be rejected rather than silently
        // creating an execution loop
        assertThatThrownBy(() -> flowService.create(GenericFlow.of(flowA)))
            .isInstanceOf(jakarta.validation.ConstraintViolationException.class)
            .hasMessageContaining("Cyclic flow dependency detected");
    }

    @Test
    void shouldRejectFlowTriggerCycleAcrossTwoFlows() throws FlowProcessingException, QueueException {
        // Given flow B, whose Flow trigger unconditionally dependsOn a not-yet-created flow A (the exact
        // shape reported in #18492)
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("b")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_a")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowAId).build()))
                        .build()
                )
            )
            .build();
        flowService.create(GenericFlow.of(flowB));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId)));

        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("a")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_b")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowBId).build()))
                        .build()
                )
            )
            .build();

        // When saving flow A closes the A -> B -> A cycle via Flow triggers
        assertThatThrownBy(() -> flowService.create(GenericFlow.of(flowA)))
            .isInstanceOf(jakarta.validation.ConstraintViolationException.class)
            .hasMessageContaining("Cyclic flow dependency detected");
    }

    @Test
    void shouldNotRejectTemplatedSubflowEdgeEvenWhenItWouldOtherwiseCloseACycle() throws FlowProcessingException, QueueException {
        // Given flow B, which unconditionally Subflow-calls flow A
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(flowAId).build()))
            .build();
        flowService.create(GenericFlow.of(flowB));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId)));

        // When flow A's Subflow call back to B is templated — unresolvable without executing the flow —
        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace("{{ inputs.ns }}").flowId("{{ inputs.id }}").build()))
            .build();

        // Then it must not be rejected as a cycle
        flowService.create(GenericFlow.of(flowA));
        assertThat(flowRepository.findById(flowA.getTenantId(), flowA.getNamespace(), flowA.getId())).isPresent();
    }

    @Test
    void shouldNotRejectConditionalFlowTriggerEdgeEvenWhenItWouldOtherwiseCloseACycle() throws FlowProcessingException, QueueException {
        // Given flow B, whose Flow trigger unconditionally dependsOn flow A
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("b")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_a")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowAId).build()))
                        .build()
                )
            )
            .build();
        flowService.create(GenericFlow.of(flowB));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId)));

        // When flow A's Flow trigger back to B carries a 'when' — a cycle that may be intentional and
        // terminating, which this static check cannot decide either way —
        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("a")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_b")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .when("{{ trigger.outputs.state == 'SUCCESS' }}")
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowBId).build()))
                        .build()
                )
            )
            .build();

        // Then it must not be rejected as a cycle here — kestra.execution.depth.max-depth bounds it instead
        flowService.create(GenericFlow.of(flowA));
        assertThat(flowRepository.findById(flowA.getTenantId(), flowA.getNamespace(), flowA.getId())).isPresent();
    }

    @Test
    void shouldNotRejectCycleWhenTheDependsOnEntryItselfIsConditional() throws FlowProcessingException, QueueException {
        // Given flow B, whose Flow trigger unconditionally dependsOn flow A
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("b")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_a")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowAId).build()))
                        .build()
                )
            )
            .build();
        flowService.create(GenericFlow.of(flowB));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId)));

        // When flow A's trigger has no 'when' of its own, but the dependsOn entry naming B does —
        // conditional at the entry level rather than the trigger level, the other place this can hide
        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("a")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_b")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(
                            List.of(
                                io.kestra.plugin.core.trigger.Flow.Dependency.builder()
                                    .namespace(TEST_NAMESPACE)
                                    .flowId(flowBId)
                                    .when(Property.ofExpression("{{ trigger.outputs.state == 'SUCCESS' }}"))
                                    .build()
                            )
                        )
                        .build()
                )
            )
            .build();

        // Then it must not be rejected as a cycle here — kestra.execution.depth.max-depth bounds it instead
        flowService.create(GenericFlow.of(flowA));
        assertThat(flowRepository.findById(flowA.getTenantId(), flowA.getNamespace(), flowA.getId())).isPresent();
    }

    @Test
    void shouldNotConsiderDraftFlowEdgesWhenCheckingForCycles() throws FlowProcessingException, QueueException {
        // Given flow B saved as a DRAFT, whose Flow trigger unconditionally dependsOn a not-yet-created
        // flow A. Drafts skip the cycle check on their own save (like every other validation), and their
        // edges must also not count when a LATER, unrelated flow is checked.
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        String draftBSource = """
            id: %s
            namespace: %s
            draft: true
            tasks:
              - id: t
                type: io.kestra.plugin.core.log.Log
                message: b
            triggers:
              - id: on_a
                type: io.kestra.plugin.core.trigger.Flow
                dependsOn:
                  - namespace: %s
                    flowId: %s
            """.formatted(flowBId, TEST_NAMESPACE, TEST_NAMESPACE, flowAId);
        flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, draftBSource));
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.findLatestRevision(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowBId).isPresent());

        // When flow A's Flow trigger unconditionally dependsOn B — which would close a cycle if B's
        // draft edge counted
        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("t").type(Return.class.getName()).format(Property.ofValue("a")).build()))
            .triggers(
                List.of(
                    io.kestra.plugin.core.trigger.Flow.builder()
                        .id("on_b")
                        .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                        .dependsOn(List.of(io.kestra.plugin.core.trigger.Flow.Dependency.builder().namespace(TEST_NAMESPACE).flowId(flowBId).build()))
                        .build()
                )
            )
            .build();

        // Then it must not be rejected — B is still a draft, so its edges do not count yet
        flowService.create(GenericFlow.of(flowA));
        assertThat(flowRepository.findById(flowA.getTenantId(), flowA.getNamespace(), flowA.getId())).isPresent();
    }

    @Test
    void shouldRecomputeTopologyFromCurrentStateWhenReplayingAnOlderRevision() {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();

        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource revision1 = flowRepository.create(GenericFlow.of(flow));
        Flow withSubflowTask = flow.toBuilder()
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();
        flowRepository.update(GenericFlow.of(withSubflowTask), revision1);

        // Replaying updateTopologies() with the stale revision-1 object must still compute the edges of
        // whatever is currently persisted (revision 2), not of the argument it was called with.
        flowService.updateTopologies(revision1.getTenantId(), List.of(revision1));

        List<FlowTopology> topo = flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false);
        assertThat(topo).hasSize(1);
        assertThat(topo.getFirst().getSource().getId()).isEqualTo(flow.getId());
        assertThat(topo.getFirst().getDestination().getId()).isEqualTo(subflow.getId());
    }

    @Test
    void shouldNotCreateEdgeTowardsDeletedFlow() {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();

        FlowWithSource subflowRevision1 = flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource flowRevision1 = flowRepository.create(GenericFlow.of(flow));
        flowRepository.delete(subflowRevision1);

        flowService.updateTopologies(flowRevision1.getTenantId(), List.of(flowRevision1));

        assertThat(flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false)).isEmpty();
    }

    @Test
    void shouldRemoveTheEdgesOfADeletedFlowWithoutLoadingTheOtherFlows() {
        // its own tenant, as the other tests may still be computing topologies in the background
        String tenantId = IdUtils.create().toLowerCase();
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();
        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource created = flowRepository.create(GenericFlow.of(flow));
        flowService.updateTopologies(created.getTenantId(), List.of(created));
        assertThat(edgesOf(flow)).hasSize(1);
        FlowWithSource deleted = flowRepository.delete(created);

        FlowRepositoryInterface realFlowRepository = flowService.flowRepository;
        FlowRepositoryInterface spiedFlowRepository = spy(realFlowRepository);
        flowService.flowRepository = spiedFlowRepository;
        try {
            flowService.updateTopologies(deleted.getTenantId(), List.of(deleted));
        } finally {
            flowService.flowRepository = realFlowRepository;
        }

        assertThat(edgesOf(flow)).isEmpty();
        verify(spiedFlowRepository, never()).findAllWithSourceWithNoAcl(tenantId);

        // a late deletion must not remove the edges of the flow once it is recreated
        flowRepository.create(GenericFlow.of(flow));
        flowService.updateTopologies(deleted.getTenantId(), List.of(deleted));
        assertThat(edgesOf(flow)).hasSize(1);
    }

    @Test
    void shouldBeIdempotentWhenRecomputingTwice() {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();

        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource revision1 = flowRepository.create(GenericFlow.of(flow));

        flowService.updateTopologies(revision1.getTenantId(), List.of(revision1));
        flowService.updateTopologies(revision1.getTenantId(), List.of(revision1));

        assertThat(flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false)).hasSize(1);
    }

    @Test
    void shouldSkipSaveWhenFlowRevisionMovedDuringCompute() {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();

        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource revision1 = flowRepository.create(GenericFlow.of(flow));

        // Simulates a newer revision landing while the (potentially slow) topology compute is in flight:
        // stub the post-compute re-check to report a revision that was never actually read from allFlows.
        // Without the re-check, this would write the flow->subflow edge computed from revision1's real,
        // still-persisted state, even though a newer revision is now supposed to own that write.
        FlowRepositoryInterface realFlowRepository = flowService.flowRepository;
        FlowRepositoryInterface spiedFlowRepository = spy(realFlowRepository);
        doReturn(Optional.of(revision1.toBuilder().revision(revision1.getRevision() + 1).build()))
            .when(spiedFlowRepository).findByIdWithSourceWithoutAcl(revision1.getTenantId(), revision1.getNamespace(), revision1.getId(), Optional.empty());
        flowService.flowRepository = spiedFlowRepository;
        try {
            flowService.updateTopologies(revision1.getTenantId(), List.of(revision1));
        } finally {
            flowService.flowRepository = realFlowRepository;
        }

        assertThat(flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false)).isEmpty();
    }

    @Test
    void shouldKeepTheEdgeToASubflowCreatedWhileTheParentTopologyIsComputed() throws Exception {
        Flow subflow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        Flow parent = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(TEST_NAMESPACE).flowId(subflow.getId()).build()))
            .build();

        CountDownLatch parentSnapshotRead = new CountDownLatch(1);
        FlowRepositoryInterface realFlowRepository = flowService.flowRepository;
        FlowRepositoryInterface spiedFlowRepository = spy(realFlowRepository);
        doAnswer(invocation ->
        {
            Object snapshot = invocation.callRealMethod();
            if (Thread.currentThread().getName().startsWith("flow-service") && parentSnapshotRead.getCount() > 0) {
                parentSnapshotRead.countDown();
                try {
                    await().atMost(Duration.ofSeconds(2)).until(() -> !edgesOf(parent).isEmpty());
                } catch (ConditionTimeoutException ignored) {
                }
            }
            return snapshot;
        }).when(spiedFlowRepository).findAllWithSourceWithNoAcl(TenantService.MAIN_TENANT);
        flowService.flowRepository = spiedFlowRepository;
        try {
            flowService.create(GenericFlow.of(parent));
            assertThat(parentSnapshotRead.await(10, TimeUnit.SECONDS)).isTrue();
            flowService.create(GenericFlow.of(subflow));

            await()
                .atMost(Duration.ofSeconds(15))
                .during(Duration.ofSeconds(3))
                .until(() -> edgesOf(parent).size() == 1);
        } finally {
            flowService.flowRepository = realFlowRepository;
        }

        FlowTopology edge = edgesOf(parent).getFirst();
        assertThat(edge.getSource().getId()).isEqualTo(parent.getId());
        assertThat(edge.getDestination().getId()).isEqualTo(subflow.getId());
    }

    @Test
    void shouldLoadTheFlowsOnceForAllTheFlowsSavedDuringATopologyComputation() throws Exception {
        String tenantId = IdUtils.create().toLowerCase();
        Flow subflow = returnFlow(tenantId);
        List<Flow> parents = List.of(subflowCaller(subflow), subflowCaller(subflow), subflowCaller(subflow));

        CountDownLatch firstLoadStarted = new CountDownLatch(1);
        CountDownLatch allFlowsSaved = new CountDownLatch(1);
        FlowRepositoryInterface realFlowRepository = flowService.flowRepository;
        FlowRepositoryInterface spiedFlowRepository = spy(realFlowRepository);
        doAnswer(invocation ->
        {
            Object flows = invocation.callRealMethod();
            firstLoadStarted.countDown();
            allFlowsSaved.await(30, TimeUnit.SECONDS);
            return flows;
        }).when(spiedFlowRepository).findAllWithSourceWithNoAcl(tenantId);
        flowService.flowRepository = spiedFlowRepository;
        try {
            flowService.create(GenericFlow.of(subflow));
            assertThat(firstLoadStarted.await(10, TimeUnit.SECONDS)).isTrue();
            for (Flow parent : parents) {
                flowService.create(GenericFlow.of(parent));
            }
            allFlowsSaved.countDown();

            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(edgesOf(subflow)).hasSize(parents.size()));
        } finally {
            allFlowsSaved.countDown();
            flowService.flowRepository = realFlowRepository;
        }

        assertThat(edgesOf(subflow)).extracting(edge -> edge.getSource().getId())
            .containsExactlyInAnyOrderElementsOf(parents.stream().map(Flow::getId).toList());
        verify(spiedFlowRepository, times(2)).findAllWithSourceWithNoAcl(tenantId);
    }

    @Test
    void shouldUpdateTheOtherTopologiesWhenOneFails() {
        String tenantId = IdUtils.create().toLowerCase();
        Flow subflow = returnFlow(tenantId);
        flowRepository.create(GenericFlow.of(subflow));
        FlowWithSource failing = flowRepository.create(GenericFlow.of(subflowCaller(subflow)));
        FlowWithSource other = flowRepository.create(GenericFlow.of(subflowCaller(subflow)));

        FlowRepositoryInterface realFlowRepository = flowService.flowRepository;
        FlowRepositoryInterface spiedFlowRepository = spy(realFlowRepository);
        doThrow(new IllegalStateException("simulated failure"))
            .when(spiedFlowRepository).findByIdWithSourceWithoutAcl(tenantId, failing.getNamespace(), failing.getId(), Optional.empty());
        flowService.flowRepository = spiedFlowRepository;
        try {
            flowService.updateTopologies(tenantId, List.of(failing, other));
        } finally {
            flowService.flowRepository = realFlowRepository;
        }

        assertThat(edgesOf(subflow)).extracting(edge -> edge.getSource().getId()).containsExactly(other.getId());
    }

    private static Flow returnFlow(String tenantId) {
        return Flow.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
    }

    private static Flow subflowCaller(Flow subflow) {
        return returnFlow(subflow.getTenantId()).toBuilder()
            .tasks(List.of(Subflow.builder().id("test").type(Subflow.class.getName()).namespace(subflow.getNamespace()).flowId(subflow.getId()).build()))
            .build();
    }

    private List<FlowTopology> edgesOf(Flow flow) {
        return flowTopologyRepository.findByFlow(flow.getTenantId(), flow.getNamespace(), flow.getId(), false);
    }

    @Test
    void shouldInitConcurrencyLimitWhenCreatingFlowWithConcurrency() throws FlowProcessingException, QueueException {
        // Given a flow created with a concurrency limit
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .concurrency(Concurrency.builder().limit(1).build())
            .build();

        // When
        flowService.create(GenericFlow.of(flow));

        // Then a concurrency limit is initialized at 0
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isPresent();
        assertThat(limit.get().getRunning()).isEqualTo(0);
    }

    @Test
    void shouldNotInitConcurrencyLimitWhenCreatingFlowWithoutConcurrency() throws FlowProcessingException, QueueException {
        // Given a flow created without a concurrency limit
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();

        // When
        flowService.create(GenericFlow.of(flow));

        // Then no concurrency limit is created
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isEmpty();
    }

    @Test
    void shouldInitConcurrencyLimitWhenAddingConcurrencyOnUpdate() throws FlowProcessingException, QueueException {
        // Given a flow created without a concurrency limit
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));

        // When the flow is updated to add a concurrency limit
        Flow updated = flow.toBuilder()
            .concurrency(Concurrency.builder().limit(1).build())
            .build();
        flowService.update(GenericFlow.of(updated), created);

        // Then a concurrency limit is initialized at 0
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isPresent();
        assertThat(limit.get().getRunning()).isEqualTo(0);
    }

    @Test
    void shouldRemoveConcurrencyLimitWhenRemovingConcurrencyOnUpdate() throws FlowProcessingException, QueueException {
        // Given a flow created with a concurrency limit
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .concurrency(Concurrency.builder().limit(1).build())
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        assertThat(concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId())).isPresent();

        // When the flow is updated to remove the concurrency limit
        Flow updated = flow.toBuilder().concurrency(null).build();
        flowService.update(GenericFlow.of(updated), created);

        // Then the concurrency limit is removed
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isEmpty();
    }

    @Test
    void shouldNotResetConcurrencyLimitWhenUpdatingFlowWithConcurrencyUnchanged() throws FlowProcessingException, QueueException {
        // Given a flow created with a concurrency limit and some running executions tracked
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("original")).build()))
            .concurrency(Concurrency.builder().limit(5).build())
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        ConcurrencyLimit running = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId())
            .orElseThrow()
            .withRunning(3);
        concurrencyLimitRepository.update(running);

        // When the flow is updated but keeps a (non-null) concurrency limit
        Flow updated = flow.toBuilder()
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("updated")).build()))
            .concurrency(Concurrency.builder().limit(10).build())
            .build();
        flowService.update(GenericFlow.of(updated), created);

        // Then the running counter is untouched (not reset to 0)
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isPresent();
        assertThat(limit.get().getRunning()).isEqualTo(3);
    }

    @Test
    void shouldRemoveOrphanConcurrencyLimitWhenPreviousRevisionAlsoHadNoConcurrency() throws FlowProcessingException, QueueException {
        // Given a flow that does not declare a concurrency block, but whose limit record survived.
        // Removal used to be a diff against revision - 1, so it only fired on the exact revision
        // that dropped the block: any record outliving that boundary stayed forever and kept a
        // stuck running count alive, invisible outside the superadmin pages (kestra-ee#9200).
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("original")).build()))
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        concurrencyLimitRepository.update(new ConcurrencyLimit(flow.getTenantId(), flow.getNamespace(), flow.getId(), 1));

        // When the flow is updated, still without a concurrency block
        Flow updated = flow.toBuilder()
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("updated")).build()))
            .build();
        flowService.update(GenericFlow.of(updated), created);

        // Then the orphan record is gone
        assertThat(concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId())).isEmpty();
    }

    @Test
    void shouldRemoveConcurrencyLimitWhenDeletingFlow() throws FlowProcessingException, QueueException {
        // Given a flow created with a concurrency limit
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .concurrency(Concurrency.builder().limit(1).build())
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        assertThat(concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId())).isPresent();

        // When the flow is deleted
        flowService.delete(created);

        // Then the concurrency limit is removed
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flow.getId());
        assertThat(limit).isEmpty();
    }

    @Test
    void shouldInitConcurrencyLimitWhenRecreatingPreviouslyDeletedFlowWithConcurrency() throws FlowProcessingException, QueueException {
        // Given a flow created with a concurrency limit, then deleted (which removes the limit)
        String flowId = IdUtils.create();
        Flow flow = Flow.builder()
            .id(flowId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .concurrency(Concurrency.builder().limit(1).build())
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        flowService.delete(created);
        assertThat(concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flowId)).isEmpty();

        // When the flow is recreated with the same id and a concurrency limit
        Flow recreated = flow.toBuilder()
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("revived")).build()))
            .build();
        flowService.create(GenericFlow.of(recreated));

        // Then the concurrency limit is re-initialized, since the previous (soft-deleted) revision
        // must not be treated as a live "previous" for the concurrency-limit sync.
        Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(flow.getTenantId(), flow.getNamespace(), flowId);
        assertThat(limit).isPresent();
        assertThat(limit.get().getRunning()).isEqualTo(0);
    }

    @Test
    void shouldNotInitConcurrencyLimitWhenCreatingDraftFlowWithConcurrency() throws FlowProcessingException, QueueException {
        // A draft flow is never picked up by the executor, so it must not get a live concurrency limit.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            concurrency:
              limit: 1
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            assertThat(saved.isDraft()).isTrue();
            Optional<ConcurrencyLimit> limit = concurrencyLimitRepository.findById(saved.getTenantId(), saved.getNamespace(), flowId);
            assertThat(limit).isEmpty();
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldFindUnchangedTriggersGivenIdenticalTriggersInBothRevisions() {
        // Given
        Schedule trigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build();
        Flow current = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(2)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("updated")).build()))
            .triggers(List.of(trigger))
            .build();
        Flow previous = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(1)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("original")).build()))
            .triggers(List.of(trigger))
            .build();

        // When
        List<AbstractTrigger> unchanged = FlowService.findUnchangedTrigger(current, previous);

        // Then
        assertThat(unchanged).hasSize(1);
        assertThat(unchanged.getFirst().getId()).isEqualTo("schedule");
    }

    @Test
    void shouldReturnEmptyWhenFindUnchangedTriggersGivenModifiedTrigger() {
        // Given
        Schedule currentTrigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("*/5 * * * *").build();
        Schedule previousTrigger = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build();
        Flow current = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(2)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(currentTrigger))
            .build();
        Flow previous = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(1)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(previousTrigger))
            .build();

        // When
        List<AbstractTrigger> unchanged = FlowService.findUnchangedTrigger(current, previous);

        // Then
        assertThat(unchanged).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenFindUnchangedTriggersGivenNewTrigger() {
        // Given
        Schedule trigger = Schedule.builder().id("new-schedule").type(Schedule.class.getName()).cron("0 0 * * *").build();
        Flow current = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(2)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(trigger))
            .build();
        Flow previous = Flow.builder()
            .id("test").namespace(TEST_NAMESPACE).revision(1)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();

        // When
        List<AbstractTrigger> unchanged = FlowService.findUnchangedTrigger(current, previous);

        // Then
        assertThat(unchanged).isEmpty();
    }

    @Test
    void shouldEmitTriggerFlowRevisionUpdatedForUnchangedTriggersWhenFlowTasksChange() throws FlowProcessingException, QueueException {
        // Given — a flow with a trigger
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("original")).build()))
            .triggers(List.of(Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();
        flowService.create(GenericFlow.of(flow));
        reset(triggerEventQueue);

        // When — update only the task (trigger is unchanged)
        Flow updated = flow.toBuilder()
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("updated")).build()))
            .build();
        flowService.update(GenericFlow.of(updated), GenericFlow.of(flow));

        // Then — a TriggerFlowRevisionUpdated event is emitted for the unchanged trigger (to refresh cache)
        var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TriggerFlowRevisionUpdated.class);
        assertThat(captor.getValue().id().getTriggerId()).isEqualTo("schedule");
    }

    @Test
    void shouldEmitTriggerCreatedWhenRecreatingFlowAfterSoftDelete() throws FlowProcessingException, QueueException {
        // Given — a flow with a trigger, then soft-deleted
        String flowId = IdUtils.create();
        Flow flow = Flow.builder()
            .id(flowId)
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();
        FlowWithSource created = flowService.create(GenericFlow.of(flow));
        flowService.delete(created);
        reset(triggerEventQueue);

        // When — re-create a flow with the same id (trigger definition unchanged)
        Flow recreated = flow.toBuilder()
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("revived")).build()))
            .build();
        flowService.create(GenericFlow.of(recreated));

        // Then — a TriggerCreated event is emitted, since the scheduler's trigger state
        // was dropped on the previous TriggerDeleted and must be rebuilt from scratch.
        var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TriggerCreated.class);
        assertThat(captor.getValue().id().getTriggerId()).isEqualTo("schedule");
    }

    @Test
    void shouldEmitTriggerCreatedWhenAddingNewTriggerToExistingFlow() throws FlowProcessingException, QueueException {
        // Given — a flow with no triggers
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();
        flowService.create(GenericFlow.of(flow));
        reset(triggerEventQueue);

        // When — add a Schedule trigger
        Flow updated = flow.toBuilder()
            .triggers(List.of(Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 0 * * *").build()))
            .build();
        flowService.update(GenericFlow.of(updated), GenericFlow.of(flow));

        // Then — a TriggerCreated event is emitted (not TriggerUpdated)
        var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TriggerCreated.class);
        assertThat(captor.getValue().id().getTriggerId()).isEqualTo("schedule");
    }

    @Test
    void shouldEmitTriggerCreatedWhenCreatingFlowWithWebhookTrigger() throws FlowProcessingException, QueueException {
        // Given — a trigger the scheduler does not evaluate, which still needs a state to be listed
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(TenantService.MAIN_TENANT)
            .namespace(TEST_NAMESPACE)
            .tasks(List.of(Return.builder().id("task").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .triggers(List.of(Webhook.builder().id("webhook").type(Webhook.class.getName()).key("a-key").build()))
            .build();
        reset(triggerEventQueue);

        // When
        flowService.create(GenericFlow.of(flow));

        // Then
        var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TriggerCreated.class);
        assertThat(captor.getValue().id().getTriggerId()).isEqualTo("webhook");
    }

    @Test
    void shouldNotEmitTriggerEventWhenCreatingDraftFlowWithScheduleTrigger() throws FlowProcessingException, QueueException {
        // A draft revision must be invisible to the scheduler: it is never picked up implicitly.
        // Creating a flow as a draft with a Schedule trigger must NOT emit any trigger lifecycle
        // event — otherwise the scheduler creates trigger state for the draft and fires the schedule.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            triggers:
              - id: schedule
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "* * * * *"
            """.formatted(flowId, TEST_NAMESPACE);

        reset(triggerEventQueue);
        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            assertThat(saved.isDraft()).isTrue();
            verify(triggerEventQueue, never()).send(any());
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldNotEmitTriggerEventWhenUpdatingPublishedFlowToDraft() throws FlowProcessingException, QueueException {
        // Saving a draft on top of a published flow must leave the scheduler on the last non-draft
        // revision: no trigger event may be emitted, even when the draft changes the trigger.
        // Otherwise the scheduler would repoint its flow cache at the draft revision.
        String flowId = IdUtils.create();
        String publishedSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            triggers:
              - id: schedule
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "0 0 * * *"
            """.formatted(flowId, TEST_NAMESPACE);
        FlowWithSource published = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, publishedSource));

        try {
            reset(triggerEventQueue);

            String draftSource = """
                id: %s
                namespace: %s
                draft: true
                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: hello
                triggers:
                  - id: schedule
                    type: io.kestra.plugin.core.trigger.Schedule
                    cron: "*/5 * * * *"
                """.formatted(flowId, TEST_NAMESPACE);
            FlowWithSource draft = flowService.update(GenericFlow.fromYaml(TenantService.MAIN_TENANT, draftSource), published);

            assertThat(draft.isDraft()).isTrue();
            assertThat(draft.getRevision()).isEqualTo(2);
            verify(triggerEventQueue, never()).send(any());
        } finally {
            flowRepository.findByIdWithSource(published.getTenantId(), published.getNamespace(), published.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldEmitTriggerCreatedWhenPublishingDraftThatAddedTrigger() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        String withoutTrigger = flowSource(flowId, false, "", "");

        List<TriggerEvent> events = publishAfterDraft(flowId, withoutTrigger, scheduleSource(flowId, true, "0 0 * * *"), scheduleSource(flowId, false, "0 0 * * *"));

        assertThat(events).singleElement().isInstanceOf(TriggerCreated.class);
    }

    @Test
    void shouldEmitTriggerDeletedWhenPublishingDraftThatRemovedTrigger() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();

        List<TriggerEvent> events = publishAfterDraft(flowId, scheduleSource(flowId, false, "0 0 * * *"), flowSource(flowId, true, "", ""), flowSource(flowId, false, "", ""));

        assertThat(events).singleElement().isInstanceOfSatisfying(TriggerDeleted.class, deleted -> assertThat(deleted.revision()).isEqualTo(3));
    }

    @Test
    void shouldEmitTriggerUpdatedWhenPublishingDraftThatChangedCron() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();

        List<TriggerEvent> events = publishAfterDraft(flowId, scheduleSource(flowId, false, "0 0 1 * *"), scheduleSource(flowId, true, "0 * * * *"), scheduleSource(flowId, false, "0 * * * *"));

        assertThat(events).singleElement().isInstanceOf(TriggerUpdated.class);
    }

    @Test
    void shouldInitConcurrencyLimitWhenPublishingDraftThatAddedConcurrency() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        String concurrency = "concurrency:\n  limit: 1\n";

        publishAfterDraft(flowId, flowSource(flowId, false, "", ""), flowSource(flowId, true, concurrency, ""), flowSource(flowId, false, concurrency, ""));

        assertThat(concurrencyLimitRepository.findById(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId)).isPresent();
    }

    @Test
    void shouldEmitTriggerDeletedForPublishedTriggersWhenDeletingFlowWhoseLastRevisionIsDraft() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        FlowWithSource published = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, scheduleSource(flowId, false, "0 0 * * *")));
        FlowWithSource draft = flowService.update(GenericFlow.fromYaml(TenantService.MAIN_TENANT, flowSource(flowId, true, "", "")), published);
        reset(triggerEventQueue);

        flowService.delete(draft);

        var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(captor.capture());
        assertThat(captor.getValue()).isInstanceOfSatisfying(TriggerDeleted.class, deleted -> assertThat(deleted.revision()).isGreaterThan(draft.getRevision()));
        assertThat(captor.getValue().id().getTriggerId()).isEqualTo("schedule");
    }

    private List<TriggerEvent> publishAfterDraft(String flowId, String publishedSource, String draftSource, String publishSource) throws FlowProcessingException, QueueException {
        FlowWithSource published = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, publishedSource));
        try {
            FlowWithSource draft = flowService.update(GenericFlow.fromYaml(TenantService.MAIN_TENANT, draftSource), published);
            reset(triggerEventQueue);

            flowService.update(GenericFlow.fromYaml(TenantService.MAIN_TENANT, publishSource), draft);

            var captor = org.mockito.ArgumentCaptor.forClass(TriggerEvent.class);
            verify(triggerEventQueue, atLeast(0)).send(captor.capture());
            return captor.getAllValues();
        } finally {
            flowRepository.findByIdWithSource(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId)
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    private static String scheduleSource(String flowId, boolean draft, String cron) {
        return flowSource(flowId, draft, "", """
            triggers:
              - id: schedule
                type: io.kestra.plugin.core.trigger.Schedule
                cron: "%s"
            """.formatted(cron));
    }

    @Test
    void shouldDisablePublishedRevisionAndKeepUnparsableDraftUntouched() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        FlowWithSource published = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, flowSource(flowId, false, "", "")));
        String brokenSource = "id: %s\nnamespace: %s\ntasks: [".formatted(flowId, TEST_NAMESPACE);
        FlowWithSource draft = flowService.update(
            GenericFlow.builder().tenantId(TenantService.MAIN_TENANT).namespace(TEST_NAMESPACE).id(flowId).source(brokenSource).draft(true).build(),
            published
        );

        try {
            boolean first = flowService.setDisabled(draft, true);
            FlowWithSource latest = flowRepository.findByIdWithSource(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId).orElseThrow();
            boolean second = flowService.setDisabled(latest, true);

            assertThat(first).isTrue();
            assertThat(second).isFalse();
            assertThat(latest.isDraft()).isTrue();
            assertThat(latest.getSource()).isEqualTo(brokenSource);
            assertThat(flowRepository.findByIdForExecution(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId).orElseThrow().isDisabled()).isTrue();
        } finally {
            flowRepository.findByIdWithSource(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId)
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    private static String flowSource(String flowId, boolean draft, String concurrency, String triggers) {
        return """
            id: %s
            namespace: %s
            %s
            %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            %s
            """.formatted(flowId, TEST_NAMESPACE, draft ? "draft: true" : "", concurrency, triggers);
    }

    @MockBean
    @Replaces(TriggerEventQueue.class)
    TriggerEventQueue triggerEventQueue() {
        return mock(TriggerEventQueue.class);
    }

    @Test
    void shouldAllowSavingDraftWithMissingTasks() throws FlowProcessingException, QueueException {
        // A draft is allowed to be saved invalid (here: empty tasks list violates @NotEmpty).
        // It will fail at execution time, but persisting it lets the user keep iterating.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            tasks: []
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            assertThat(saved).isNotNull();
            assertThat(saved.isDraft()).isTrue();
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldRejectSavingNonDraftWithMissingTasks() {
        // Belt-and-braces: the same invalid flow without draft:true must still be refused so we
        // do not regress the validation guarantee on published flows.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks: []
            """.formatted(flowId, TEST_NAMESPACE);

        assertThatThrownBy(
            () -> flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source))
        ).isInstanceOf(jakarta.validation.ConstraintViolationException.class);
    }

    @Test
    void shouldAllowSavingDraftWithUnrecognizedTaskProperty() throws FlowProcessingException, QueueException {
        // Regression: creating a draft whose task has an unrecognized property used to return 422
        // because FlowService applied strict parsing regardless of the draft flag.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
                unknownProp: someValue
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            assertThat(saved).isNotNull();
            assertThat(saved.isDraft()).isTrue();
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldAllowUpdatingDraftWithUnrecognizedTaskProperty() throws FlowProcessingException, QueueException {
        // Same as above but for the update path.
        String flowId = IdUtils.create();
        String validSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource created = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, validSource));

        try {
            String draftSource = """
                id: %s
                namespace: %s
                draft: true
                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: hello
                    unknownProp: someValue
                """.formatted(flowId, TEST_NAMESPACE);

            FlowWithSource updated = flowService.update(
                GenericFlow.fromYaml(TenantService.MAIN_TENANT, draftSource),
                created
            );

            assertThat(updated).isNotNull();
            assertThat(updated.isDraft()).isTrue();
        } finally {
            flowRepository.findByIdWithSource(created.getTenantId(), created.getNamespace(), created.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldReportConstraintViolationsWhenValidatingInvalidDraftForExecution() throws FlowProcessingException, QueueException {
        // After an invalid draft is saved, validateForExecution must surface the violations so
        // the caller (ExecutionController) can mark the execution as FAILED rather than running
        // an under-defined flow that would blow up later in a confusing way.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            tasks: []
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            Optional<jakarta.validation.ConstraintViolationException> violations = flowService.validateForExecution(saved.toFlow());
            assertThat(violations).isPresent();
            // The flow has at least one violation - we don't pin the exact message so this stays
            // robust against bean-validation message wording changes.
            assertThat(violations.get().getConstraintViolations()).isNotEmpty();
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldRejectExecutingADeletedFlowRevisionWhenRevisionIsExplicit() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource created = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));
        FlowWithSource deleted = flowService.delete(created);

        assertThatThrownBy(() -> flowService.getFlowIfExecutableOrThrow(
            deleted.getTenantId(), deleted.getNamespace(), deleted.getId(), Optional.of(deleted.getRevision())
        ))
            .isInstanceOf(NoSuchElementException.class)
            .hasMessage("Requested Flow is not found.");
    }

    @Test
    void shouldRejectExecutingADeletedFlowWhenRevisionIsMinuOne() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource created = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));
        FlowWithSource deleted = flowService.delete(created);

        assertThatThrownBy(() -> flowService.getFlowIfExecutableOrThrow(
            deleted.getTenantId(), deleted.getNamespace(), deleted.getId(), Optional.of(deleted.getRevision() - 1)
        ))
            .isInstanceOf(NoSuchElementException.class)
            .hasMessage("Requested Flow is not found.");
    }

    @Test
    void shouldAllowExecutingADraftRevisionWhenRevisionIsExplicit() throws FlowProcessingException, QueueException {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            draft: true
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TEST_NAMESPACE);

        FlowWithSource saved = flowService.create(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source));

        try {
            Flow executable = flowService.getFlowIfExecutableOrThrow(
                saved.getTenantId(), saved.getNamespace(), saved.getId(), Optional.of(saved.getRevision())
            );

            assertThat(executable.isDraft()).isTrue();
        } finally {
            flowRepository.findByIdWithSource(saved.getTenantId(), saved.getNamespace(), saved.getId())
                .ifPresent(f -> flowRepository.delete(f));
        }
    }

    @Test
    void shouldWarnOnDeprecatedPebbleFunction() throws IllegalAccessException {
        PebbleFunction deprecatedFunc = new PebbleFunction("oldFunc", List.of(), true, "newFunc");
        PebbleExpressionService mockPebbleService = mock(PebbleExpressionService.class);
        when(mockPebbleService.functions()).thenReturn(List.of(deprecatedFunc));
        PebbleExpressionService original = (PebbleExpressionService) org.apache.commons.lang3.reflect.FieldUtils.readDeclaredField(flowService, "pebbleExpressionService", true);
        try {
            org.apache.commons.lang3.reflect.FieldUtils.writeDeclaredField(flowService, "pebbleExpressionService", mockPebbleService, true);
            String flowId = IdUtils.create();
            String source = """
                id: %s
                namespace: %s
                tasks:
                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ oldFunc() }}"
                """.formatted(flowId, TEST_NAMESPACE);
            FlowWithSource flow = FlowWithSource.of(Flow.builder().id(flowId).namespace(TEST_NAMESPACE).build(), source);
            List<String> warnings = flowService.warnings(flow, TenantService.MAIN_TENANT);
            assertThat(warnings).contains("Pebble function 'oldFunc' is deprecated. Use 'newFunc' instead.");
        } finally {
            FieldUtils.writeDeclaredField(
                flowService,
                "pebbleExpressionService",
                original,
                true
            );
        }
    }

    @ParameterizedTest
    @CsvSource({
        "True, false", "TRUE, false", "yes, false", "Yes, false",
        "False, true", "FALSE, true", "no, true", "No, true"
    })
    void shouldUpdateDisabledFlagWhenValueUsesAnotherYamlBooleanSpelling(String value, boolean disabled) throws DeserializationException {
        String source = """
            id: flow
            namespace: company.team
            disabled: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(value);

        assertThat(GenericFlow.fromYaml(TenantService.MAIN_TENANT, source).isDisabled()).isEqualTo(!disabled);
        assertThat(GenericFlow.fromYaml(TenantService.MAIN_TENANT, FlowService.injectDisabled(source, disabled)).isDisabled()).isEqualTo(disabled);
    }
}
