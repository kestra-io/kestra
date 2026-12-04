package io.kestra.core.scheduler.events;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.State;

import static org.assertj.core.api.Assertions.assertThat;

class TriggerExecutionTerminatedTest {
    @Test
    void shouldSendTheEventToTheTriggerThatStartedTheExecution() {
        assertThat(TriggerExecutionTerminated.of(execution("daily"))).isPresent();
    }

    @Test
    void shouldSendNoEventWhenTheTriggerIdCannotBeAFlowTriggerId() {
        assertThat(TriggerExecutionTerminated.of(execution("deploymentOperation.DESTROY"))).isEmpty();
    }

    private static Execution execution(String triggerId) {
        return Execution.builder()
            .id("execution")
            .tenantId("main")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(State.of(State.Type.SUCCESS, List.of()))
            .trigger(ExecutionTrigger.builder().id(triggerId).type("io.kestra.ee.assets.DeploymentOperation").build())
            .build();
    }
}
