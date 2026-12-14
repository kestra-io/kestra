package io.kestra.core.scheduler.events;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.InternalTrigger;
import io.kestra.core.plugins.PluginRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class TriggerExecutionTerminatedTest {
    @Test
    void shouldSendTheEventToTheTriggerThatStartedTheExecution() {
        assertThat(TriggerExecutionTerminated.of(execution("daily", "io.kestra.plugin.core.trigger.Schedule"))).isPresent();
    }

    @Test
    void shouldSendTheEventWhenThePluginTriggerTypeIsNotOnKestrasClassPath() {
        assertThat(TriggerExecutionTerminated.of(execution("onMessage", "io.kestra.plugin.kafka.RealtimeTrigger"))).isPresent();
    }

    @Test
    void shouldSendNoEventWhenAnInternalTriggerStartedTheExecution() {
        assertThat(TriggerExecutionTerminated.of(execution("destroy", Operation.class.getName()))).isEmpty();
    }

    @Test
    void shouldRecognizeAnInternalTriggerThatOnlyThePluginRegistryCanResolve() {
        PluginRegistry pluginRegistry = mock(PluginRegistry.class);
        doReturn(Operation.class).when(pluginRegistry).findClassByIdentifier("io.kestra.plugin.example.Destroy");

        assertThat(TriggerExecutionTerminated.isInternal("io.kestra.plugin.example.Destroy", Optional.of(pluginRegistry))).isTrue();
    }

    private static Execution execution(String triggerId, String type) {
        return Execution.builder()
            .id("execution")
            .tenantId("main")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(State.of(State.Type.SUCCESS, List.of()))
            .trigger(ExecutionTrigger.builder().id(triggerId).type(type).build())
            .build();
    }

    static final class Operation implements InternalTrigger {
    }
}
