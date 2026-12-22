package io.kestra.plugin.core.trigger;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.scheduler.events.TriggerExecutionTerminated;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.serializers.JacksonMapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class EventTest {

    @Inject
    ModelValidator modelValidator;

    @Test
    void shouldRejectReservedTypeWhenValidated() {
        assertThat(modelValidator.isValid(event("kestra.flow.*"))).isPresent();
        assertThat(modelValidator.isValid(event("Not A Type"))).isPresent();
        assertThat(modelValidator.isValid(Event.builder().id("event").type(Event.class.getName()).on(Event.On.builder().types(List.of()).build()).build())).isPresent();
        assertThat(modelValidator.isValid(event("com.acme.order.*"))).isEmpty();
        assertThat(modelValidator.isValid(event("com.acme.order.created"))).isEmpty();
    }

    @Test
    void shouldAcceptSingleTypeWhenWrittenAsString() throws Exception {
        String yaml = """
            id: event
            type: io.kestra.plugin.core.trigger.Event
            on:
              types: com.acme.order.*
            """;

        Event trigger = JacksonMapper.ofYaml().readValue(yaml, Event.class);

        assertThat(trigger.getOn().getTypes()).containsExactly("com.acme.order.*");
    }

    @Test
    void shouldValidateExternalTenantsWhenReadFromYaml() throws Exception {
        String yaml = """
            id: event
            type: io.kestra.plugin.core.trigger.Event
            on:
              types: com.acme.order.*
              external:
                tenants: %s
            """;

        Event accepted = JacksonMapper.ofYaml().readValue(yaml.formatted("partner_*"), Event.class);

        assertThat(accepted.getOn().getExternal().getTenants()).containsExactly("partner_*");
        assertThat(modelValidator.isValid(accepted)).isEmpty();
        assertThat(modelValidator.isValid(JacksonMapper.ofYaml().readValue(yaml.formatted("Not A Tenant"), Event.class))).isPresent();
        assertThat(modelValidator.isValid(JacksonMapper.ofYaml().readValue(yaml.formatted("[]"), Event.class))).isPresent();
    }

    @Test
    void shouldBeUnscheduledWhenTypeResolved() {
        assertThat(TriggerType.from(event("com.acme.order.*"))).isEqualTo(TriggerType.UNSCHEDULED);
    }

    @Test
    void shouldNotBeManagedWhenExecutionTerminates() {
        ExecutionTrigger trigger = ExecutionTrigger.builder().id("event").type(Event.class.getName()).build();

        Execution execution = Execution.builder()
            .id("exec")
            .tenantId("main")
            .namespace("io.kestra.unittest")
            .flowId("flow")
            .state(new State())
            .trigger(trigger)
            .build();

        Optional<TriggerExecutionTerminated> managed = TriggerExecutionTerminated.of(execution);

        assertThat(managed).isEmpty();
    }

    private static Event event(String... types) {
        return Event.builder()
            .id("event")
            .type(Event.class.getName())
            .on(Event.On.builder().types(List.of(types)).build())
            .build();
    }
}
