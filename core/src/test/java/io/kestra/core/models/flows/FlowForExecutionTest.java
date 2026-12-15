package io.kestra.core.models.flows;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.kestra.core.exceptions.InvalidException;
import io.kestra.core.models.flows.input.ReusableInputsInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.TaskForExecution;
import io.kestra.core.runners.ReusableInputsExpander;
import io.kestra.plugin.core.flow.Pause;
import io.kestra.plugin.core.flow.Sequential;
import io.kestra.plugin.core.log.Log;

import static org.assertj.core.api.Assertions.assertThat;

class FlowForExecutionTest {
    private static Flow.FlowBuilder<?, ?> flow() {
        return Flow.builder()
            .id("flow")
            .namespace("io.kestra.tests")
            .tasks(List.of(Log.builder().id("log").type(Log.class.getName()).message("hello").build()));
    }

    private static Task pause(String id) {
        return Pause.builder()
            .id(id)
            .type(Pause.class.getName())
            .inputs(List.of(
                StringInput.builder().id("outcome").type(Type.STRING).build(),
                ReusableInputsInput.builder().id("user").type(Type.REUSABLE_INPUTS).ref("user").build()
            ))
            .build();
    }

    private static Flow flowPausingOnAReusableInputsReference() {
        return flow()
            .tasks(List.of(Sequential.builder().id("sequential").type(Sequential.class.getName()).tasks(List.of(pause("pause"))).build()))
            .errors(List.of(pause("onError")))
            ._finally(List.of(pause("onFinally")))
            .afterExecution(List.of(pause("afterExecution")))
            .build();
    }

    private static List<List<String>> resumeInputIds(FlowForExecution forExecution) {
        return Stream.of(
                forExecution.getTasks().getFirst().getTasks().getFirst(),
                forExecution.getErrors().getFirst(),
                forExecution.get_finally().getFirst(),
                forExecution.getAfterExecution().getFirst()
            )
            .map(task -> task.getInputs().stream().<String> map(Input::getId).toList())
            .toList();
    }

    @Test
    void shouldInlineReusableInputsWhenAPauseTaskReferencesThemInItsResumeInputs() {
        // Given
        ReusableInputsExpander expander = (tenantId, namespace, reference, parentPath) -> List.of(
            StringInput.builder().id(reference.getId() + ".email").type(Type.STRING).build()
        );

        // When
        FlowForExecution forExecution = FlowForExecution.of(flowPausingOnAReusableInputsReference(), expander);

        // Then
        assertThat(resumeInputIds(forExecution)).hasSize(4).containsOnly(List.of("outcome", "user.email"));
    }

    static Stream<Function<String, RuntimeException>> unresolvableReferenceFailures() {
        return Stream.of(
            IllegalArgumentException::new,
            IllegalStateException::new,
            message -> new InvalidException("user", message)
        );
    }

    @ParameterizedTest
    @MethodSource("unresolvableReferenceFailures")
    void shouldKeepAuthoredResumeInputsWhenAReusableInputsReferenceCannotBeResolved(Function<String, RuntimeException> failure) {
        ReusableInputsExpander expander = (tenantId, namespace, reference, parentPath) -> {
            throw failure.apply("Reusable inputs '" + reference.getRef() + "' cannot be resolved.");
        };

        FlowForExecution forExecution = FlowForExecution.of(flowPausingOnAReusableInputsReference(), expander);

        assertThat(resumeInputIds(forExecution)).hasSize(4).containsOnly(List.of("outcome", "user"));
    }

    @Test
    void shouldExposeOutputDeclarationsWithoutTheirValue() {
        // Given
        Flow flow = flow()
            .outputs(List.of(
                Output.builder().id("orderIds").type(OutputType.STRING).value("{{ outputs.log.secret }}").searchable(true).required(false).description("Orders").build(),
                Output.builder().id("plain").type(OutputType.INT).value(42).build()
            ))
            .build();

        // When
        FlowForExecution forExecution = FlowForExecution.of(flow);

        // Then
        assertThat(forExecution.getOutputs()).hasSize(2).allSatisfy(output -> assertThat(output).isInstanceOf(OutputForExecution.class));
        Output orderIds = forExecution.getOutputs().getFirst();
        assertThat(orderIds.getId()).isEqualTo("orderIds");
        assertThat(orderIds.getType()).isEqualTo(OutputType.STRING);
        assertThat(orderIds.getSearchable()).isTrue();
        assertThat(orderIds.getRequired()).isFalse();
        assertThat(orderIds.getDescription()).isEqualTo("Orders");
        assertThat(forExecution.getOutputs()).allSatisfy(output -> assertThat(output.getValue()).isNull());
    }

    @Test
    void shouldExposeNoOutputWhenTheFlowHasNone() {
        assertThat(FlowForExecution.of(flow().build()).getOutputs()).isEmpty();
    }
}
