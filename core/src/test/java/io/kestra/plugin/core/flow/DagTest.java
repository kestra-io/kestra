package io.kestra.plugin.core.flow;

import java.io.File;
import java.net.URL;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;

@KestraTest(startRunner = true)
public class DagTest {

    @Inject
    ModelValidator modelValidator;

    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private FlowInputOutput flowIO;

    @Test
    @ExecuteFlow(value = "flows/valids/dag.yaml", tenantId = "dag")
    void dag(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getTaskRunList().size()).isEqualTo(7);
    }

    @Test
    @ExecuteFlow("flows/valids/dag-disabled-dependency.yaml")
    void dagWithDisabledDependency(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getTaskRunList()).hasSize(5);
        assertThat(execution.findTaskRunsByTaskId("disabled1")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("disabled2")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("disabledRoot")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("last").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("afterDisabledRoot").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("after").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        // a disabled task is skipped, but the order around it is kept: last still waits for first
        assertThat(
            execution.findTaskRunsByTaskId("last").getFirst().getState().getStartDate().isAfter(execution.findTaskRunsByTaskId("first").getFirst().getState().getEndDate().orElseThrow())
        )
            .isTrue();
    }

    @Test
    @ExecuteFlow("flows/valids/dag-invalid-concurrent.yaml")
    void dagWithNegativeConcurrentShouldFailExecution(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("dag").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    // https://github.com/kestra-io/kestra/issues/20533: an unresolvable concurrent expression used to be
    // swallowed by the executor and the execution stayed RUNNING forever.
    @Test
    @ExecuteFlow("flows/valids/dag-broken-concurrent.yaml")
    void shouldFailDagWhenConcurrentExpressionCannotBeResolved(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("dag").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void dagCyclicDependencies() {
        Flow flow = this.parse("flows/invalids/dag-cyclicdependency.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("tasks[dag]: Cyclic dependency detected: task1, task2");
    }

    @Test
    void dagNotExistTask() {
        Flow flow = this.parse("flows/invalids/dag-notexist-task.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getConstraintViolations().size()).isEqualTo(1);

        assertThat(validate.get().getMessage()).contains("tasks[dag]: Not existing task id in dependency: taskX");
    }

    @Test
    void dagInvalidSubtask() {
        Flow flow = this.parse("flows/invalids/dag-invalid-subtask.yaml");
        Optional<ConstraintViolationException> validate = modelValidator.isValid(flow);

        assertThat(validate.isPresent()).isTrue();
        assertThat(validate.get().getMessage()).contains("task1");
        assertThat(validate.get().getMessage()).contains("message: must not be null");
    }

    @Test
    @LoadFlows(value = { "flows/valids/finally-dag.yaml" }, tenantId = "errors")
    void errors() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOne(
            "errors",
            "io.kestra.tests", "finally-dag", null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, Map.of("failed", true)),
            Duration.ofSeconds(60)
        );

        assertThat(execution.getTaskRunList()).hasSize(9);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("ko").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("a1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("a2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("e1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("e2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("a2").getFirst().getState().getStartDate().isAfter(execution.findTaskRunsByTaskId("a1").getFirst().getState().getEndDate().orElseThrow()))
            .isTrue();
        assertThat(execution.findTaskRunsByTaskId("e2").getFirst().getState().getStartDate().isAfter(execution.findTaskRunsByTaskId("e1").getFirst().getState().getEndDate().orElseThrow()))
            .isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/dag-fail-fast-cancelled.yaml" })
    void dagFailFastCancelled() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "dag-fail-fast-cancelled", null, null, Duration.ofSeconds(20),
            execution1 -> execution1.getState().isTerminated()
                && execution1.getTaskRunList() != null
                && execution1.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated())
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("fails_fast").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        // the sibling must be cancelled quickly instead of running its full PT10S duration
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    @LoadFlows({ "flows/valids/dag-continue-sequential.yaml" })
    void shouldKeepSequentialBranchRunningWhenSiblingFailsWithContinue() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "dag-continue-sequential", null, null, Duration.ofSeconds(20),
            execution1 -> execution1.getState().isTerminated()
                && execution1.getTaskRunList() != null
                && execution1.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated())
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("dag").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("branch").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("step_2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    private Flow parse(String path) {
        URL resource = TestsUtils.class.getClassLoader().getResource(path);
        assert resource != null;

        File file = new File(resource.getFile());

        return YamlParser.parse(file, Flow.class);
    }
}
