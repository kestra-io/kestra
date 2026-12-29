package io.kestra.webserver.services;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.ArrayInput;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.IntInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.flows.input.TableInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.Window;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.RestrictedVariableRendererFactory;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.FlowService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.log.Log;
import io.kestra.plugin.core.trigger.Flow.Dependency;
import io.kestra.webserver.services.FlowTriggerPreviewService.InputSource;
import io.kestra.webserver.services.FlowTriggerPreviewService.Outcome;
import io.kestra.webserver.services.FlowTriggerPreviewService.Preview;
import io.kestra.webserver.services.FlowTriggerPreviewService.PreviewFlow;
import io.kestra.webserver.services.FlowTriggerPreviewService.PreviewInput;
import io.kestra.webserver.services.FlowTriggerPreviewService.Uncertainty;
import io.kestra.webserver.services.FlowTriggerPreviewService.WaitsFor;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class FlowTriggerPreviewServiceTest {
    private static final String NAMESPACE = "io.kestra.tests.preview";

    @Inject
    private FlowService flowService;
    @Inject
    private ConditionService conditionService;
    @Inject
    private RunContextFactory runContextFactory;
    @Inject
    private FlowInputOutput flowInputOutput;
    @Inject
    private ExecutionDepthConfiguration executionDepthConfiguration;
    @Inject
    private RestrictedVariableRendererFactory restrictedVariableRendererFactory;

    private FlowMetaStoreInterface flowMetaStore;
    private FlowRepositoryInterface flowRepository;
    private ExecutionOutputService executionOutputService;
    private FlowTriggerPreviewService service;

    @BeforeEach
    void setUp() throws Exception {
        flowMetaStore = mock(FlowMetaStoreInterface.class);
        flowRepository = mock(FlowRepositoryInterface.class);
        executionOutputService = mock(ExecutionOutputService.class);
        when(executionOutputService.getOutputs(any())).thenReturn(Map.of());
        service = new FlowTriggerPreviewService(
            flowMetaStore, flowRepository, flowService, conditionService, runContextFactory, executionOutputService, flowInputOutput, executionDepthConfiguration,
            restrictedVariableRendererFactory
        );
    }

    @Test
    void shouldListOnlyFlowsListeningToTheEndStateWhenRunFailed() throws Exception {
        Flow upstream = upstream();
        givenFlows(
            listener("on-success", trigger(upstream, State.Type.SUCCESS).build()),
            listener("on-failure", trigger(upstream, State.Type.FAILED).build())
        );

        Preview preview = service.preview(execution(upstream, State.Type.FAILED));

        assertThat(preview.evaluated()).isTrue();
        assertThat(preview.listeners()).isEqualTo(2);
        assertThat(preview.flows()).extracting(PreviewFlow::flowId, PreviewFlow::outcome).containsExactly(tuple("on-failure", Outcome.WOULD_START));
    }

    @Test
    void shouldNotListFlowWhenTriggerConditionDoesNotMatch() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("conditional", trigger(upstream, State.Type.SUCCESS).when("{{ execution.state == 'FAILED' }}").build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.listeners()).isEqualTo(1);
        assertThat(preview.flows()).isEmpty();
    }

    @Test
    void shouldMarkFlowAsMayStartWhenTriggerWaitsForSeveralFlows() throws Exception {
        Flow upstream = upstream();
        var waitingForTwo = io.kestra.plugin.core.trigger.Flow.builder()
            .id("after_both")
            .type(io.kestra.plugin.core.trigger.Flow.class.getName())
            .dependsOn(List.of(dependency(upstream.getId(), State.Type.SUCCESS), dependency("other-upstream", State.Type.SUCCESS)))
            .build();
        givenFlows(listener("waits-for-two", waitingForTwo));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.MAY_START);
            assertThat(flow.uncertainty()).isEqualTo(Uncertainty.OTHER_FLOWS);
            assertThat(flow.waitsFor()).containsExactly(new WaitsFor(NAMESPACE, "other-upstream"));
        });
    }

    @Test
    void shouldMarkFlowAsMayStartWhenTriggerOnlyStartsInsideADailyWindow() throws Exception {
        Flow upstream = upstream();
        Window daily = Window.builder().from(LocalTime.of(9, 0)).to(LocalTime.of(17, 0)).build();
        givenFlows(listener("office-hours", trigger(upstream, State.Type.SUCCESS).window(daily).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).extracting(PreviewFlow::outcome, PreviewFlow::uncertainty).containsExactly(tuple(Outcome.MAY_START, Uncertainty.TIME_WINDOW));
    }

    @Test
    void shouldMarkFlowAsMayStartWhenConditionCallsAFunctionThePreviewDoesNotRun() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("kv-gated", trigger(upstream, State.Type.SUCCESS).when("{{ kv('enabled') == 'true' }}").build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).extracting(PreviewFlow::outcome, PreviewFlow::uncertainty).containsExactly(tuple(Outcome.MAY_START, Uncertainty.CONDITION));
    }

    @Test
    void shouldListNoFlowWhenTheExecutionChainIsAtItsMaximumDepth() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("on-success", trigger(upstream, State.Type.SUCCESS).build()));
        Execution execution = execution(upstream, State.Type.SUCCESS);

        Preview preview = service.preview(execution.withMetadata(execution.getMetadata().withExecutionDepth(executionDepthConfiguration.maxDepth())));

        assertThat(preview.listeners()).isEqualTo(1);
        assertThat(preview.flows()).isEmpty();
    }

    @Test
    void shouldReportNothingWhenRunWasKilled() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("on-killed", trigger(upstream, State.Type.KILLED).build()));

        Preview preview = service.preview(execution(upstream, State.Type.KILLED));

        assertThat(preview).isEqualTo(new Preview(false, 0, List.of()));
    }

    @Test
    void shouldHideFlowWhenUserCannotReadIt() throws Exception {
        Flow upstream = upstream();
        givenFlows(
            listener("readable", trigger(upstream, State.Type.SUCCESS).build()),
            listener("hidden", trigger(upstream, State.Type.SUCCESS).build())
        );
        when(flowRepository.findById(MAIN_TENANT, NAMESPACE, "hidden")).thenReturn(Optional.empty());

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.listeners()).isEqualTo(1);
        assertThat(preview.flows()).extracting(PreviewFlow::flowId).containsExactly("readable");
    }

    @Test
    void shouldOnlyCountListenersWhenRunStoppedBeforeTheEnd() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("on-success", trigger(upstream, State.Type.SUCCESS).build()));

        Preview preview = service.preview(execution(upstream, State.Type.BREAKPOINT));

        assertThat(preview.evaluated()).isFalse();
        assertThat(preview.listeners()).isEqualTo(1);
        assertThat(preview.flows()).isEmpty();
    }

    @Test
    void shouldResolveInputsFromRunOutputsAndFlowDefaults() throws Exception {
        Flow upstream = upstream();
        Execution execution = execution(upstream, State.Type.SUCCESS);
        when(executionOutputService.getOutputs(eq(execution))).thenReturn(Map.of("date", "2026-11-30"));
        List<Input<?>> inputs = List.of(
            StringInput.builder().id("date").type(Type.STRING).build(),
            StringInput.builder().id("region").type(Type.STRING).defaults(Property.ofValue("emea")).build()
        );
        givenFlows(listener("with-inputs", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("date", "{{ trigger.outputs.date }}")).build()));

        Preview preview = service.preview(execution);

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_START);
            assertThat(flow.inputs()).containsExactly(
                new PreviewInput("date", Type.STRING, "2026-11-30", InputSource.TRIGGER, "{{ trigger.outputs.date }}", null),
                new PreviewInput("region", Type.STRING, "emea", InputSource.DEFAULT, null, null)
            );
        });
    }

    @Test
    void shouldReportFlowAsWouldFailWhenAnInputCannotBeResolved() throws Exception {
        Flow upstream = upstream();
        List<Input<?>> inputs = List.of(
            StringInput.builder().id("total").type(Type.STRING).required(false).build(),
            StringInput.builder().id("customer").type(Type.STRING).build()
        );
        givenFlows(listener("broken-inputs", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("total", "{{ trigger.outputs.total }}")).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_FAIL);
            assertThat(flow.inputs()).extracting(PreviewInput::id, PreviewInput::value).containsExactly(
                tuple("total", null),
                tuple("customer", null)
            );
            assertThat(flow.inputs()).extracting(PreviewInput::error).containsExactly(
                "Unable to find `trigger` used in the expression `{{ trigger.outputs.total }}` at line 1",
                "Missing required input:customer"
            );
        });
    }

    @Test
    void shouldLeaveATypedInputFedByASecretUnresolved() throws Exception {
        Flow upstream = upstream();
        List<Input<?>> inputs = List.of(IntInput.builder().id("count").type(Type.INT).build());
        givenFlows(listener("with-secret", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("count", "{{ secret('COUNT') }}")).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_START);
            assertThat(flow.inputs()).containsExactly(new PreviewInput("count", Type.INT, null, InputSource.TRIGGER, "{{ secret('COUNT') }}", null));
        });
    }

    @Test
    void shouldReportFlowAsWouldFailWithoutTheDetailsWhenATriggerInputCannotBeRendered() throws Exception {
        Flow upstream = upstream();
        Execution execution = execution(upstream, State.Type.SUCCESS);
        when(executionOutputService.getOutputs(eq(execution))).thenReturn(Map.of("date", "2026-11-30"));
        List<Input<?>> inputs = List.of(StringInput.builder().id("amount").type(Type.STRING).build());
        givenFlows(listener("bad-data", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("amount", "{{ trigger.outputs.date | number }}")).build()));

        Preview preview = service.preview(execution);

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_FAIL);
            assertThat(flow.inputs()).extracting(PreviewInput::error).containsExactly("The expression could not be evaluated.");
        });
    }

    @Test
    void shouldNotListFlowWhenTriggerConditionCannotBeRendered() throws Exception {
        Flow upstream = upstream();
        givenFlows(listener("broken-condition", trigger(upstream, State.Type.SUCCESS).when("{{ execution.id | number }}").build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.listeners()).isEqualTo(1);
        assertThat(preview.flows()).isEmpty();
    }

    @Test
    void shouldLeaveALocalPathUnreadForAFileInput() throws Exception {
        Flow upstream = upstream();
        List<Input<?>> inputs = List.of(FileInput.builder().id("report").type(Type.FILE).build());
        givenFlows(listener("with-file", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("report", "/tmp/kestra-preview-does-not-exist.csv")).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_START);
            assertThat(flow.inputs()).containsExactly(new PreviewInput("report", Type.FILE, null, InputSource.TRIGGER, "/tmp/kestra-preview-does-not-exist.csv", null));
        });
    }

    @Test
    void shouldShowAsJsonTheLocalPathsLeftUnreadInAFileArrayOrTable() throws Exception {
        Flow upstream = upstream();
        List<Input<?>> inputs = List.of(
            ArrayInput.builder().id("files").type(Type.ARRAY).itemType(Type.FILE).build(),
            TableInput.builder().id("reports").type(Type.TABLE).columns(List.of(FileInput.builder().id("report").type(Type.FILE).build())).build()
        );
        Map<String, Object> triggerInputs = Map.of(
            "files", List.of("/tmp/kestra-preview-does-not-exist.csv"),
            "reports", List.of(Map.of("report", "/tmp/kestra-preview-does-not-exist.csv"))
        );
        givenFlows(listener("with-files", inputs, trigger(upstream, State.Type.SUCCESS).inputs(triggerInputs).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_START);
            assertThat(flow.inputs()).containsExactly(
                new PreviewInput("files", Type.ARRAY, null, InputSource.TRIGGER, "[\"/tmp/kestra-preview-does-not-exist.csv\"]", null),
                new PreviewInput("reports", Type.TABLE, null, InputSource.TRIGGER, "[{\"report\":\"/tmp/kestra-preview-does-not-exist.csv\"}]", null)
            );
        });
    }

    @Test
    void shouldLeaveUnresolvedTheExpressionsCallingAFunctionThePreviewDoesNotRun() throws Exception {
        Flow upstream = upstream();
        List<Input<?>> inputs = List.of(
            StringInput.builder().id("page").type(Type.STRING).build(),
            StringInput.builder().id("region").type(Type.STRING).defaults(Property.ofExpression("{{ kv('region') == 'eu' }}")).build()
        );
        givenFlows(listener("with-io", inputs, trigger(upstream, State.Type.SUCCESS).inputs(Map.of("page", "{{ http(uri = 'http://localhost:1/') }}")).build()));

        Preview preview = service.preview(execution(upstream, State.Type.SUCCESS));

        assertThat(preview.flows()).singleElement().satisfies(flow -> {
            assertThat(flow.outcome()).isEqualTo(Outcome.WOULD_START);
            assertThat(flow.inputs()).containsExactly(
                new PreviewInput("page", Type.STRING, null, InputSource.TRIGGER, "{{ http(uri = 'http://localhost:1/') }}", null),
                new PreviewInput("region", Type.STRING, null, InputSource.DEFAULT, "{{ kv('region') == 'eu' }}", null)
            );
        });
    }

    private void givenFlows(Flow... flows) {
        when(flowMetaStore.allLastVersion()).thenReturn(List.of(flows).stream().map(FlowParsingService::toFlowWithSource).toList());
        for (Flow flow : flows) {
            when(flowRepository.findById(MAIN_TENANT, flow.getNamespace(), flow.getId())).thenReturn(Optional.of(flow));
        }
    }

    private static Flow upstream() {
        return Flow.builder().id("upstream").namespace(NAMESPACE).tenantId(MAIN_TENANT).tasks(List.of(logTask())).build();
    }

    private static Flow listener(String id, io.kestra.plugin.core.trigger.Flow trigger) {
        return listener(id, null, trigger);
    }

    private static Flow listener(String id, List<Input<?>> inputs, io.kestra.plugin.core.trigger.Flow trigger) {
        return Flow.builder().id(id).namespace(NAMESPACE).tenantId(MAIN_TENANT).inputs(inputs).tasks(List.of(logTask())).triggers(List.of(trigger)).build();
    }

    private static io.kestra.plugin.core.trigger.Flow.FlowBuilder<?, ?> trigger(Flow upstream, State.Type state) {
        return io.kestra.plugin.core.trigger.Flow.builder()
            .id("after_upstream")
            .type(io.kestra.plugin.core.trigger.Flow.class.getName())
            .dependsOn(List.of(dependency(upstream.getId(), state)));
    }

    private static Dependency dependency(String flowId, State.Type state) {
        return Dependency.builder().namespace(NAMESPACE).flowId(flowId).states(List.of(state)).build();
    }

    private static Execution execution(Flow flow, State.Type state) {
        return Execution.newExecution(flow, List.of()).withState(state);
    }

    private static Log logTask() {
        return Log.builder().id(IdUtils.create()).type(Log.class.getName()).message("Hello World").build();
    }
}
